package dev.baitursinov.caravan.test.event.handler;

import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.EventReference;
import dev.baitursinov.caravan.event.consumer.handler.EventHandler;
import dev.baitursinov.caravan.test.event.decorator.ConsumptionTrace;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

@Component
@RequiredArgsConstructor
public class ProjectionsGroupRecordingEventHandler implements EventHandler<Object> {

  private final ConsumptionTrace consumptionTrace;

  private final Queue<Event<Object>> receivedEvents = new ConcurrentLinkedQueue<>();

  @Override
  public String group() {
    return "projections";
  }

  @Override
  public boolean isOfInterest(Event<Object> event) {
    return true;
  }

  @Override
  public void handle(Event<Object> event) {
    consumptionTrace.record("handler");
    receivedEvents.add(event);
  }

  public List<Event<Object>> receivedEventsOf(EventReference eventReference) {
    return receivedEvents.stream()
        .filter(event -> event.eventReference().equals(eventReference))
        .toList();
  }
}
