package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.EventConsumer;
import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@NullMarked
class HandlerGroupEventConsumersTest {

  static final String PROJECTIONS = "projections";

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

  final RecordingHandler defaultGroupHandler = new RecordingHandler(DEFAULT_GROUP);
  final RecordingHandler projectionsHandler = new RecordingHandler(PROJECTIONS);
  final EventHandlerGroupRegistry registry =
      EventHandlerGroupRegistry.createFor(List.of(defaultGroupHandler, projectionsHandler));

  @Test
  void createsConsumerOfEveryGroupDispatchingOnlyToItsHandlers() {
    var consumers = HandlerGroupEventConsumers.createFor(registry, List.of());
    var event = event();

    consumers.consumerOf(PROJECTIONS).consume(event);

    assertThat(consumers.groupNames()).containsExactly(DEFAULT_GROUP, PROJECTIONS);
    assertThat(projectionsHandler.handledEvents).containsExactly(event);
    assertThat(defaultGroupHandler.handledEvents).isEmpty();
  }

  @Test
  void createsConsumersOnce() {
    var consumers = HandlerGroupEventConsumers.createFor(registry, List.of());

    assertThat(consumers.consumerOf(DEFAULT_GROUP)).isSameAs(consumers.consumerOf(DEFAULT_GROUP));
  }

  @Test
  void appliesDecoratorsInOrderWithFirstOutermost() {
    var calls = new ArrayList<String>();
    var consumers = HandlerGroupEventConsumers.createFor(
        registry,
        List.of(recordingDecorator("outer", calls), recordingDecorator("inner", calls)));

    consumers.consumerOf(PROJECTIONS).consume(event());

    assertThat(calls).containsExactly(
        "outer before projections", "inner before projections", "inner after projections", "outer after projections");
    assertThat(projectionsHandler.handledEvents).hasSize(1);
  }

  @Test
  @SuppressWarnings("DataFlowIssue")
  void failsWhenDecoratorReturnsNoConsumer() {
    EventConsumerDecorator nullReturningDecorator = (_, _) -> null;

    assertThatThrownBy(() -> HandlerGroupEventConsumers.createFor(registry, List.of(nullReturningDecorator)))
        .isInstanceOf(EventHandlerSetupException.class)
        .hasMessageContaining(DEFAULT_GROUP);
  }

  @Test
  void failsForGroupWithoutHandlers() {
    var consumers = HandlerGroupEventConsumers.createFor(registry, List.of());

    assertThatThrownBy(() -> consumers.consumerOf("unknown"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("unknown");
  }

  private static EventConsumerDecorator recordingDecorator(String name, List<String> calls) {
    return (groupName, delegate) -> (EventConsumer) event -> {
      calls.add(name + " before " + groupName);
      delegate.consume(event);
      calls.add(name + " after " + groupName);
    };
  }

  private static Event<String> event() {
    return Event.<String>sequenced()
        .entityReference(new EntityReference("calculator", "1"))
        .eventName("added")
        .sequenceNumber(1)
        .timestamp(ZonedDateTime.now())
        .payload("payload")
        .build();
  }
}
