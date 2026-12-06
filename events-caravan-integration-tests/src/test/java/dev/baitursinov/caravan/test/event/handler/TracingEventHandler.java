package dev.baitursinov.caravan.test.event.handler;

import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.handler.EventHandler;
import dev.baitursinov.caravan.test.event.decorator.ConsumptionTrace;
import dev.baitursinov.caravan.test.value.TestEventPayload;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class TracingEventHandler implements EventHandler<TestEventPayload> {

  public static final String TRACED_TEST_FIELD_PREFIX = "traced ";

  private final ConsumptionTrace consumptionTrace;

  @Override
  public boolean isOfInterest(Event<TestEventPayload> event) {
    return event.payload().testField().startsWith(TRACED_TEST_FIELD_PREFIX);
  }

  @Override
  public void handle(Event<TestEventPayload> event) {
    consumptionTrace.record("handler");
  }
}
