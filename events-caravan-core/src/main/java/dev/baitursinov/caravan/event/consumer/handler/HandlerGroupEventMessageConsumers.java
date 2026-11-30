package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.event.consumer.EventMessageConsumer;
import dev.baitursinov.caravan.event.serialization.EventDeserializer;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The {@link EventMessageConsumer} of every handler group of a {@link HandlerGroupEventConsumers},
 * each deserializing serialized event messages for the group's consumer.
 * <p>
 * Consumers are created once. Transports delivering serialized event messages are expected to
 * deliver the messages of each group to its corresponding consumer retrieved from this class.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class HandlerGroupEventMessageConsumers {

  private final Map<String, EventMessageConsumer> messageConsumersByGroup;

  /**
   * Creates the message consumer of every group of the given consumers.
   *
   * @param handlerGroupEventConsumers the consumers of the groups
   * @param eventDeserializer          deserializes the messages for every group
   */
  public static HandlerGroupEventMessageConsumers createFor(HandlerGroupEventConsumers handlerGroupEventConsumers,
                                                            EventDeserializer eventDeserializer) {
    var messageConsumersByGroup = new LinkedHashMap<String, EventMessageConsumer>();

    for (String groupName : handlerGroupEventConsumers.groupNames()) {
      messageConsumersByGroup.put(
          groupName,
          new EventMessageConsumer(eventDeserializer, handlerGroupEventConsumers.consumerOf(groupName)));
    }

    return new HandlerGroupEventMessageConsumers(messageConsumersByGroup);
  }

  public Set<String> groupNames() {
    return Collections.unmodifiableSet(messageConsumersByGroup.keySet());
  }

  /**
   * The message consumer of the given group.
   *
   * @throws IllegalArgumentException if no handler belongs to the group
   */
  public EventMessageConsumer consumerOf(String groupName) {
    var messageConsumer = messageConsumersByGroup.get(groupName);
    if (messageConsumer == null) {
      throw new IllegalArgumentException("No EventHandler belongs to handler group %s".formatted(groupName));
    }
    return messageConsumer;
  }
}
