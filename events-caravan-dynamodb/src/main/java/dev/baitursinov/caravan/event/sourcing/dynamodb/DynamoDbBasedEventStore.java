package dev.baitursinov.caravan.event.sourcing.dynamodb;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.EventType;
import dev.baitursinov.caravan.event.SequencedEventReference;
import dev.baitursinov.caravan.event.producer.DuplicateEventProductionException;
import dev.baitursinov.caravan.event.producer.EventProductionException;
import dev.baitursinov.caravan.event.producer.SequencedEventWriter;
import dev.baitursinov.caravan.event.producer.ValidatedEvents;
import dev.baitursinov.caravan.event.serialization.EventPayloadDeserializer;
import dev.baitursinov.caravan.event.serialization.EventPayloadSerializer;
import dev.baitursinov.caravan.event.sourcing.EventStore;
import dev.baitursinov.caravan.event.sourcing.EventStoreException;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import static dev.baitursinov.caravan.event.sourcing.dynamodb.DynamoDbUtils.requireTableIsActive;
import static dev.baitursinov.caravan.event.sourcing.dynamodb.PrimaryKeyUtils.toSlicedPartitionKeyValue;
import static dev.baitursinov.caravan.utils.TextUtils.hasText;
import static java.util.Objects.requireNonNull;

@Slf4j
public class DynamoDbBasedEventStore implements EventStore, SequencedEventWriter {

  private static final String PK = "entityReference";
  private static final String SK = "sequenceNumber";
  private static final String EVENT_NAME_KEY = "eventName";
  private static final String TIMESTAMP_KEY = "timestamp";
  private static final String PAYLOAD_KEY = "payload";

  private static final String NOT_YET_EXISTS_CONDITION_EXPRESSION =
      "attribute_not_exists(#pk) AND attribute_not_exists(#sk)";
  private static final Map<String, String> NOT_YET_EXISTS_EXPRESSION_ATTRIBUTE_NAMES =
      Map.of("#pk", PK, "#sk", SK);
  private static final String SORT_KEY_ONLY_PROJECTION_EXPRESSION = "#sk";
  private static final Map<String, String> SORT_KEY_ONLY_EXPRESSION_ATTRIBUTE_NAMES =
      Map.of("#sk", SK);
  private static final String CONDITIONAL_CHECK_FAILED_CODE = "ConditionalCheckFailed";

  private static final int MAX_TRANSACTION_WRITE_ITEMS = 100;

  private static final DateTimeFormatter TIMESTAMP_FORMATTER =
      new DateTimeFormatterBuilder().appendInstant(3).toFormatter();

  private final DynamoDbClient dynamoDbClient;
  private final String eventsTableName;
  private final int maxPageSize;
  private final long partitionSliceSize;
  private final boolean consistentRead;
  private final EventPayloadSerializer eventPayloadSerializer;
  private final EventPayloadDeserializer eventPayloadDeserializer;

  public DynamoDbBasedEventStore(DynamoDbClient dynamoDbClient,
                                 String eventsTableName,
                                 int maxPageSize,
                                 long partitionSliceSize,
                                 boolean consistentRead,
                                 EventPayloadSerializer eventPayloadSerializer,
                                 EventPayloadDeserializer eventPayloadDeserializer) {
    requireNonNull(dynamoDbClient);
    requireNonNull(eventPayloadSerializer);
    requireNonNull(eventPayloadDeserializer);

    if (!hasText(eventsTableName)) {
      throw new DynamoDbSetupException("eventsTableName must be set");
    }
    requireTableIsActive(dynamoDbClient, eventsTableName);

    if (partitionSliceSize <= 0) {
      throw new DynamoDbSetupException(
          "partitionSliceSize must be positive, got %d".formatted(partitionSliceSize));
    }

    if (maxPageSize <= 0) {
      throw new DynamoDbSetupException(
          "maxPageSize must be positive, got %d".formatted(maxPageSize));
    }

    this.dynamoDbClient = dynamoDbClient;
    this.eventsTableName = eventsTableName;
    this.maxPageSize = maxPageSize;
    this.partitionSliceSize = partitionSliceSize;
    this.consistentRead = consistentRead;
    this.eventPayloadSerializer = eventPayloadSerializer;
    this.eventPayloadDeserializer = eventPayloadDeserializer;
  }

