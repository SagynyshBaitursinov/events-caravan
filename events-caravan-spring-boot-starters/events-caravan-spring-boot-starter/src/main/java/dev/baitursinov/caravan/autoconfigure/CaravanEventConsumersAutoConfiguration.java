package dev.baitursinov.caravan.autoconfigure;

import dev.baitursinov.caravan.event.consumer.handler.EventConsumerDecorator;
import dev.baitursinov.caravan.event.consumer.handler.EventHandler;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventConsumers;
import dev.baitursinov.caravan.event.consumer.handler.HandlerGroupEventMessageConsumers;
import dev.baitursinov.caravan.event.consumer.handler.EventHandlerGroupRegistry;
import dev.baitursinov.caravan.event.serialization.EventDeserializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration(after = CaravanJacksonSerializationAutoConfiguration.class)
public class CaravanEventConsumersAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  public EventHandlerGroupRegistry eventHandlerGroupRegistry(
      ObjectProvider<EventHandler<?>> eventHandlers) {

    return EventHandlerGroupRegistry.createFor(
        eventHandlers.orderedStream().toList());
  }

  @Bean
  @ConditionalOnMissingBean
  public HandlerGroupEventConsumers handlerGroupEventConsumers(
      EventHandlerGroupRegistry eventHandlerGroupRegistry,
      ObjectProvider<EventConsumerDecorator> eventConsumerDecorators) {

    return HandlerGroupEventConsumers.createFor(
        eventHandlerGroupRegistry,
        eventConsumerDecorators.orderedStream().toList());
  }

  @Bean
  @ConditionalOnBean(EventDeserializer.class)
  @ConditionalOnMissingBean
  public HandlerGroupEventMessageConsumers handlerGroupEventMessageConsumers(
      HandlerGroupEventConsumers handlerGroupEventConsumers,
      EventDeserializer eventDeserializer) {

    return HandlerGroupEventMessageConsumers.createFor(
        handlerGroupEventConsumers,
        eventDeserializer);
  }
}
