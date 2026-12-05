package dev.baitursinov.caravan.autoconfigure.sqs;

import dev.baitursinov.caravan.event.EntityEventsRegistry;
import dev.baitursinov.caravan.event.consumer.EventMessageConsumer;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventMessageConsumers;
import dev.baitursinov.caravan.event.serialization.EventDeserializer;
import dev.baitursinov.caravan.queue.polling.ContinuousMessagePollingController;
import dev.baitursinov.caravan.queue.polling.QueuePollingProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static dev.baitursinov.caravan.queue.sqs.SqsUtils.deleteMessages;
import static dev.baitursinov.caravan.queue.sqs.SqsUtils.getQueueUrl;
import static dev.baitursinov.caravan.queue.sqs.SqsUtils.pollMessagesFromQueue;

@Slf4j
@AutoConfiguration
@EnableConfigurationProperties(CaravanQueuePollingConfigurationProperties.class)
public class CaravanSqsAutoConfiguration {

  private static final String DEFAULT_GROUP_QUEUE_NAME_TEMPLATE = "%s_%s";
  private static final String NAMED_GROUP_QUEUE_NAME_TEMPLATE = "%s_%s_%s";

  private static final String SUBSCRIBED_ENTITIES_PROPERTY =
      CaravanQueuePollingConfigurationProperties.PREFIX + ".subscribed-entities";
  private static final String GROUP_SUBSCRIBED_ENTITIES_PROPERTY =
      CaravanQueuePollingConfigurationProperties.PREFIX + ".groups.%s.subscribed-entities";
  private static final Pattern GROUP_NAME_PATTERN = Pattern.compile("[A-Za-z0-9-]+");
  private static final int MAX_QUEUE_NAME_LENGTH = 80;

  @Bean
  @ConditionalOnMissingBean(name = "sqsMessagePollingControllerLifecycle")
  public SmartLifecycle sqsMessagePollingControllerLifecycle(
      SqsClient sqsClient,
      ObjectProvider<HandlerGroupEventMessageConsumers> handlerGroupEventMessageConsumersProvider,
      EntityEventsRegistry entityEventsRegistry,
      CaravanQueuePollingConfigurationProperties caravanQueuePollingConfigurationProperties) {

    String queueNamePrefix = caravanQueuePollingConfigurationProperties.queueNamePrefix();
    if (queueNamePrefix == null || queueNamePrefix.isBlank()) {
      throw new SqsQueuesSetupException(
          CaravanQueuePollingConfigurationProperties.PREFIX + ".queue-name-prefix must be present");
    }

    int gracefulShutdownSeconds = caravanQueuePollingConfigurationProperties.gracefulShutdownSeconds();
    if (gracefulShutdownSeconds < 0) {
      throw new SqsQueuesSetupException("gracefulShutdownSeconds must be greater or equal to 0");
    }

    var handlerGroupEventMessageConsumers = handlerGroupEventMessageConsumersProvider.getIfAvailable();
    if (handlerGroupEventMessageConsumers == null) {
      throw new SqsQueuesSetupException(
          "No %s bean is present, which requires an %s bean, e.g. autoconfigured with a single Jackson JsonMapper"
              .formatted(HandlerGroupEventMessageConsumers.class.getName(), EventDeserializer.class.getName()));
    }

    var handlerGroups = resolveHandlerGroups(
        handlerGroupEventMessageConsumers,
        caravanQueuePollingConfigurationProperties);

    validateSubscribedEntities(handlerGroups, entityEventsRegistry);

    warnIfSubscribedEntitiesAreNotPolled(handlerGroups, caravanQueuePollingConfigurationProperties);

    var sqsPollingControllers = new ArrayList<ContinuousMessagePollingController>();
    var queueNames = new HashSet<String>();

    for (PolledHandlerGroup handlerGroup : handlerGroups) {
      var groupMessageConsumer = handlerGroupEventMessageConsumers.consumerOf(handlerGroup.groupName());

      for (String entityName : handlerGroup.subscribedEntities()) {
        var queueName = toQueueName(queueNamePrefix, handlerGroup, entityName);
        validateQueueName(queueName, queueNames);

        sqsPollingControllers.add(
            createSqsPollingController(
                sqsClient,
                groupMessageConsumer,
                handlerGroup.queuePollingProperties(),
                queueName,
                getQueueUrl(sqsClient, queueName)));
      }
    }

    return new SmartLifecycle() {

      @Override
      public void start() {
        sqsPollingControllers.forEach(ContinuousMessagePollingController::startContinuousPolling);
      }

      @Override
      public void stop() {
        var deadline = Instant.now().plusSeconds(gracefulShutdownSeconds);
        sqsPollingControllers.forEach(ContinuousMessagePollingController::requestStopOfContinuousPolling);
        sqsPollingControllers.forEach(pollingController -> pollingController.awaitStopOfContinuousPolling(deadline));
      }

      @Override
      public boolean isRunning() {
        return sqsPollingControllers.stream().anyMatch(ContinuousMessagePollingController::isContinuousPollingRunning);
      }
    };
  }