  private void writeSingle(Event<?> event) {
    log.debug("Producing {}", event.eventReference());
    try {
      dynamoDbClient.putItem(
          PutItemRequest.builder()
              .tableName(eventsTableName)
              .item(mapEventToAttributes(event))
              .conditionExpression(NOT_YET_EXISTS_CONDITION_EXPRESSION)
              .expressionAttributeNames(NOT_YET_EXISTS_EXPRESSION_ATTRIBUTE_NAMES)
              .build());
    } catch (ConditionalCheckFailedException exception) {
      log.debug("Duplicate event production attempted for {}", event.eventReference());
      throw duplicateEventProductionException(event);
    } catch (Exception exception) {
      throw new EventProductionException(exception);
    }
    log.debug("Produced {}", event.eventReference());
  }

  @Override
  public void write(ValidatedEvents validatedEvents) {
    var events = validatedEvents.events();
    if (events.isEmpty()) {
      log.debug("Received empty list of events for producing");
      return;
    }

    events.forEach(DynamoDbBasedEventStore::sequenceNumberOf);

    if (events.size() == 1) {
      writeSingle(events.getFirst());
      return;
    }

    if (events.size() > MAX_TRANSACTION_WRITE_ITEMS) {
      throw new EventProductionException(
          "Cannot produce %d events at once: DynamoDB transactions allow at most %d items"
              .formatted(events.size(), MAX_TRANSACTION_WRITE_ITEMS));
    }

    log.debug("Producing {} events for {} in a transaction",
        events.size(), events.getFirst().entityReference());
    try {
      dynamoDbClient.transactWriteItems(
          TransactWriteItemsRequest.builder()
              .transactItems(
                  events.stream()
                      .map(this::toTransactWriteItem)
                      .toList())
              .build());
    } catch (TransactionCanceledException exception) {
      throw eventProductionException(events, exception);
    } catch (Exception exception) {
      throw new EventProductionException(
          "Failed to produce %d events in a transaction: %s"
              .formatted(events.size(), exception.getMessage()));
    }
    log.debug("Produced {} events for {} in a transaction",
        events.size(), events.getFirst().entityReference());
  }

  private TransactWriteItem toTransactWriteItem(Event<?> event) {
    return TransactWriteItem.builder()
        .put(
            Put.builder()
                .tableName(eventsTableName)
                .item(mapEventToAttributes(event))
                .conditionExpression(NOT_YET_EXISTS_CONDITION_EXPRESSION)
                .expressionAttributeNames(NOT_YET_EXISTS_EXPRESSION_ATTRIBUTE_NAMES)
                .build())
        .build();
  }

  private EventProductionException eventProductionException(List<Event<?>> events,
                                                            TransactionCanceledException exception) {
    var duplicateEvents = duplicateEvents(events, exception.cancellationReasons());
    if (duplicateEvents.size() == 1) {
      return duplicateEventProductionException(duplicateEvents.getFirst());
    }
    if (!duplicateEvents.isEmpty()) {
      return new DuplicateEventProductionException(
          "Events already exist: %s".formatted(
              duplicateEvents.stream()
                  .map(this::eventReferenceDescription)
                  .collect(Collectors.joining(", "))));
    }
    return new EventProductionException(
        "Failed to produce %d events in a transaction: %s"
            .formatted(events.size(), exception.getMessage()));
  }

  private List<Event<?>> duplicateEvents(List<Event<?>> events,
                                         List<CancellationReason> cancellationReasons) {
    var duplicateEvents = new ArrayList<Event<?>>();
    for (int i = 0; i < cancellationReasons.size(); i++) {
      if (CONDITIONAL_CHECK_FAILED_CODE.equals(cancellationReasons.get(i).code())) {
        duplicateEvents.add(events.get(i));
      }
    }
    return duplicateEvents;
  }

  private DuplicateEventProductionException duplicateEventProductionException(Event<?> event) {
    return new DuplicateEventProductionException(
        "Event on %s already exists"
            .formatted(eventReferenceDescription(event)));
  }

