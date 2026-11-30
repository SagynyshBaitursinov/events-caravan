package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.EventConsumer;
import dev.baitursinov.caravan.event.serialization.EventDeserializer;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@NullMarked
class HandlerGroupEventMessageConsumersTest {

  static final String PROJECTIONS = "projections";
  static final String MESSAGE_BODY = "serialized event";

  static class RecordingHandler implements EventHandler<String> {

    final List<Event<String>> handledEvents = new ArrayList<>();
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

  final Event<String> event = Event.<String>sequenced()
      .entityReference(new EntityReference("calculator", "1"))
      .eventName("added")
      .sequenceNumber(1)
      .timestamp(ZonedDateTime.now())
      .payload("payload")
      .build();

  final List<String> deserializedMessages = new ArrayList<>();
  final EventDeserializer eventDeserializer = messageBody -> {
    deserializedMessages.add(messageBody);
    return event;
  };

  final RecordingHandler defaultGroupHandler = new RecordingHandler(DEFAULT_GROUP);
  final RecordingHandler projectionsHandler = new RecordingHandler(PROJECTIONS);
  final EventHandlerGroupRegistry registry =
      EventHandlerGroupRegistry.createFor(List.of(defaultGroupHandler, projectionsHandler));

  @Test
  void createsMessageConsumerOfEveryGroupDispatchingOnlyToItsHandlers() {
    var messageConsumers = HandlerGroupEventMessageConsumers.createFor(
        HandlerGroupEventConsumers.createFor(registry, List.of()), eventDeserializer);

    messageConsumers.consumerOf(PROJECTIONS).consume(MESSAGE_BODY);

    assertThat(messageConsumers.groupNames()).containsExactly(DEFAULT_GROUP, PROJECTIONS);
    assertThat(deserializedMessages).containsExactly(MESSAGE_BODY);
    assertThat(projectionsHandler.handledEvents).containsExactly(event);
    assertThat(defaultGroupHandler.handledEvents).isEmpty();
  }

  @Test
  void deliversToDecoratedConsumerOfGroup() {
    var decoratedGroups = new ArrayList<String>();
    EventConsumerDecorator recordingDecorator = (groupName, delegate) -> (EventConsumer) consumedEvent -> {
      decoratedGroups.add(groupName);
      delegate.consume(consumedEvent);
    };
    var messageConsumers = HandlerGroupEventMessageConsumers.createFor(
        HandlerGroupEventConsumers.createFor(registry, List.of(recordingDecorator)), eventDeserializer);

    messageConsumers.consumerOf(PROJECTIONS).consume(MESSAGE_BODY);

    assertThat(decoratedGroups).containsExactly(PROJECTIONS);
    assertThat(projectionsHandler.handledEvents).containsExactly(event);
  }

  @Test
  void createsMessageConsumersOnce() {
    var messageConsumers = HandlerGroupEventMessageConsumers.createFor(
        HandlerGroupEventConsumers.createFor(registry, List.of()), eventDeserializer);

    assertThat(messageConsumers.consumerOf(DEFAULT_GROUP)).isSameAs(messageConsumers.consumerOf(DEFAULT_GROUP));
  }

  @Test
  void failsForGroupWithoutHandlers() {
    var messageConsumers = HandlerGroupEventMessageConsumers.createFor(
        HandlerGroupEventConsumers.createFor(registry, List.of()), eventDeserializer);

    assertThatThrownBy(() -> messageConsumers.consumerOf("unknown"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown");
  }
}
