package dev.baitursinov.caravan.test;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventConsumers;
import dev.baitursinov.caravan.event.producer.UnsequencedEventProducer;
import dev.baitursinov.caravan.test.event.decorator.ConsumptionTrace;
import dev.baitursinov.caravan.test.value.TestEventPayload;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static dev.baitursinov.caravan.test.event.handler.FlakyGroupFailingEventHandler.FAILING_TEST_FIELD_PREFIX;
import static dev.baitursinov.caravan.test.event.handler.TracingEventHandler.TRACED_TEST_FIELD_PREFIX;
import static dev.baitursinov.caravan.test.event.registration.TestEntityEventsConfiguration.TEST_ENTITY;
import static dev.baitursinov.caravan.test.event.registration.TestEntityEventsConfiguration.TEST_EVENT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventConsumerDecoratorsTest extends AbstractSpringBootTest {

  private static final List<String> DECORATED_HANDLING =
      List.of("outer:before", "inner:before", "handler", "inner:after", "outer:after");

  private static final List<String> DECORATED_WITHOUT_HANDLING =
      List.of("outer:before", "inner:before", "inner:after", "outer:after");

  @Autowired
  UnsequencedEventProducer eventProducer;

  @Autowired
  HandlerGroupEventConsumers handlerGroupEventConsumers;

  @Autowired
  ConsumptionTrace consumptionTrace;

  @Test
  void shouldWrapHandlersOfGroupWithDecoratorsInTheirOrder() {
    var event = testEntityEvent("decorated " + UUID.randomUUID());

    handlerGroupEventConsumers.consumerOf("projections").consume(event);

    assertThat(consumptionTrace.consumptionsOf("projections", event.eventReference()))
        .containsExactly(DECORATED_HANDLING);
  }

  @Test
  void shouldDecorateConsumptionFromQueuesOfEveryGroupWithItsName() {
    var event = testEntityEvent(TRACED_TEST_FIELD_PREFIX + UUID.randomUUID());

    eventProducer.produce(event);

    eventually(() -> {
      assertThat(consumptionTrace.consumptionsOf(DEFAULT_GROUP, event.eventReference()))
          .containsExactly(DECORATED_HANDLING);
      assertThat(consumptionTrace.consumptionsOf("projections", event.eventReference()))
          .containsExactly(DECORATED_HANDLING);
    });
  }

  @Test
  void shouldDecorateConsumptionOfEventNoHandlerOfGroupIsInterestedIn() {
    var event = testEntityEvent("not-of-interest-to-flaky-group " + UUID.randomUUID());

    eventProducer.produce(event);

    eventually(() -> assertThat(consumptionTrace.consumptionsOf("flaky", event.eventReference()))
        .containsExactly(DECORATED_WITHOUT_HANDLING));
  }

  @Test
  void shouldLetDecoratorsSeeFailureOfGroupHandlers() {
    var event = testEntityEvent(FAILING_TEST_FIELD_PREFIX + UUID.randomUUID());

    assertThatThrownBy(() -> handlerGroupEventConsumers.consumerOf("flaky").consume(event))
        .isExactlyInstanceOf(IllegalStateException.class);

    assertThat(consumptionTrace.consumptionsOf("flaky", event.eventReference()))
        .containsExactly(
            List.of(
                "outer:before",
                "inner:before",
                "inner:threw IllegalStateException",
                "outer:threw IllegalStateException"));
  }

  private static Event<TestEventPayload> testEntityEvent(String testField) {
    return Event.<TestEventPayload>unsequenced()
        .entityReference(new EntityReference(TEST_ENTITY, UUID.randomUUID().toString()))
        .eventName(TEST_EVENT)
        .naturalKey(UUID.randomUUID().toString())
        .timestamp(ZonedDateTime.now())
        .payload(new TestEventPayload(testField, "another"))
        .build();
  }
}