  private String eventReferenceDescription(Event<?> event) {
    return "%s with sequenceNumber=%s".formatted(event.entityReference(), sequenceNumberOf(event));
  }

  private Map<String, AttributeValue> mapEventToAttributes(Event<?> event) {
    var attributes = new HashMap<String, AttributeValue>();
    attributes.put(
        PK,
        AttributeValue.fromS(
            toSlicedPartitionKeyValue(
                event.entityReference(),
                sliceIndexForSequenceNumber(sequenceNumberOf(event)))));
    attributes.put(
        SK,
        AttributeValue.fromN(
            String.valueOf(sequenceNumberOf(event))));
    attributes.put(
        EVENT_NAME_KEY,
        AttributeValue.fromS(
            event.eventName()));
    attributes.put(
        TIMESTAMP_KEY,
        AttributeValue.fromS(
            TIMESTAMP_FORMATTER.format(event.timestamp())));
    var serializedPayload = eventPayloadSerializer.serializePayload(event);
    if (serializedPayload != null) {
      attributes.put(
          PAYLOAD_KEY,
          AttributeValue.fromS(serializedPayload));
    }
    return attributes;
  }

  /**
   * @throws EventProductionException if the event is not sequenced, as only sequenced events
   *                                  belong into the event store
   */
  private static long sequenceNumberOf(Event<?> event) {
    if (!(event.eventReference() instanceof SequencedEventReference sequenced)) {
      throw new EventProductionException(
          "Cannot write %s, because it is not sequenced".formatted(event.eventReference()));
    }
    return sequenced.sequenceNumber();
  }

  private long sliceIndexForSequenceNumber(long sequenceNumber) {
    return (sequenceNumber - 1) / partitionSliceSize;
  }

  @Override
  public Stream<Event<?>> getEventsOfEntity(EntityReference entityReference,
                                            long fromSequenceNumberExclusive) {
    if (fromSequenceNumberExclusive < 0) {
      throw new EventStoreException(
          "fromSequenceNumberExclusive must not be negative (sequence numbers start at 1; "
              + "0 means from the beginning), got %d".formatted(fromSequenceNumberExclusive));
    }

    log.debug("Initializing stream of events of {} from sequenceNumber={} exclusive",
        entityReference, fromSequenceNumberExclusive);
    return StreamSupport.stream(
        createSpliterator(entityReference, fromSequenceNumberExclusive), false);
  }

  /**
   * Always uses a strongly consistent read, regardless of the {@code consistentRead} setting,
   * which applies only to {@link #getEventsOfEntity}.
   */
  @Override
  public Optional<Event<?>> findSequencedEvent(EntityReference entityReference,
                                               long sequenceNumber) {
    log.debug("Finding event of {} with sequenceNumber={}", entityReference, sequenceNumber);
    var item = getItem(
        sequencedEventKeyRequest(entityReference, sequenceNumber)
            .build());

    if (item.isEmpty()) {
      log.debug("No event of {} with sequenceNumber={} found", entityReference, sequenceNumber);
      return Optional.empty();
    }
    return Optional.of(mapAttributesToEvent(entityReference, item));
  }

  /**
   * Always uses a strongly consistent read, regardless of the {@code consistentRead} setting,
   * which applies only to {@link #getEventsOfEntity}.
   * Projects only the sort key, so the payload is neither transferred nor deserialized.
   */
  @Override
  public boolean sequencedEventExists(EntityReference entityReference,
                                      long sequenceNumber) {
    log.debug("Checking existence of event of {} with sequenceNumber={}",
        entityReference, sequenceNumber);
    return !getItem(
        sequencedEventKeyRequest(entityReference, sequenceNumber)
            .projectionExpression(SORT_KEY_ONLY_PROJECTION_EXPRESSION)
            .expressionAttributeNames(SORT_KEY_ONLY_EXPRESSION_ATTRIBUTE_NAMES)
            .build())
        .isEmpty();
  }

