package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.event.Event;

/**
 * Handles events whose payload is of type {@code T}. Implemented by applications and registered
 * with a {@link HandlerBasedEventConsumer}, which dispatches each event to every handler whose
 * {@code T} matches the event's payload type and that reports interest via
 * {@link #isOfInterest(Event)}.
 * <p>
 * It's important that EventHandlers are idempotent and tolerant of out-of-order arrival.
 * <p>
 * Each handler belongs to exactly one handler group, named by {@link #group()}. Handlers of a
 * group are consumed independently of other groups: a failing or slow handler only affects
 * redelivery and throughput of its own group.
 *
 * @param <T> the payload type this handler is interested in
 */
public interface EventHandler<T> {

  String DEFAULT_GROUP = "default";

  /**
   * The name of the handler group this handler belongs to. Defaults to {@value #DEFAULT_GROUP}.
   * Which events a group receives, and how, is configured by the transport in use.
   */
  default String group() {
    return DEFAULT_GROUP;
  }

  /**
   * Whether this handler wants to process the given event. Called only after the event's
   * payload type has already been matched against {@code T}.
   */
  boolean isOfInterest(Event<T> event);

  /**
   * Processes the given event. Called only when {@link #isOfInterest(Event)} returned {@code true}.
   */
  void handle(Event<T> event);
}
