# Handler groups

All [event handlers](04-event-handlers.md) belong to the `default` group unless they override `group()`. Each group
receives its own copy of every event of its subscribed entities, so a failing handler causes redelivery only within its
group, and a slow one uses only its group's consumption capacity. A handler group behaves like a Kafka consumer group:
every group receives each event, and instances of the application share the work within a group.

Groups are optional: an application whose handlers all stay in `default` needs nothing from this page.

## Declare a group

```java

@Component
public class OrderProjectionHandler implements EventHandler<OrderPayload> {

  @Override
  public String group() {
    return Groups.PROJECTIONS;
  }

  // isOfInterest(...), handle(...)
}
```

A group exists as soon as a handler names it. Which events a group receives is set up for the transport in use, see
[With the SQS starter](#with-the-sqs-starter).

Spring Boot starters set up three beans, each of which an application may replace with its own:

- `EventHandlerGroupRegistry` holds every group, the `default` one included, with its handlers.
- `HandlerGroupEventConsumers` holds the `EventConsumer` of every group, dispatching deserialized events to the group's
  handlers, wrapped by the [decorators](#customize-consumption).
- `HandlerGroupEventMessageConsumers` holds the `EventMessageConsumer` of every group, deserializing event messages with
  the `EventDeserializer` for the group's `EventConsumer`. Transports delivering serialized event messages, such as the
  SQS starter, deliver each group's messages to it, and poll exactly the groups it holds. It is set up only when an
  `EventDeserializer` bean is present, e.g. autoconfigured with a single Jackson `JsonMapper`.

## Customize consumption

An `EventConsumerDecorator` bean wraps the consumer of every group, around all of the group's handlers of an event,
e.g. for logging context, a transaction or a span. Any number of them may be declared; they apply in their `@Order`,
the first one being the outermost:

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

> [!NOTE]
> Decorators act on deserialized events only, without access to the message they arrived in, e.g. its attributes.

## With the SQS starter

Every group a handler names is polled, and only those: without handlers, an application polls no queues. The
`caravan.event.consuming.sqs.subscribed-entities` and polling properties are the defaults of every group. An entry under
`caravan.event.consuming.sqs.groups`, keyed by the group name, overrides any of them for one group; every property it
leaves out keeps its default:

```yaml
caravan:
  event:
    consuming:
      sqs:
        queue-name-prefix: my-app
        subscribed-entities: [ calculator ]          # every group, unless overridden
        concurrency: 10                              # every group, unless overridden
        groups:
          projections:
            subscribed-entities: [ order, customer ] # replaces the default entities
            concurrency: 3
            deletion:
              max-batch-size: 5                      # other deletion properties keep their defaults
          default:                                   # the default group can be overridden too
            concurrency: 20
```

`queue-name-prefix` and `graceful-shutdown-seconds` apply to all groups and cannot be overridden.

### Queues

Every group polls one queue per subscribed entity: `{queue-name-prefix}_{entityName}` for the `default` group, and
`{queue-name-prefix}_{groupName}_{entityName}` for others. Each of these queues must exist and be subscribed to the
entity's topic. Group names may contain letters, digits and `-` only, as they are part of queue names. Queue names must
not exceed 80 characters.

A group without overrides of `subscribed-entities` polls a queue for every entity of the default
`subscribed-entities`. Override `subscribed-entities` of a group whose handlers need fewer entities, instead of
creating queues the group does not need.

### Environment variables

Environment variables, such as `CARAVAN_EVENT_CONSUMING_SQS_GROUPS_PROJECTIONS_CONCURRENCY`, can override only groups whose
names are lowercase and contain no `-`, as Spring Boot lowercases their keys and reads `_` as a separator:

- A variable for a group with `-`, such as `CARAVAN_EVENT_CONSUMING_SQS_GROUPS_READ_MODELS_CONCURRENCY` for `read-models`,
  is ignored without failing startup.
- A variable spelling such a group without `_`, such as `CARAVAN_EVENT_CONSUMING_SQS_GROUPS_READMODELS_CONCURRENCY`, or one
  for a mixed-case group, such as `myProjections`, overrides a group of the lowercased name (`readmodels`,
  `myprojections`), which has no handlers, and so fails startup.

Override such groups in a properties file or `SPRING_APPLICATION_JSON` instead.

### Startup validation

As every group a handler names is polled, a misspelled group name in `group()` starts a new group, which fails startup
only once its queues turn out not to exist. Startup also fails when:

- a group under `groups` has no handlers, catching misspelled keys;
- a group ends up with no subscribed entities, neither overridden nor `subscribed-entities`;
- a group's resulting polling properties are invalid;
- a subscribed entity is not registered;
- a group name contains other characters than letters, digits and `-`, or a queue name exceeds 80 characters;
- two groups derive the same queue name, e.g. the `default` group subscribed to an entity `projections_order` and the
  `projections` group to `order`.

See [AWS reference implementation](../aws-reference-implementation.md#configuration-properties) for all properties.

## Operating groups

### Add a group

Create the group's queues and subscribe them to the entities' topics before deploying the handlers naming the group.
Otherwise startup fails, as the queues do not exist. A new group receives events published from the moment its queues
are subscribed only: earlier events are not replayed into its queues.

### Move a handler to another group

Events already waiting in the old group's queues are consumed by the old group's remaining handlers only, and events
published before the new group's queues were subscribed never reach the new group. To move a handler without missing
events:

1. Create and subscribe the new group's queues, and let them accumulate events.
2. Deploy the handler with its new `group()`.

The handler then receives events published since step 1 that it had already handled in its old group once more,
which its idempotency must tolerate.

### Remove a group

A group whose last handler is gone, the `default` one included, is no longer polled, while its queues stay subscribed
to the topics. Their messages pile up, trip queue-age alarms, and are dropped once the queue's retention period ends.
Unsubscribe and delete the queues of a removed group, or keep a handler in it.

### Size the SQS client

All groups poll through the single `SqsClient` bean the application provides. Every polled queue holds one connection
per poller for up to `poll-wait-seconds` on each long poll, and deletion batches take further connections. With
several groups over many entities, this can exhaust the connection pool of the client's HTTP client, e.g. 50
connections by default with the Apache HTTP client of the AWS SDK, so that polls and deletions wait for connections or
time out acquiring one. Size the pool of the `SqsClient` above the sum, over all polled queues, of their pollers
(`concurrency` divided by `max-poll-size`, rounded up, at most `pollers-count-cap` if set) and their
`deletion.concurrency`, or lower these per group.

---
Previous: [Event handlers](04-event-handlers.md) · Next: [Entity-stream](06-entity-stream.md)