  private GetItemRequest.Builder sequencedEventKeyRequest(EntityReference entityReference,
                                                          long sequenceNumber) {
    if (sequenceNumber <= 0) {
      throw new EventStoreException(
          "sequenceNumber must be positive (sequence numbers start at 1), got %d"
              .formatted(sequenceNumber));
    }

    return GetItemRequest.builder()
        .tableName(eventsTableName)
        .consistentRead(true)
        .key(Map.of(
            PK, AttributeValue.fromS(
                toSlicedPartitionKeyValue(
                    entityReference,
                    sliceIndexForSequenceNumber(sequenceNumber))),
            SK, AttributeValue.fromN(String.valueOf(sequenceNumber))));
  }

  private Map<String, AttributeValue> getItem(GetItemRequest request) {
    try {
      var response = dynamoDbClient.getItem(request);
      return response.hasItem() ? response.item() : Map.of();
    } catch (Exception exception) {
      throw new EventStoreException(exception);
    }
  }

  private DynamoDbEventsSpliterator createSpliterator(EntityReference entityReference,
                                                      long fromSequenceNumberExclusive) {
    long firstSliceIndex = sliceIndexForSequenceNumber(fromSequenceNumberExclusive + 1);

    Map<String, AttributeValue> firstSliceExclusiveStartKey
        = getFirstSliceExclusiveStartKey(entityReference, fromSequenceNumberExclusive, firstSliceIndex);

    return new DynamoDbEventsSpliterator(
        dynamoDbClient,
        partitionSliceSize,
        SK,
        firstSliceIndex,
        firstSliceExclusiveStartKey,
        sliceIndex -> sliceQueryBuilder(entityReference, sliceIndex),
        attributes ->
            this.mapAttributesToEvent(entityReference, attributes));
  }

  private @Nullable Map<String, AttributeValue> getFirstSliceExclusiveStartKey(EntityReference entityReference, long fromSequenceNumberExclusive, long firstSliceIndex) {
    boolean resumesExactlyAtSliceBoundary = fromSequenceNumberExclusive % partitionSliceSize == 0;
    if (resumesExactlyAtSliceBoundary) {
      return null;
    } else {
      return Map.of(PK, AttributeValue.fromS(toSlicedPartitionKeyValue(entityReference, firstSliceIndex)),
          SK, AttributeValue.fromN(String.valueOf(fromSequenceNumberExclusive)));
    }
  }

  private QueryRequest.Builder sliceQueryBuilder(EntityReference entityReference,
                                                 long sliceIndex) {
    return QueryRequest.builder()
        .tableName(eventsTableName)
        .scanIndexForward(true)
        .consistentRead(consistentRead)
        .keyConditionExpression("#pk = :pkVal")
        .expressionAttributeNames(
            Map.of("#pk", PK))
        .expressionAttributeValues(
            Map.of(
                ":pkVal",
                AttributeValue.fromS(
                    toSlicedPartitionKeyValue(entityReference, sliceIndex))))
        .limit(maxPageSize);
  }

  private Event<?> mapAttributesToEvent(EntityReference entityReference,
                                        Map<String, AttributeValue> attributeValues) {
    long sequenceNumber = Long.parseLong(attributeValues.get(SK).n());
    String eventName = attributeValues.get(EVENT_NAME_KEY).s();
    return Event.sequenced()
        .entityReference(entityReference)
        .eventName(eventName)
        .sequenceNumber(sequenceNumber)
        .timestamp(deserializeTimestamp(attributeValues))
        .payload(
            deserializePayload(
                attributeValues,
                entityReference,
                eventName,
                sequenceNumber))
        .build();
  }

  private ZonedDateTime deserializeTimestamp(Map<String, AttributeValue> attributeValues) {
    return ZonedDateTime.parse(attributeValues.get(TIMESTAMP_KEY).s());
  }

  private Object deserializePayload(Map<String, AttributeValue> attributeValues,
                                    EntityReference entityReference,
                                    String eventName,
                                    long sequenceNumber) {
    try {
      var payloadAttribute = attributeValues.get(PAYLOAD_KEY);
      return eventPayloadDeserializer.deserializePayload(
          payloadAttribute == null ? null : payloadAttribute.s(),
          new EventType(entityReference.entityName(), eventName));
    } catch (Exception exception) {
      throw new EventStoreException(
          "Could not deserialize payload for %s".formatted(
              new SequencedEventReference(entityReference, sequenceNumber, eventName)),
          exception);
    }
  }
}
