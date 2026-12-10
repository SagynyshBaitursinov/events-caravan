package dev.baitursinov.caravan.event.sourcing;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;

import java.util.Optional;
import java.util.stream.Stream;

/**
 * Reads back events previously written by a {@link dev.baitursinov.caravan.event.producer.SequencedEventWriter}.
 * Implemented by extenders for a specific storage backend; used by
 * {@link EventSourcedRepository} to restore an entity's state.
 */
public interface EventStore {

  /**
   * Streams an entity's events, in ascending sequence-number order, starting after
   * {@code fromSequenceNumberExclusive}.
   *
   * @param entityReference             identifies the entity whose events to read
   * @param fromSequenceNumberExclusive the sequence number to start after; 0 to read from the
   *                                    beginning
   * @throws EventStoreException if the events cannot be read
   */
  Stream<Event<?>> getEventsOfEntity(EntityReference entityReference,
                                     long fromSequenceNumberExclusive);

  /**
   * Finds the {@code sequenceNumber}-th event of an entity.
   * Consistently returns the event if an event has been written before this call started.
   *
   * @param entityReference identifies the entity whose event to read
   * @param sequenceNumber  the sequence number of the event, starting at 1
   * @return the event, or empty if the entity has no event with that sequence number
   * @throws EventStoreException if {@code sequenceNumber} is not positive, or the event cannot be
   *                             read
   */
  Optional<Event<?>> findSequencedEvent(EntityReference entityReference,
                                        long sequenceNumber);

  /**
   * Checks whether the {@code sequenceNumber}-th event of an entity exists.
   * Consistently returns true if an event has been written before this call started.
   *
   * @param entityReference identifies the entity whose event to check
   * @param sequenceNumber  the sequence number of the event, starting at 1
   * @throws EventStoreException if {@code sequenceNumber} is not positive, or the check cannot be
   *                             performed
   */
  default boolean sequencedEventExists(EntityReference entityReference,
                                       long sequenceNumber) {
    return findSequencedEvent(entityReference, sequenceNumber).isPresent();
  }
}
