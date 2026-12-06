package dev.baitursinov.caravan.test.event.decorator;

import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.EventReference;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

@Component
public class ConsumptionTrace {

  private final ThreadLocal<@Nullable List<String>> currentConsumptionSteps = new ThreadLocal<>();
  private final Map<Key, Queue<List<String>>> consumptionsByGroupAndEvent = new ConcurrentHashMap<>();

  private record Key(String groupName,
                     EventReference eventReference) {
  }

  void begin() {
    currentConsumptionSteps.set(new ArrayList<>());
  }

  public void record(String step) {
    var steps = currentConsumptionSteps.get();
    if (steps == null) {
      throw new IllegalStateException(
          "Cannot record step '%s': no consumption is being traced on this thread".formatted(step));
    }
    steps.add(step);
  }

  void end(String groupName, Event<?> event) {
    var steps = currentConsumptionSteps.get();
    currentConsumptionSteps.remove();
    if (steps == null) {
      return;
    }
    consumptionsByGroupAndEvent
        .computeIfAbsent(
            new Key(groupName, event.eventReference()),
            _ -> new ConcurrentLinkedQueue<>())
        .add(List.copyOf(steps));
  }

  public List<List<String>> consumptionsOf(String groupName, EventReference eventReference) {
    var consumptions = consumptionsByGroupAndEvent.get(new Key(groupName, eventReference));
    return consumptions == null ? List.of() : List.copyOf(consumptions);
  }
}
