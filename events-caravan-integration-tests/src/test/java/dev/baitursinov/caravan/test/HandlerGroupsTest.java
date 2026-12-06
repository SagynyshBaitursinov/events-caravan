package dev.baitursinov.caravan.test;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.handler.EventHandlerGroupRegistry;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventConsumers;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventMessageConsumers;
import dev.baitursinov.caravan.event.producer.SequencedEventProducer;
import dev.baitursinov.caravan.test.event.decorator.ConsumptionTrace;
import dev.baitursinov.caravan.test.event.handler.FlakyGroupFailingEventHandler;
import dev.baitursinov.caravan.test.event.handler.ProjectionsGroupRecordingEventHandler;
import dev.baitursinov.caravan.test.event.handler.TestEventRecordingEventHandler;
import dev.baitursinov.caravan.test.value.TestEventPayload;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.ZonedDateTime;
import java.util.UUID;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static dev.baitursinov.caravan.test.event.handler.FlakyGroupFailingEventHandler.FAILING_TEST_FIELD_PREFIX;
import static dev.baitursinov.caravan.test.event.registration.TestEntityEventsConfiguration.TEST_ENTITY;
import static dev.baitursinov.caravan.test.event.registration.TestEntityEventsConfiguration.TEST_EVENT;
import static org.assertj.core.api.Assertions.assertThat;

class HandlerGroupsTest extends AbstractSpringBootTest {

  @Autowired
  SequencedEventProducer sequencedEventProducer;

  @Autowired
  EventHandlerGroupRegistry eventHandlerGroupRegistry;

  @Autowired
  HandlerGroupEventConsumers handlerGroupEventConsumers;

  @Autowired
  HandlerGroupEventMessageConsumers handlerGroupEventMessageConsumers;

  @Autowired
  TestEventRecordingEventHandler testEventRecordingEventHandler;

  @Autowired
  ProjectionsGroupRecordingEventHandler projectionsGroupRecordingEventHandler;

  @Autowired
  FlakyGroupFailingEventHandler flakyGroupFailingEventHandler;

  @Autowired
  ConsumptionTrace consumptionTrace;

  @Test
  void shouldGroupHandlersByTheGroupTheyBelongTo() {
    assertThat(eventHandlerGroupRegistry.groupNames())
        .containsExactlyInAnyOrder(
            DEFAULT_GROUP,
            "projections",
            "flaky");

    assertThat(eventHandlerGroupRegistry.handlersOf("projections"))
        .containsExactly(projectionsGroupRecordingEventHandler);
    assertThat(eventHandlerGroupRegistry.handlersOf("flaky"))
        .containsExactly(flakyGroupFailingEventHandler);
    assertThat(eventHandlerGroupRegistry.handlersOf(DEFAULT_GROUP))
        .contains(testEventRecordingEventHandler)
        .doesNotContain(projectionsGroupRecordingEventHandler, flakyGroupFailingEventHandler);

    assertThat(handlerGroupEventConsumers.groupNames())
        .isEqualTo(eventHandlerGroupRegistry.groupNames());
    assertThat(handlerGroupEventMessageConsumers.groupNames())
        .isEqualTo(eventHandlerGroupRegistry.groupNames());
  }

  @Test
  void shouldDeliverEventToEveryGroupSubscribedToItsEntity() {
    var testField = "every group " + UUID.randomUUID();
    var event = Event.sequenced()
        .entityReference(new EntityReference(TEST_ENTITY, UUID.randomUUID().toString()))
        .eventName(TEST_EVENT)
        .sequenceNumber(1)
        .timestamp(ZonedDateTime.now())
        .payload(new TestEventPayload(testField, "another"))
        .build();

    sequencedEventProducer.produce(event);

    eventually(() -> {
      assertThat(testEventRecordingEventHandler.receivedEventsWithTestField(testField))
          .hasSize(1);
      assertThat(projectionsGroupRecordingEventHandler.receivedEventsOf(event.eventReference()))
          .singleElement()
          .satisfies(received -> assertThat(received.payload()).isEqualTo(event.payload()));
    });
  }

  @Test
  void shouldNotLetFailureOfOneGroupAffectOtherGroupsSubscribedToSameEntity() {
    var testField = FAILING_TEST_FIELD_PREFIX + UUID.randomUUID();
    var event = Event.sequenced()
        .entityReference(new EntityReference(TEST_ENTITY, UUID.randomUUID().toString()))
        .eventName(TEST_EVENT)
        .sequenceNumber(1)
        .timestamp(ZonedDateTime.now())
        .payload(new TestEventPayload(testField, "another"))
        .build();

    sequencedEventProducer.produce(event);

    eventually(() -> {
      assertThat(consumptionTrace.consumptionsOf("flaky", event.eventReference()))
          .isNotEmpty()
          .allSatisfy(steps -> assertThat(steps).last().isEqualTo("outer:threw IllegalStateException"));
      assertThat(testEventRecordingEventHandler.receivedEventsWithTestField(testField))
          .hasSize(1);
      assertThat(projectionsGroupRecordingEventHandler.receivedEventsOf(event.eventReference()))
          .hasSize(1);
    });
  }
}
