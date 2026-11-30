package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.event.consumer.EventConsumer;

/**
 * Wraps the {@link EventConsumer} of a handler group, to run code around the consumption of
 * every event by the group as a whole, e.g. to set up logging context, a transaction, metrics.
 * <p>
 * Any number of decorators may be present. They are applied in order to the consumer of every
 * group, the first one being the outermost.
 * <p>
 * The delegate must be called for the group's handlers to receive the event.
 */
@FunctionalInterface
public interface EventConsumerDecorator {

  /**
   * Decorates the consumer of the given group.
   *
   * @param groupName the name of the group the consumer belongs to
   * @param delegate  the consumer to decorate
   * @return the decorated consumer
   */
  EventConsumer decorate(String groupName, EventConsumer delegate);
}
