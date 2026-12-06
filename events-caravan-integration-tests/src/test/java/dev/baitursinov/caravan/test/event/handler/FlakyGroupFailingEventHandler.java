package dev.baitursinov.caravan.test.event.handler;

import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.consumer.handler.EventHandler;
import dev.baitursinov.caravan.test.value.TestEventPayload;
import org.springframework.stereotype.Component;

@Component
public class FlakyGroupFailingEventHandler implements EventHandler<TestEventPayload> {

  public static final String FAILING_TEST_FIELD_PREFIX = "fail-in-flaky-group ";

  @Override
  public String group() {
    return "flaky";
  }

  @Override
  public boolean isOfInterest(Event<TestEventPayload> event) {
    return event.payload().testField().startsWith(FAILING_TEST_FIELD_PREFIX);
  }

  @Override
  public void handle(Event<TestEventPayload> event) {
    throw new IllegalStateException(
        "Failing on purpose: " + event.payload().testField());
  }
}