  private record PolledHandlerGroup(String groupName,
                                    Set<String> subscribedEntities,
                                    QueuePollingProperties queuePollingProperties) {
  }

  private static List<PolledHandlerGroup> resolveHandlerGroups(
      HandlerGroupEventMessageConsumers handlerGroupEventMessageConsumers,
      CaravanQueuePollingConfigurationProperties properties) {

    for (String groupName : properties.overriddenGroupNames()) {
      if (!handlerGroupEventMessageConsumers.groupNames().contains(groupName)) {
        throw new SqsQueuesSetupException(
            "Handler group %s is configured in %s.groups, but no EventHandler belongs to it"
                .formatted(groupName, CaravanQueuePollingConfigurationProperties.PREFIX));
      }
    }

    var result = new ArrayList<PolledHandlerGroup>();
    for (String groupName : handlerGroupEventMessageConsumers.groupNames()) {
      validateGroupName(groupName);

      var subscribedEntities = properties.subscribedEntitiesOf(groupName);
      if (subscribedEntities.isEmpty()) {
        throw new SqsQueuesSetupException(
            "Handler group %s subscribes to no entities: configure %s or %s"
                .formatted(
                    groupName,
                    SUBSCRIBED_ENTITIES_PROPERTY,
                    GROUP_SUBSCRIBED_ENTITIES_PROPERTY.formatted(groupName)));
      }

      result.add(
          new PolledHandlerGroup(
              groupName,
              subscribedEntities,
              properties.queuePollingPropertiesOf(groupName)));
    }

    return result;
  }

  private static void validateSubscribedEntities(List<PolledHandlerGroup> handlerGroups,
                                                 EntityEventsRegistry entityEventsRegistry) {
    var registeredEntityNames = entityEventsRegistry.registeredEntityNames();

    for (PolledHandlerGroup handlerGroup : handlerGroups) {
      var unregisteredSubscribedEntities = handlerGroup.subscribedEntities().stream()
          .filter(entityName -> !registeredEntityNames.contains(entityName))
          .sorted()
          .toList();

      if (!unregisteredSubscribedEntities.isEmpty()) {
        throw new SqsQueuesSetupException(
            "Subscribed entities %s of handler group %s are not registered in EntityEventsRegistry"
                .formatted(unregisteredSubscribedEntities, handlerGroup.groupName()));
      }
    }
  }

  private static void warnIfSubscribedEntitiesAreNotPolled(List<PolledHandlerGroup> handlerGroups,
                                                           CaravanQueuePollingConfigurationProperties properties) {
    var subscribedEntities = properties.subscribedEntities();
    if (handlerGroups.isEmpty() && subscribedEntities != null && !subscribedEntities.isEmpty()) {
      log.warn("{} is configured with {}, but no EventHandler is present, so no queue is polled",
          SUBSCRIBED_ENTITIES_PROPERTY, subscribedEntities);
    }
  }

  private static void validateGroupName(String groupName) {
    if (!GROUP_NAME_PATTERN.matcher(groupName).matches()) {
      throw new SqsQueuesSetupException(
          "Handler group name '%s' must consist of letters, digits and '-' only, as it is part of queue names"
              .formatted(groupName));
    }
  }

  private static void validateQueueName(String queueName, Set<String> queueNames) {
    if (queueName.length() > MAX_QUEUE_NAME_LENGTH) {
      throw new SqsQueuesSetupException(
          "Queue name %s is longer than %d characters".formatted(queueName, MAX_QUEUE_NAME_LENGTH));
    }

    if (!queueNames.add(queueName)) {
      throw new SqsQueuesSetupException(
          "Queue name %s is derived for more than one handler group".formatted(queueName));
    }
  }

  private static String toQueueName(String queueNamePrefix, PolledHandlerGroup handlerGroup, String entityName) {
    return DEFAULT_GROUP.equals(handlerGroup.groupName())
        ? DEFAULT_GROUP_QUEUE_NAME_TEMPLATE.formatted(queueNamePrefix, entityName)
        : NAMED_GROUP_QUEUE_NAME_TEMPLATE.formatted(queueNamePrefix, handlerGroup.groupName(), entityName);
  }

  private ContinuousMessagePollingController createSqsPollingController(SqsClient sqsClient,
                                                                        EventMessageConsumer eventMessageConsumer,
                                                                        QueuePollingProperties queuePollingProperties,
                                                                        String queueName,
                                                                        String sqsQueueUrl) {
    return ContinuousMessagePollingController.builder()
        .queuePollingProperties(queuePollingProperties)
        .queueName(queueName)
        .messagesPoller((pollingRequest) -> pollMessagesFromQueue(sqsClient, sqsQueueUrl, pollingRequest))
        .messageConsumer(message -> eventMessageConsumer.consume(message.body()))
        .messagesDeleter(messages -> deleteMessages(sqsClient, sqsQueueUrl, messages))
        .build();
  }
}
