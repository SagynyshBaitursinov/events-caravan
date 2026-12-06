package dev.baitursinov.caravan.test.event.decorator;

import dev.baitursinov.caravan.event.consumer.handler.EventConsumerDecorator;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

@Configuration
@RequiredArgsConstructor
public class EventConsumerDecoratorsConfiguration {

  private final ConsumptionTrace consumptionTrace;

  @Bean
  @Order(1)
  EventConsumerDecorator outerRecordingEventConsumerDecorator() {
    return (groupName, delegate) -> event -> {
      consumptionTrace.begin();
      try {
        consumptionTrace.record("outer:before");
        delegate.consume(event);
        consumptionTrace.record("outer:after");
      } catch (RuntimeException exception) {
        consumptionTrace.record("outer:threw " + exception.getClass().getSimpleName());
        throw exception;
      } finally {
        consumptionTrace.end(groupName, event);
      }
    };
  }

  @Bean
  @Order(2)
  EventConsumerDecorator innerRecordingEventConsumerDecorator() {
    return (_, delegate) -> event -> {
      try {
        consumptionTrace.record("inner:before");
        delegate.consume(event);
        consumptionTrace.record("inner:after");
      } catch (RuntimeException exception) {
        consumptionTrace.record("inner:threw " + exception.getClass().getSimpleName());
        throw exception;
      }
    };
  }
}
