package dev.baitursinov.caravan.event.consumer.handler;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.baitursinov.caravan.utils.TextUtils.hasText;

/**
 * The handler groups of an application, as named by its {@link EventHandler}s through
 * {@link EventHandler#group()}, together with the handlers belonging to each. A group is present
 * only if at least one handler belongs to it.
 * <p>
 * Which events a group receives, and how, is up to the transport in use.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class EventHandlerGroupRegistry {

  private final Map<String, List<EventHandler<?>>> handlersByGroup;

  /**
   * Builds a registry from the given handlers.
   *
   * @throws EventHandlerSetupException if any handler reports a {@code null} or blank group
   */
  public static EventHandlerGroupRegistry createFor(
      Collection<? extends EventHandler<?>> eventHandlers) {

    var handlersByGroup = new LinkedHashMap<String, List<EventHandler<?>>>();

    for (EventHandler<?> eventHandler : eventHandlers) {
      var groupName = eventHandler.group();
      if (!hasText(groupName)) {
        throw new EventHandlerSetupException(
            "%s must belong to a non-blank group".formatted(eventHandler.getClass().getName()));
      }
      handlersByGroup
          .computeIfAbsent(
              groupName,
              ignored -> new ArrayList<>())
          .add(eventHandler);
    }

    handlersByGroup.forEach((groupName, handlers) ->
        log.info("Handler group {} has handlers {}", groupName, handlerClassNames(handlers)));

    return new EventHandlerGroupRegistry(handlersByGroup);
  }

  public Set<String> groupNames() {
    return Collections.unmodifiableSet(handlersByGroup.keySet());
  }

  public List<EventHandler<?>> handlersOf(String groupName) {
    return Collections.unmodifiableList(
        handlersByGroup.getOrDefault(groupName, List.of()));
  }

  private static List<String> handlerClassNames(List<EventHandler<?>> handlers) {
    return handlers.stream()
        .map(handler -> handler.getClass().getName())
        .toList();
  }
}
