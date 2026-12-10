package dev.baitursinov.caravan.test;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.SequencedEventReference;
import dev.baitursinov.caravan.event.sourcing.EventStore;
import dev.baitursinov.caravan.event.sourcing.EventStoreException;
import dev.baitursinov.caravan.test.event.sourcing.entity.calculator.Calculator;
import dev.baitursinov.caravan.test.event.sourcing.entity.calculator.CalculatorRepository;
import dev.baitursinov.caravan.test.value.NumberCarryingPayload;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;

import static dev.baitursinov.caravan.test.event.registration.CalculatorEventsConfiguration.NUMBER_ADDED;
import static dev.baitursinov.caravan.test.event.registration.CalculatorEventsConfiguration.NUMBER_SUBTRACTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventStoreSequencedEventLookupTest extends AbstractSpringBootTest {

  @Autowired
  EventStore eventStore;

  @Autowired
  CalculatorRepository repository;

  @Test
  void shouldFindSequencedEventsAcrossPartitionSlices() {
    String entityId = UUID.randomUUID().toString();
    Calculator entity = Calculator.createNew(entityId);
    for (int i = 1; i <= 10; i++) {
      entity.addNumber(i);
    }
    entity.subtractNumber(11L);
    repository.save(entity);

    var entityReference = entity.entityReference();

    assertThat(eventStore.findSequencedEvent(entityReference, 1))
        .hasValueSatisfying(event -> {
          assertThat(event.eventReference())
              .isEqualTo(new SequencedEventReference(entityReference, 1, NUMBER_ADDED));
          assertThat(event.payload()).isEqualTo(new NumberCarryingPayload(1L));
        });

    assertThat(eventStore.findSequencedEvent(entityReference, 11))
        .hasValueSatisfying(event -> {
          assertThat(event.eventReference())
              .isEqualTo(new SequencedEventReference(entityReference, 11, NUMBER_SUBTRACTED));
          assertThat(event.payload()).isEqualTo(new NumberCarryingPayload(11L));
        });

    assertThat(eventStore.findSequencedEvent(entityReference, 12)).isEmpty();
  }

  @Test
  void shouldCheckExistenceOfSequencedEvents() {
    String entityId = UUID.randomUUID().toString();
    Calculator entity = Calculator.createNew(entityId);
    for (int i = 0; i < 11; i++) {
      entity.addNumber(1L);
    }
    repository.save(entity);

    var entityReference = entity.entityReference();

    assertThat(eventStore.sequencedEventExists(entityReference, 1)).isTrue();
    assertThat(eventStore.sequencedEventExists(entityReference, 11)).isTrue();
    assertThat(eventStore.sequencedEventExists(entityReference, 12)).isFalse();
  }

  @Test
  void shouldNotFindEventsOfNonExistingEntity() {
    var entityReference = new EntityReference("calculator", UUID.randomUUID().toString());

    assertThat(eventStore.findSequencedEvent(entityReference, 1)).isEmpty();
    assertThat(eventStore.sequencedEventExists(entityReference, 1)).isFalse();
  }

  @Test
  void shouldRejectNonPositiveSequenceNumbers() {
    var entityReference = new EntityReference("calculator", UUID.randomUUID().toString());

    assertThatThrownBy(() -> eventStore.findSequencedEvent(entityReference, 0))
        .isExactlyInstanceOf(EventStoreException.class);
    assertThatThrownBy(() -> eventStore.sequencedEventExists(entityReference, 0))
        .isExactlyInstanceOf(EventStoreException.class);
  }
}
