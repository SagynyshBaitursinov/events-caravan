package dev.baitursinov.caravan.autoconfigure.sqs;

import dev.baitursinov.caravan.autoconfigure.CaravanEventConsumersAutoConfiguration;
import dev.baitursinov.caravan.autoconfigure.CaravanEventRegistryAutoConfiguration;
import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.EntityEventsRegistration;
import dev.baitursinov.caravan.event.EntityEventsRegistry;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.handler.EventConsumerDecorator;
import dev.baitursinov.caravan.event.consumer.handler.EventHandler;
import dev.baitursinov.caravan.event.consumer.handler.EventHandlerGroupRegistry;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventConsumers;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventMessageConsumers;
import dev.baitursinov.caravan.event.serialization.EventDeserializer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageBatchResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CaravanSqsAutoConfigurationTest {

  private static final String QUEUE_URL_PREFIX = "http://localhost:4566/000000000000/";
  private static final String QUEUE_URL = QUEUE_URL_PREFIX + "test-app_calculator";

  AutoConfigurations autoConfigurations = AutoConfigurations.of(
      CaravanEventRegistryAutoConfiguration.class,
      CaravanEventConsumersAutoConfiguration.class,
      CaravanSqsAutoConfiguration.class);

  ApplicationContextRunner contextRunner = new ApplicationContextRunner()
      .withConfiguration(autoConfigurations)
      .withUserConfiguration(ApplicationConfiguration.class)
      .withPropertyValues(
          "caravan.event.consuming.sqs.queue-name-prefix=test-app",
          "caravan.event.consuming.sqs.subscribed-entities=calculator",
          "caravan.event.consuming.sqs.graceful-shutdown-seconds=0");

  /**
   * An {@link SqsClient} resolving each queue name to a URL ending with it, and receiving no
   * messages.
   */
  static SqsClient sqsClient() {
    var sqsClient = mock(SqsClient.class);
    when(sqsClient.getQueueUrl(any(GetQueueUrlRequest.class))).thenAnswer(invocation -> {
      GetQueueUrlRequest request = invocation.getArgument(0);
      return GetQueueUrlResponse.builder()
          .queueUrl(QUEUE_URL_PREFIX + request.queueName())
          .build();
    });
    when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class)))
        .thenReturn(ReceiveMessageResponse.builder().messages(List.of()).build());
    return sqsClient;
  }

  @Configuration(proxyBeanMethods = false)
  static class ApplicationConfiguration {

    @Bean
    SqsClient sqsClient() {
      return CaravanSqsAutoConfigurationTest.sqsClient();
    }

    @Bean
    EventDeserializer eventDeserializer() {
      return mock(EventDeserializer.class);
    }

    @Bean
    EntityEventsRegistration calculatorEventsRegistration() {
      return new EntityEventsRegistration("calculator", Map.of());
    }

    @Bean
    EventHandlerGroups.RecordingHandler defaultGroupHandler() {
      return new EventHandlerGroups.RecordingHandler(EventHandler.DEFAULT_GROUP);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(CaravanQueuePollingConfigurationProperties.class)
  static class ConfigurationPropertiesOnly {
  }

  @Configuration(proxyBeanMethods = false)
  static class ApplicationConfigurationWithoutSqsClient {

    @Bean
    EventDeserializer eventDeserializer() {
      return mock(EventDeserializer.class);
    }

    @Bean
    EntityEventsRegistration calculatorEventsRegistration() {
      return new EntityEventsRegistration("calculator", Map.of());
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class ApplicationConfigurationWithNoSubscribedQueues {

    @Bean
    SqsClient sqsClient() {
      return mock(SqsClient.class);
    }

    @Bean
    EventDeserializer eventDeserializer() {
      return mock(EventDeserializer.class);
    }
  }

  @Test
  void startsPollingWhenQueueNamePrefixIsConfigured() {
    contextRunner
        .run(context -> assertThat(context).hasSingleBean(SmartLifecycle.class));
  }

  @Test
  void failsWhenNoSqsClientIsProvided() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withUserConfiguration(ApplicationConfigurationWithoutSqsClient.class)
        .withPropertyValues(
            "caravan.event.consuming.sqs.queue-name-prefix=test-app",
            "caravan.event.consuming.sqs.subscribed-entities=calculator")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void shouldQueryQueueUrlForSubscribedQueueName() {
    contextRunner.run(context -> {
      var sqsClient = context.getBean(SqsClient.class);
      verify(sqsClient).getQueueUrl(
          GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
    });
  }

  @Test
  void shouldQueriesWithCorrectQueueUrl() {
    contextRunner.run(context -> {
      var sqsClient = context.getBean(SqsClient.class);
      var lifecycle = context.getBean(SmartLifecycle.class);

      try {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
            verify(sqsClient, atLeastOnce()).receiveMessage(
                argThat((ReceiveMessageRequest request) -> QUEUE_URL.equals(request.queueUrl()))));
      } finally {
        lifecycle.stop();
      }
    });
  }

  @Test
  void shouldFailWhenGracefulShutdownSecondsValueIsNegative() {
    contextRunner
        .withPropertyValues("caravan.event.consuming.sqs.graceful-shutdown-seconds=-1")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void startsNoPollersWhenNoQueuesAreSubscribed() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withUserConfiguration(ApplicationConfigurationWithNoSubscribedQueues.class)
        .withPropertyValues("caravan.event.consuming.sqs.queue-name-prefix=test-app")
        .run(context -> {
          var sqsClient = context.getBean(SqsClient.class);
          var lifecycle = context.getBean(SmartLifecycle.class);

          assertThat(lifecycle.isRunning()).isFalse();
          verify(sqsClient, never()).getQueueUrl(any(GetQueueUrlRequest.class));
        });
  }

  @Test
  void doesNotPollDefaultGroupWithoutHandlers() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withBean(SqsClient.class, CaravanSqsAutoConfigurationTest::sqsClient)
        .withBean(EventDeserializer.class, () -> mock(EventDeserializer.class))
        .withBean(EntityEventsRegistration.class, () -> new EntityEventsRegistration("calculator", Map.of()))
        .withPropertyValues(
            "caravan.event.consuming.sqs.queue-name-prefix=test-app",
            "caravan.event.consuming.sqs.subscribed-entities=calculator")
        .run(context -> {
          assertThat(context).hasNotFailed();
          verify(context.getBean(SqsClient.class), never()).getQueueUrl(any(GetQueueUrlRequest.class));
        });
  }

  @Test
  void failsWhenDefaultGroupHasNoEntities() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withUserConfiguration(ApplicationConfiguration.class)
        .withPropertyValues("caravan.event.consuming.sqs.queue-name-prefix=test-app")
        .run(context -> assertThat(context).getFailure()
            .rootCause()
            .isInstanceOf(SqsQueuesSetupException.class)
            .hasMessageContaining("subscribes to no entities")
            .hasMessageContaining(EventHandler.DEFAULT_GROUP));
  }

  @Test
  void failsWhenNoEventDeserializerIsAvailable() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withBean(SqsClient.class, () -> mock(SqsClient.class))
        .withPropertyValues("caravan.event.consuming.sqs.queue-name-prefix=test-app")
        .run(context -> assertThat(context).getFailure()
            .rootCause()
            .hasMessageContaining(EventDeserializer.class.getName()));
  }

  @Test
  void applicationCanSupplyOwnPollingLifecycle() {
    var ownLifecycle = mock(SmartLifecycle.class);

    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withBean("sqsMessagePollingControllerLifecycle", SmartLifecycle.class, () -> ownLifecycle)
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).getBean(SmartLifecycle.class).isSameAs(ownLifecycle);
        });
  }

  @Test
  void subscribesToEntitiesOfApplicationSuppliedEntityEventsRegistry() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withBean(SqsClient.class, CaravanSqsAutoConfigurationTest::sqsClient)
        .withBean(EventDeserializer.class, () -> mock(EventDeserializer.class))
        .withBean(EntityEventsRegistry.class, () -> EntityEventsRegistry.createFor(
            List.of(new EntityEventsRegistration("calculator", Map.of()))))
        .withBean(EventHandlerGroups.RecordingHandler.class, () -> new EventHandlerGroups.RecordingHandler(EventHandler.DEFAULT_GROUP))
        .withPropertyValues(
            "caravan.event.consuming.sqs.queue-name-prefix=test-app",
            "caravan.event.consuming.sqs.subscribed-entities=calculator",
            "caravan.event.consuming.sqs.graceful-shutdown-seconds=0")
        .run(context -> {
          assertThat(context).hasNotFailed();
          verify(context.getBean(SqsClient.class)).getQueueUrl(
              GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
        });
  }

  @Test
  void failsWhenQueueNamePrefixIsNotProvided() {
    new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withUserConfiguration(ApplicationConfiguration.class)
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void failsWhenSubscribedEntityIsNotRegistered() {
    contextRunner
        .withPropertyValues("caravan.event.consuming.sqs.subscribed-entities=calculator,unregistered-entity")
        .run(context -> assertThat(context).getFailure()
            .rootCause()
            .isInstanceOf(SqsQueuesSetupException.class)
            .hasMessageContaining("unregistered-entity")
            .hasMessageContaining(EventHandler.DEFAULT_GROUP));
  }

  @Nested
  class EventHandlerGroups {

    static final String PROJECTIONS = "projections";
    static final String PROJECTIONS_QUEUE_URL = QUEUE_URL_PREFIX + "test-app_projections_calculator";

    static class RecordingHandler implements EventHandler<String> {

      final List<Event<String>> handledEvents = new CopyOnWriteArrayList<>();
      private final String group;

      RecordingHandler(String group) {
        this.group = group;
      }

      @Override
      public String group() {
        return group;
      }

      @Override
      public boolean isOfInterest(Event<String> event) {
        return true;
      }

      @Override
      public void handle(Event<String> event) {
        handledEvents.add(event);
      }
    }

    ApplicationContextRunner projectionsContextRunner = contextRunner
        .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=calculator")
        .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS));

    @Test
    void pollsQueueNamedAfterGroupNextToDefaultGroupQueue() {
      projectionsContextRunner.run(context -> {
        assertThat(context).hasNotFailed();
        var sqsClient = context.getBean(SqsClient.class);
        verify(sqsClient).getQueueUrl(
            GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
        verify(sqsClient).getQueueUrl(
            GetQueueUrlRequest.builder().queueName("test-app_projections_calculator").build());
      });
    }

    @Test
    void consumesGroupQueueOnlyWithHandlersOfThatGroup() throws Exception {
      var delivered = new AtomicBoolean();
      var sqsClient = sqsClient();
      when(sqsClient.receiveMessage(any(ReceiveMessageRequest.class))).thenAnswer(invocation -> {
        ReceiveMessageRequest request = invocation.getArgument(0);
        var messages = PROJECTIONS_QUEUE_URL.equals(request.queueUrl()) && delivered.compareAndSet(false, true)
            ? List.of(Message.builder().messageId("1").body("group-message").receiptHandle("receipt").build())
            : List.<Message>of();
        return ReceiveMessageResponse.builder().messages(messages).build();
      });
      when(sqsClient.deleteMessageBatch(any(DeleteMessageBatchRequest.class)))
          .thenReturn(DeleteMessageBatchResponse.builder().build());

      Event<?> event = Event.sequenced()
          .entityReference(new EntityReference("calculator", "1"))
          .eventName("added")
          .sequenceNumber(1)
          .timestamp(ZonedDateTime.now())
          .payload("payload")
          .build();
      var eventDeserializer = mock(EventDeserializer.class);
      when(eventDeserializer.deserialize(anyString())).thenAnswer(invocation -> event);

      var groupHandler = new RecordingHandler(PROJECTIONS);
      var defaultGroupHandler = new RecordingHandler(EventHandler.DEFAULT_GROUP);

      new ApplicationContextRunner()
          .withConfiguration(autoConfigurations)
          .withPropertyValues(
              "caravan.event.consuming.sqs.queue-name-prefix=test-app",
              "caravan.event.consuming.sqs.subscribed-entities=calculator",
              "caravan.event.consuming.sqs.graceful-shutdown-seconds=0")
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=calculator")
          .withBean(EntityEventsRegistration.class, () -> new EntityEventsRegistration("calculator", Map.of()))
          .withBean(SqsClient.class, () -> sqsClient)
          .withBean(EventDeserializer.class, () -> eventDeserializer)
          .withBean("groupHandler", RecordingHandler.class, () -> groupHandler)
          .withBean("defaultGroupHandler", RecordingHandler.class, () -> defaultGroupHandler)
          .run(context -> {
            var lifecycle = context.getBean(SmartLifecycle.class);
            try {
              await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                  assertThat(groupHandler.handledEvents).hasSize(1));
              assertThat(defaultGroupHandler.handledEvents).isEmpty();
            } finally {
              lifecycle.stop();
            }
          });
    }

    @Test
    void decoratesConsumerOfEveryPolledGroup() {
      var createdForGroups = new CopyOnWriteArrayList<String>();
      EventConsumerDecorator recordingDecorator = (groupName, delegate) -> {
        createdForGroups.add(groupName);
        return delegate;
      };

      projectionsContextRunner
          .withBean(EventConsumerDecorator.class, () -> recordingDecorator)
          .run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(createdForGroups).containsExactlyInAnyOrder(EventHandler.DEFAULT_GROUP, PROJECTIONS);
          });
    }

    @Test
    void pollsGroupsOfApplicationSuppliedMessageConsumers() {
      var ownMessageConsumers = HandlerGroupEventMessageConsumers.createFor(
          HandlerGroupEventConsumers.createFor(
              EventHandlerGroupRegistry.createFor(List.of(new RecordingHandler(PROJECTIONS))), List.of()),
          mock(EventDeserializer.class));

      contextRunner
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=calculator")
          .withBean(HandlerGroupEventMessageConsumers.class, () -> ownMessageConsumers)
          .run(context -> {
            assertThat(context).hasNotFailed();
            var sqsClient = context.getBean(SqsClient.class);
            verify(sqsClient).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_projections_calculator").build());
            verify(sqsClient, never()).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
          });
    }

    @Test
    void pollsGroupWithOverriddenPollingPropertiesAndOthersWithDefaults() {
      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .withPropertyValues(
              "caravan.event.consuming.sqs.groups.projections.concurrency=1",
              "caravan.event.consuming.sqs.groups.projections.max-poll-size=1",
              "caravan.event.consuming.sqs.groups.projections.min-poll-size=1",
              "caravan.event.consuming.sqs.groups.projections.poll-wait-seconds=1")
          .run(context -> {
            var sqsClient = context.getBean(SqsClient.class);
            var lifecycle = context.getBean(SmartLifecycle.class);
            try {
              await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                verify(sqsClient, atLeastOnce()).receiveMessage(
                    argThat((ReceiveMessageRequest request) -> QUEUE_URL.equals(request.queueUrl())));
                verify(sqsClient, atLeastOnce()).receiveMessage(
                    argThat((ReceiveMessageRequest request) -> PROJECTIONS_QUEUE_URL.equals(request.queueUrl())));
              });
            } finally {
              lifecycle.stop();
            }

            var receiveRequests = mockingDetails(sqsClient).getInvocations().stream()
                .filter(invocation -> invocation.getMethod().getName().equals("receiveMessage"))
                .map(invocation -> (ReceiveMessageRequest) invocation.getArgument(0))
                .toList();

            assertThat(receiveRequests)
                .filteredOn(request -> PROJECTIONS_QUEUE_URL.equals(request.queueUrl()))
                .allSatisfy(request -> {
                  assertThat(request.maxNumberOfMessages()).isEqualTo(1);
                  assertThat(request.waitTimeSeconds()).isEqualTo(1);
                });
            assertThat(receiveRequests)
                .filteredOn(request -> QUEUE_URL.equals(request.queueUrl()))
                .anySatisfy(request -> assertThat(request.maxNumberOfMessages()).isGreaterThan(1));
          });
    }

    @Test
    void pollsGroupWithoutOverridesWithDefaults() {
      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .run(context -> {
            assertThat(context).hasNotFailed();
            verify(context.getBean(SqsClient.class)).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_projections_calculator").build());
          });
    }

    @Test
    void failsWhenGroupWithoutOverridesHasNoDefaultEntities() {
      new ApplicationContextRunner()
          .withConfiguration(autoConfigurations)
          .withUserConfiguration(ApplicationConfiguration.class)
          .withPropertyValues("caravan.event.consuming.sqs.queue-name-prefix=test-app")
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("subscribes to no entities")
              .hasMessageContaining(PROJECTIONS));
    }

    @Test
    void failsWhenDefaultGroupIsOverriddenWithoutHandlers() {
      new ApplicationContextRunner()
          .withConfiguration(autoConfigurations)
          .withBean(SqsClient.class, CaravanSqsAutoConfigurationTest::sqsClient)
          .withBean(EventDeserializer.class, () -> mock(EventDeserializer.class))
          .withBean(EntityEventsRegistration.class, () -> new EntityEventsRegistration("calculator", Map.of()))
          .withPropertyValues(
              "caravan.event.consuming.sqs.queue-name-prefix=test-app",
              "caravan.event.consuming.sqs.groups.default.subscribed-entities=calculator")
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("no EventHandler belongs to it"));
    }

    @Test
    void failsWhenOverriddenGroupHasNoHandlers() {
      contextRunner
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=calculator")
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("no EventHandler belongs to it"));
    }

    @Test
    void overridesWithoutEntitiesKeepDefaultEntities() {
      contextRunner
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.concurrency=5")
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .run(context -> {
            assertThat(context).hasNotFailed();
            verify(context.getBean(SqsClient.class)).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_projections_calculator").build());
          });
    }

    @Test
    void failsWhenGroupOverridesEntitiesWithEmptyList() {
      contextRunner
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=")
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("subscribes to no entities")
              .hasMessageContaining(PROJECTIONS));
    }

    @Test
    void failsWhenOverridesSubscribeToNoEntitiesAndPropertyIsAbsent() {
      new ApplicationContextRunner()
          .withConfiguration(autoConfigurations)
          .withUserConfiguration(ApplicationConfiguration.class)
          .withPropertyValues(
              "caravan.event.consuming.sqs.queue-name-prefix=test-app",
              "caravan.event.consuming.sqs.groups.projections.concurrency=5")
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("subscribes to no entities"));
    }

    @Test
    void defaultGroupOverridesWorkWithoutProperty() {
      new ApplicationContextRunner()
          .withConfiguration(autoConfigurations)
          .withUserConfiguration(ApplicationConfiguration.class)
          .withPropertyValues(
              "caravan.event.consuming.sqs.queue-name-prefix=test-app",
              "caravan.event.consuming.sqs.graceful-shutdown-seconds=0",
              "caravan.event.consuming.sqs.groups.default.subscribed-entities=calculator")
          .run(context -> {
            assertThat(context).hasNotFailed();
            verify(context.getBean(SqsClient.class)).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
          });
    }

    @Test
    void defaultGroupOverriddenEntitiesTakePrecedenceOverProperty() {
      contextRunner
          .withBean("otherEntityRegistration", EntityEventsRegistration.class,
              () -> new EntityEventsRegistration("other", Map.of()))
          .withPropertyValues("caravan.event.consuming.sqs.groups.default.subscribed-entities=other")
          .run(context -> {
            assertThat(context).hasNotFailed();
            var sqsClient = context.getBean(SqsClient.class);
            verify(sqsClient).getQueueUrl(GetQueueUrlRequest.builder().queueName("test-app_other").build());
            verify(sqsClient, never()).getQueueUrl(GetQueueUrlRequest.builder().queueName("test-app_calculator").build());
          });
    }

    @Test
    void failsWhenGroupSubscribesToUnregisteredEntity() {
      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler(PROJECTIONS))
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.subscribed-entities=unregistered-entity")
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("unregistered-entity")
              .hasMessageContaining(PROJECTIONS));
    }

    @Test
    void failsWhenGroupNameIsUnfitForQueueNames() {
      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler("my_projections"))
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("my_projections"));
    }

    @Test
    void overridesGroupWithMixedCaseName() {
      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler("myProjections"))
          .withPropertyValues("caravan.event.consuming.sqs.groups.myProjections.subscribed-entities=other")
          .withBean("otherEntityRegistration", EntityEventsRegistration.class,
              () -> new EntityEventsRegistration("other", Map.of()))
          .run(context -> {
            assertThat(context).hasNotFailed();
            verify(context.getBean(SqsClient.class)).getQueueUrl(
                GetQueueUrlRequest.builder().queueName("test-app_myProjections_other").build());
          });
    }

    @Test
    void failsWhenOverriddenPollingPropertiesOfGroupAreInvalid() {
      projectionsContextRunner
          .withPropertyValues("caravan.event.consuming.sqs.groups.projections.min-poll-size=20")
          .run(context -> assertThat(context).getFailure()
              .hasStackTraceContaining("Invalid polling properties of handler group projections")
              .hasStackTraceContaining("minPollSize cannot be greater than"));
    }

    @Test
    void failsWhenQueueNameIsTooLong() {
      var longGroupName = "g".repeat(80);

      contextRunner
          .withBean(RecordingHandler.class, () -> new RecordingHandler(longGroupName))
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("longer than 80"));
    }

    @Test
    void failsWhenGroupsDeriveSameQueueName() {
      projectionsContextRunner
          .withBean("projectionsCalculatorRegistration", EntityEventsRegistration.class,
              () -> new EntityEventsRegistration("projections_calculator", Map.of()))
          .withPropertyValues("caravan.event.consuming.sqs.subscribed-entities=projections_calculator")
          .run(context -> assertThat(context).getFailure()
              .rootCause()
              .isInstanceOf(SqsQueuesSetupException.class)
              .hasMessageContaining("test-app_projections_calculator"));
    }
  }

  @Nested
  class MessagingProperties {

    ApplicationContextRunner propertiesContextRunner = new ApplicationContextRunner()
        .withConfiguration(autoConfigurations)
        .withUserConfiguration(ApplicationConfigurationWithNoSubscribedQueues.class)
        .withPropertyValues("caravan.event.consuming.sqs.queue-name-prefix=test-app");

    @Test
    void appliesDefaultsWhenNothingIsConfigured() {
      propertiesContextRunner.run(context ->
          assertThat(context).getBean(CaravanQueuePollingConfigurationProperties.class)
              .satisfies(properties -> {
                assertThat(properties.gracefulShutdownSeconds()).isEqualTo(10);
                assertThat(properties.overriddenGroupNames()).isEmpty();
                assertThat(properties.subscribedEntitiesOf(EventHandler.DEFAULT_GROUP)).isEmpty();

                var pollingProperties = properties.queuePollingPropertiesOf(EventHandler.DEFAULT_GROUP);
                assertThat(pollingProperties.concurrency()).isEqualTo(10);
                assertThat(pollingProperties.maxPollSize()).isEqualTo(10);
                assertThat(pollingProperties.minPollSize()).isEqualTo(3);
                assertThat(pollingProperties.pollersCountCap()).isEqualTo(0);
                assertThat(pollingProperties.pollWaitSeconds()).isEqualTo(10);
                assertThat(pollingProperties.messageBatchDeletionProperties().maxBatchSize()).isEqualTo(10);
                assertThat(pollingProperties.messageBatchDeletionProperties().periodSeconds()).isEqualTo(1);
                assertThat(pollingProperties.messageBatchDeletionProperties().concurrency()).isEqualTo(3);
              }));
    }

    @Test
    void bindsConfiguredValues() {
      propertiesContextRunner
          .withPropertyValues(
              "caravan.event.consuming.sqs.concurrency=25",
              "caravan.event.consuming.sqs.max-poll-size=15",
              "caravan.event.consuming.sqs.min-poll-size=2",
              "caravan.event.consuming.sqs.pollers-count-cap=12",
              "caravan.event.consuming.sqs.poll-wait-seconds=7",
              "caravan.event.consuming.sqs.graceful-shutdown-seconds=17",
              "caravan.event.consuming.sqs.deletion.max-batch-size=7",
              "caravan.event.consuming.sqs.deletion.period-seconds=9",
              "caravan.event.consuming.sqs.deletion.concurrency=2")
          .run(context ->
              assertThat(context).getBean(CaravanQueuePollingConfigurationProperties.class)
                  .satisfies(properties -> {
                    assertThat(properties.gracefulShutdownSeconds()).isEqualTo(17);

                    var pollingProperties = properties.queuePollingPropertiesOf(EventHandler.DEFAULT_GROUP);
                    assertThat(pollingProperties.concurrency()).isEqualTo(25);
                    assertThat(pollingProperties.maxPollSize()).isEqualTo(15);
                    assertThat(pollingProperties.minPollSize()).isEqualTo(2);
                    assertThat(pollingProperties.pollersCountCap()).isEqualTo(12);
                    assertThat(pollingProperties.pollWaitSeconds()).isEqualTo(7);
                    assertThat(pollingProperties.messageBatchDeletionProperties().maxBatchSize()).isEqualTo(7);
                    assertThat(pollingProperties.messageBatchDeletionProperties().periodSeconds()).isEqualTo(9);
                    assertThat(pollingProperties.messageBatchDeletionProperties().concurrency()).isEqualTo(2);
                  }));
    }

    @Test
    void groupOverridesFallBackToDefaultsPerProperty() {
      new ApplicationContextRunner()
          .withUserConfiguration(ConfigurationPropertiesOnly.class)
          .withPropertyValues(
              "caravan.event.consuming.sqs.subscribed-entities=calculator",
              "caravan.event.consuming.sqs.concurrency=25",
              "caravan.event.consuming.sqs.deletion.max-batch-size=7",
              "caravan.event.consuming.sqs.groups.projections.subscribed-entities=order,customer",
              "caravan.event.consuming.sqs.groups.projections.concurrency=4",
              "caravan.event.consuming.sqs.groups.projections.deletion.period-seconds=5",
              "caravan.event.consuming.sqs.groups.audit.poll-wait-seconds=3")
          .run(context ->
              assertThat(context).getBean(CaravanQueuePollingConfigurationProperties.class)
                  .satisfies(properties -> {
                    assertThat(properties.overriddenGroupNames()).containsExactlyInAnyOrder("projections", "audit");

                    assertThat(properties.subscribedEntitiesOf("projections")).containsExactlyInAnyOrder("order", "customer");
                    var projections = properties.queuePollingPropertiesOf("projections");
                    assertThat(projections.concurrency()).isEqualTo(4);
                    assertThat(projections.maxPollSize()).isEqualTo(10);
                    assertThat(projections.messageBatchDeletionProperties().periodSeconds()).isEqualTo(5);
                    assertThat(projections.messageBatchDeletionProperties().maxBatchSize()).isEqualTo(7);

                    assertThat(properties.subscribedEntitiesOf("audit")).containsExactly("calculator");
                    var audit = properties.queuePollingPropertiesOf("audit");
                    assertThat(audit.pollWaitSeconds()).isEqualTo(3);
                    assertThat(audit.concurrency()).isEqualTo(25);

                    assertThat(properties.subscribedEntitiesOf(EventHandler.DEFAULT_GROUP)).containsExactly("calculator");
                    assertThat(properties.queuePollingPropertiesOf(EventHandler.DEFAULT_GROUP).concurrency()).isEqualTo(25);
                  }));
    }
  }
}
