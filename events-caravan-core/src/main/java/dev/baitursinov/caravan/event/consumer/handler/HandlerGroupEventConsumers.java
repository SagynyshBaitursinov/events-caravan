package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.event.consumer.EventConsumer;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@link EventConsumer} of every handler group of an {@link EventHandlerGroupRegistry}, each
 * dispatching to the group's handlers with a {@link HandlerBasedEventConsumer}, wrapped by the
 * {@link EventConsumerDecorator}s.
 * <p>
 * Consumers are created once. Transports are expected to deliver the events of each group to its corresponding
 * consumer retrieved from this class.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class HandlerGroupEventConsumers  {

  private final Map<String, EventConsumer> consumersByGroup;

  /**
   * Creates the consumer of every group of the given registry.
   *
   * @param eventHandlerGroupRegistry the groups and their handlers
   * @param decorators                applied to the consumer of every group, the first one being the
   *                                  outermost
   * @throws EventHandlerSetupException if a decorator returns {@code null}
   */
  @SuppressWarnings("ConstantValue")
  public static HandlerGroupEventConsumers createFor(EventHandlerGroupRegistry eventHandlerGroupRegistry,
                                                     List<EventConsumerDecorator> decorators) {
    var consumersByGroup = new LinkedHashMap<String, EventConsumer>();

    for (String groupName : eventHandlerGroupRegistry.groupNames()) {
      EventConsumer consumer = new HandlerBasedEventConsumer(eventHandlerGroupRegistry.handlersOf(groupName));

      for (EventConsumerDecorator decorator : decorators.reversed()) {
        consumer = decorator.decorate(groupName, consumer);
        if (consumer == null) {
          throw new EventHandlerSetupException(
              "%s returned no consumer for handler group %s"
                  .formatted(decorator.getClass().getName(), groupName));
        }
      }

      consumersByGroup.put(groupName, consumer);
    }

    return new HandlerGroupEventConsumers(consumersByGroup);
  }

  public Set<String> groupNames() {
    return Collections.unmodifiableSet(consumersByGroup.keySet());
  }

  /**
   * The consumer of the given group.
   *
   * @throws IllegalArgumentException if no handler belongs to the group
   */
  public EventConsumer consumerOf(String groupName) {
    var consumer = consumersByGroup.get(groupName);
    if (consumer == null) {
      throw new IllegalArgumentException("No EventHandler belongs to handler group %s".formatted(groupName));
    }
    return consumer;
  }
}
