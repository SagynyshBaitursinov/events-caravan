# Handler groups

Every [event handler](04-event-handlers.md) belongs to the `default` group unless it overrides `group()`. Like a Kafka
consumer group, each group receives its own copy of every event and polls its own queues, so a failing or slow handler
affects only its own group.

![Handler groups diagram](../../diagrams/handler-groups.png)

## Declare a group

```java

@Component
public class OrderProjectionHandler implements EventHandler<OrderPayload> {

  @Override
  public String group() {
    return "projections";
  }

  // isOfInterest(...), handle(...)
}
```

A group exists as soon as a handler names it. Group names consist of lowercase letters, digits and `-` only.

> [!NOTE]
>- Spring Boot starters autoconfigure `EventHandlerGroupRegistry`, `HandlerGroupEventConsumers` and
   > `HandlerGroupEventMessageConsumers`, holding each group's handlers, `EventConsumer` and `EventMessageConsumer`.
   > Each can be replaced by an application's own bean.

## Customize consumption

An `EventConsumerDecorator` wraps each group's consumer, around all of its handlers of an event, e.g. for logging
context, a transaction or a span. Any `EventConsumerDecorator` Spring bean is applied automatically by Spring Boot
starters. Several decorators apply in `@Order`, the first one being the outermost:

```java

@Bean
EventConsumerDecorator handlerGroupLoggingContext() {
  return (groupName, delegate) -> event -> {
    MDC.put("handlerGroup", groupName);
    try {
      delegate.consume(event);
    } finally {
      MDC.remove("handlerGroup");
    }
  };
}
```

A decorator runs once per event the group receives, around all of the group's handlers,
including events none of them is interested in.

## With the SQS starter

`subscribed-entities` and the polling properties are defaults for every group, and an entry under `groups` overrides
them for one group:

```yaml
caravan:
  event:
    consuming:
      sqs:
        queue-name-prefix: my-app
        subscribed-entities: [ calculator ]
        concurrency: 10
        groups:
          projections:
            subscribed-entities: [ order, customer ]
            concurrency: 3
```

Each group polls one queue per subscribed entity: `{queue-name-prefix}_{entityName}` for the `default` group,
`{queue-name-prefix}_{groupName}_{entityName}` for others. See
[Configuration properties](../aws-reference-implementation.md#configuration-properties).

> [!IMPORTANT]
>- Create and subscribe a group's queues before deploying its handlers, otherwise startup fails. A new group receives
   > only events published after its queues are subscribed.
>- Unsubscribe and delete the queues of a group with no handlers left, as they are no longer polled.
>- Moving a handler to another group: subscribe the new group's queues first, then deploy. The handler receives some
   > events twice, which its idempotency must tolerate.

> [!NOTE]
>- Only groups having handlers are polled. If the application has no `EventHandler` at all, nothing is polled 
   > and a warning is logged if subscribed-entities is configured.
>- Startup fails on an entry under `caravan.event.consuming.sqs.groups` that no `EventHandler` belongs to,
   > a group without subscribed entities, an unregistered entity, or a group name or `queue-name-prefix` with other
   > characters than lowercase letters, digits and `-`.
>- All groups share the application's `SqsClient`. Size its HTTP connection pool above the sum of pollers and
   > `deletion.concurrency` over all polled queues.

---
Previous: [Event handlers](04-event-handlers.md)
