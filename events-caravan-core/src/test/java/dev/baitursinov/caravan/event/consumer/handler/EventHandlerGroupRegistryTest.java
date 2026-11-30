package dev.baitursinov.caravan.event.consumer.handler;

import dev.baitursinov.caravan.event.Event;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.baitursinov.caravan.event.consumer.handler.EventHandler.DEFAULT_GROUP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@NullMarked
class EventHandlerGroupRegistryTest {

  static final String PROJECTIONS = "projections";

  @SuppressWarnings({"ClassCanBeRecord", "DataFlowIssue"})
  static class GroupedEventHandler implements EventHandler<Object> {

    private final @Nullable String group;

    GroupedEventHandler(@Nullable String group) {
      this.group = group;
    }

    @Override
    public String group() {
      return group;
    }

    @Override
    public boolean isOfInterest(Event<Object> event) {
      return true;
    }

    @Override
    public void handle(Event<Object> event) {
    }
  }

  static class UngroupedEventHandler implements EventHandler<Object> {

    @Override
    public boolean isOfInterest(Event<Object> event) {
      return true;
    }

    @Override
    public void handle(Event<Object> event) {
    }
  }

  @Test
  void handlersBelongToDefaultGroupUnlessTheyOverrideIt() {
    assertThat(new UngroupedEventHandler().group()).isEqualTo(DEFAULT_GROUP);
  }

  @Test
  void holdsGroupsNamedByHandlersWithTheirHandlersInOrder() {
    var projectionsHandler = new GroupedEventHandler(PROJECTIONS);
    var defaultHandler = new GroupedEventHandler(DEFAULT_GROUP);
    var ungroupedHandler = new UngroupedEventHandler();

    var registry = EventHandlerGroupRegistry.createFor(List.of(projectionsHandler, defaultHandler, ungroupedHandler));

    assertThat(registry.groupNames()).containsExactly(PROJECTIONS, DEFAULT_GROUP);
    assertThat(registry.handlersOf(DEFAULT_GROUP)).containsExactly(defaultHandler, ungroupedHandler);
    assertThat(registry.handlersOf(PROJECTIONS)).containsExactly(projectionsHandler);
    assertThat(registry.handlersOf("unknown")).isEmpty();
  }

  @Test
  void holdsOnlyGroupsHavingHandlers() {
    var registry = EventHandlerGroupRegistry.createFor(List.of(new GroupedEventHandler(PROJECTIONS)));

    assertThat(registry.groupNames()).containsExactly(PROJECTIONS);
    assertThat(registry.handlersOf(DEFAULT_GROUP)).isEmpty();
  }

  @Test
  void holdsNoGroupsWithoutHandlers() {
    assertThat(EventHandlerGroupRegistry.createFor(List.of()).groupNames()).isEmpty();
  }

  @Test
  void failsOnBlankGroup() {
    assertThatThrownBy(() -> EventHandlerGroupRegistry.createFor(List.of(new GroupedEventHandler(" "))))
        .isInstanceOf(EventHandlerSetupException.class)
        .hasMessageContaining(GroupedEventHandler.class.getName());
  }

  @Test
  void failsOnNullGroup() {
    assertThatThrownBy(() -> EventHandlerGroupRegistry.createFor(List.of(new GroupedEventHandler(null))))
        .isInstanceOf(EventHandlerSetupException.class);
  }
}
