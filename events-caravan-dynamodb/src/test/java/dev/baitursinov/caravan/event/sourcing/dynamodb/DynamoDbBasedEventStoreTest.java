package dev.baitursinov.caravan.event.sourcing.dynamodb;

import dev.baitursinov.caravan.entity.EntityReference;
import dev.baitursinov.caravan.event.EntityEventsRegistration;
import dev.baitursinov.caravan.event.EntityEventsRegistry;
import dev.baitursinov.caravan.event.Event;
import dev.baitursinov.caravan.event.EventType;
import dev.baitursinov.caravan.event.NoPayload;
import dev.baitursinov.caravan.event.SequencedEventReference;
import dev.baitursinov.caravan.event.producer.DuplicateEventProductionException;
import dev.baitursinov.caravan.event.producer.EventProductionException;
import dev.baitursinov.caravan.event.producer.SequencedEventProducer;
import dev.baitursinov.caravan.event.serialization.EventPayloadDeserializer;
import dev.baitursinov.caravan.event.serialization.EventPayloadSerializer;
import dev.baitursinov.caravan.event.sourcing.EventStoreException;
import lombok.SneakyThrows;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableRequest;
import software.amazon.awssdk.services.dynamodb.model.DescribeTableResponse;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryRequest;
import software.amazon.awssdk.services.dynamodb.model.QueryResponse;
import software.amazon.awssdk.services.dynamodb.model.TableDescription;
import software.amazon.awssdk.services.dynamodb.model.TableStatus;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DynamoDbBasedEventStoreTest {

  private static final EntityReference ENTITY_REFERENCE = new EntityReference("entity", "reference-1");
  private static final long PARTITION_SLICE_SIZE = 100;

  DynamoDbClient dynamoDbClient = mock(DynamoDbClient.class);
  EventPayloadDeserializer eventPayloadDeserializer = mock(EventPayloadDeserializer.class);
  EventPayloadSerializer eventPayloadSerializer = mock(EventPayloadSerializer.class);

  record Incremented() {
  }

  DynamoDbBasedEventStore eventStore;
  SequencedEventProducer producer;

  @BeforeEach
  void clearMockInvocations() {
    when(dynamoDbClient.describeTable(any(DescribeTableRequest.class)))
        .thenReturn(
            DescribeTableResponse.builder()
                .table(TableDescription.builder().tableStatus(TableStatus.ACTIVE).build())
                .build());

    eventStore = new DynamoDbBasedEventStore(
        dynamoDbClient,
        "events-table", 100, PARTITION_SLICE_SIZE, false, eventPayloadSerializer,
        eventPayloadDeserializer);
    producer = new SequencedEventProducer(
        eventStore,
        EntityEventsRegistry.createFor(List.of(
            new EntityEventsRegistration("entity", Map.of(
                "Incremented", Incremented.class,
                "Reset", NoPayload.class)))));

    clearInvocations(dynamoDbClient);
  }

  @Test
  @SneakyThrows
  void resumingExactlyAtSliceBoundaryQueriesOnlyTheNextSliceWithNoExclusiveStartKey() {
    when(eventPayloadDeserializer.deserializePayload(any(), any(EventType.class))).thenReturn(new Object());
    when(dynamoDbClient.query(any(QueryRequest.class)))
        .thenReturn(
            QueryResponse.builder()
                .items(
                    List.of(item(101), item(102)))
                .build());

    List<Long> sequenceNumbers = eventStore.getEventsOfEntity(ENTITY_REFERENCE, 100)
        .map(event -> ((SequencedEventReference) event.eventReference()).sequenceNumber())
        .toList();

    assertThat(sequenceNumbers).containsExactly(101L, 102L);

    ArgumentCaptor<QueryRequest> captor = ArgumentCaptor.forClass(QueryRequest.class);
    verify(dynamoDbClient).query(captor.capture());

    QueryRequest issuedQuery = captor.getValue();
    assertThat(issuedQuery.expressionAttributeValues().get(":pkVal").s())
        .isEqualTo("entity#reference-1#1");
    assertThat(issuedQuery.hasExclusiveStartKey()).isFalse();
  }

  @Test
  void startingFromZero() {
    when(dynamoDbClient.query(any(QueryRequest.class)))
        .thenReturn(QueryResponse.builder().items(List.of()).build());

    var list = eventStore.getEventsOfEntity(ENTITY_REFERENCE, 0).toList();
    assertThat(list).isEmpty();

    ArgumentCaptor<QueryRequest> captor = ArgumentCaptor.forClass(QueryRequest.class);
    verify(dynamoDbClient).query(captor.capture());

    QueryRequest issuedQuery = captor.getValue();
    assertThat(issuedQuery.expressionAttributeValues().get(":pkVal").s())
        .isEqualTo("entity#reference-1#0");
    assertThat(issuedQuery.hasExclusiveStartKey()).isFalse();
  }

  @Test
  void resumingMidSliceQueriesTheContainingSliceWithExclusiveStartKey() {
    when(dynamoDbClient.query(any(QueryRequest.class)))
        .thenReturn(QueryResponse.builder().items(List.of()).build());

    var list = eventStore.getEventsOfEntity(ENTITY_REFERENCE, 50).toList();
    assertThat(list).isEmpty();

    ArgumentCaptor<QueryRequest> captor = ArgumentCaptor.forClass(QueryRequest.class);
    verify(dynamoDbClient).query(captor.capture());

    QueryRequest issuedQuery = captor.getValue();
    assertThat(issuedQuery.expressionAttributeValues().get(":pkVal").s())
        .isEqualTo("entity#reference-1#0");
    assertThat(issuedQuery.exclusiveStartKey().get("sequenceNumber").n()).isEqualTo("50");
  }

  @Test
  void resumingMidSliceQueriesTheContainingSliceWithExclusiveStartKeyOnSliceIndexOne() {
    when(dynamoDbClient.query(any(QueryRequest.class)))
        .thenReturn(QueryResponse.builder().items(List.of()).build());

    var list = eventStore.getEventsOfEntity(ENTITY_REFERENCE, 150).toList();
    assertThat(list).isEmpty();

    ArgumentCaptor<QueryRequest> captor = ArgumentCaptor.forClass(QueryRequest.class);
    verify(dynamoDbClient).query(captor.capture());

    QueryRequest issuedQuery = captor.getValue();
    assertThat(issuedQuery.expressionAttributeValues().get(":pkVal").s())
        .isEqualTo("entity#reference-1#1");
    assertThat(issuedQuery.exclusiveStartKey().get("sequenceNumber").n()).isEqualTo("150");
  }

  @Test
  void cannotEnterNegativeAsSequenceNumber() {
    assertThatThrownBy(() -> eventStore.getEventsOfEntity(ENTITY_REFERENCE, -1))
        .isExactlyInstanceOf(EventStoreException.class);
  }

  @Test
  @SneakyThrows
  void findingSequencedEventGetsItemByItsSliceKeyWithConsistentRead() {
    var payload = new Incremented();
    when(eventPayloadDeserializer.deserializePayload("{}", new EventType("entity", "Incremented")))
        .thenReturn(payload);
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenReturn(GetItemResponse.builder().item(item(PARTITION_SLICE_SIZE + 1)).build());

    var event = eventStore.findSequencedEvent(ENTITY_REFERENCE, PARTITION_SLICE_SIZE + 1);

    assertThat(event).hasValueSatisfying(found -> {
      assertThat(found.eventReference()).isEqualTo(
          new SequencedEventReference(ENTITY_REFERENCE, PARTITION_SLICE_SIZE + 1, "Incremented"));
      assertThat(found.payload()).isSameAs(payload);
    });

    ArgumentCaptor<GetItemRequest> captor = ArgumentCaptor.forClass(GetItemRequest.class);
    verify(dynamoDbClient).getItem(captor.capture());

    GetItemRequest issuedGet = captor.getValue();
    assertThat(issuedGet.tableName()).isEqualTo("events-table");
    assertThat(issuedGet.consistentRead()).isTrue();
    assertThat(issuedGet.key().get("entityReference").s()).isEqualTo("entity#reference-1#1");
    assertThat(issuedGet.key().get("sequenceNumber").n())
        .isEqualTo(String.valueOf(PARTITION_SLICE_SIZE + 1));
    assertThat(issuedGet.projectionExpression()).isNull();
  }

  @Test
  void findingMissingSequencedEventReturnsEmpty() {
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenReturn(GetItemResponse.builder().build());

    assertThat(eventStore.findSequencedEvent(ENTITY_REFERENCE, 1)).isEmpty();
    verifyNoInteractions(eventPayloadDeserializer);
  }

  @Test
  @SneakyThrows
  void findingSequencedEventWithUndeserializablePayloadThrowsEventStoreException() {
    when(eventPayloadDeserializer.deserializePayload(any(), any(EventType.class)))
        .thenThrow(new RuntimeException("broken payload"));
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenReturn(GetItemResponse.builder().item(item(1)).build());

    assertThatThrownBy(() -> eventStore.findSequencedEvent(ENTITY_REFERENCE, 1))
        .isExactlyInstanceOf(EventStoreException.class)
        .hasMessageContaining("Could not deserialize payload");
  }

  @Test
  void sequencedEventExistsProjectsOnlySortKeyWithConsistentRead() {
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenReturn(GetItemResponse.builder()
            .item(Map.of("sequenceNumber", AttributeValue.fromN("1")))
            .build());

    assertThat(eventStore.sequencedEventExists(ENTITY_REFERENCE, 1)).isTrue();

    ArgumentCaptor<GetItemRequest> captor = ArgumentCaptor.forClass(GetItemRequest.class);
    verify(dynamoDbClient).getItem(captor.capture());

    GetItemRequest issuedGet = captor.getValue();
    assertThat(issuedGet.consistentRead()).isTrue();
    assertThat(issuedGet.key().get("entityReference").s()).isEqualTo("entity#reference-1#0");
    assertThat(issuedGet.key().get("sequenceNumber").n()).isEqualTo("1");
    assertThat(issuedGet.projectionExpression()).isEqualTo("#sk");
    assertThat(issuedGet.expressionAttributeNames()).containsExactly(Map.entry("#sk", "sequenceNumber"));
    verifyNoInteractions(eventPayloadDeserializer);
  }

  @Test
  void sequencedEventExistsReturnsFalseWhenItemIsMissing() {
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenReturn(GetItemResponse.builder().build());

    assertThat(eventStore.sequencedEventExists(ENTITY_REFERENCE, 1)).isFalse();
  }

  @Test
  void pointLookupsRejectNonPositiveSequenceNumbersWithoutCallingDynamoDb() {
    assertThatThrownBy(() -> eventStore.findSequencedEvent(ENTITY_REFERENCE, 0))
        .isExactlyInstanceOf(EventStoreException.class);
    assertThatThrownBy(() -> eventStore.sequencedEventExists(ENTITY_REFERENCE, -1))
        .isExactlyInstanceOf(EventStoreException.class);

    verifyNoInteractions(dynamoDbClient);
  }

  @Test
  void dynamoDbFailureDuringPointLookupIsWrappedAsEventStoreException() {
    when(dynamoDbClient.getItem(any(GetItemRequest.class)))
        .thenThrow(DynamoDbException.builder().message("service unavailable").build());

    assertThatThrownBy(() -> eventStore.findSequencedEvent(ENTITY_REFERENCE, 1))
        .isExactlyInstanceOf(EventStoreException.class);
    assertThatThrownBy(() -> eventStore.sequencedEventExists(ENTITY_REFERENCE, 1))
        .isExactlyInstanceOf(EventStoreException.class);
  }

  @Test
  void producingSingleEventPutsItemKeyedByItsSlice() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{\"n\":1}");

    producer.produce(List.of(event(1)));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient).putItem(captor.capture());

    PutItemRequest issuedPut = captor.getValue();
    assertThat(issuedPut.tableName()).isEqualTo("events-table");
    assertThat(issuedPut.item().get("entityReference").s()).isEqualTo("entity#reference-1#0");
    assertThat(issuedPut.item().get("sequenceNumber").n()).isEqualTo("1");
    assertThat(issuedPut.item().get("eventName").s()).isEqualTo("Incremented");
    assertThat(issuedPut.item().get("payload").s()).isEqualTo("{\"n\":1}");
    assertThat(issuedPut.conditionExpression())
        .isEqualTo("attribute_not_exists(#pk) AND attribute_not_exists(#sk)");
    assertThat(issuedPut.expressionAttributeNames()).containsEntry("#pk", "entityReference").containsEntry("#sk", "sequenceNumber");
  }

  @Test
  void producingEventWithNoPayloadPutsItemWithoutPayloadAttribute() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn(null);

    producer.produce(List.of(Event.sequenced()
        .entityReference(ENTITY_REFERENCE)
        .eventName("Reset")
        .sequenceNumber(1)
        .timestamp(ZonedDateTime.now())
        .payload(NoPayload.INSTANCE)
        .build()));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient).putItem(captor.capture());

    assertThat(captor.getValue().item())
        .containsKey("eventName")
        .doesNotContainKey("payload");
  }

  @Test
  @SneakyThrows
  void readingItemWithoutPayloadAttributePassesNullPayloadToDeserializer() {
    when(eventPayloadDeserializer.deserializePayload(any(), any(EventType.class))).thenReturn(NoPayload.INSTANCE);
    var itemWithoutPayload = item(1);
    itemWithoutPayload.remove("payload");
    when(dynamoDbClient.query(any(QueryRequest.class)))
        .thenReturn(QueryResponse.builder().items(List.of(itemWithoutPayload)).build());

    var events = eventStore.getEventsOfEntity(ENTITY_REFERENCE, 0).toList();

    assertThat(events).singleElement().satisfies(event -> assertThat(event.payload()).isSameAs(NoPayload.INSTANCE));
    verify(eventPayloadDeserializer).deserializePayload(null, new EventType("entity", "Incremented"));
  }

  @Test
  void producingEventPastTheSliceBoundaryUsesTheNextSlicesPartitionKey() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(PARTITION_SLICE_SIZE + 1)));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient).putItem(captor.capture());

    assertThat(captor.getValue().item().get("entityReference").s()).isEqualTo("entity#reference-1#1");
    assertThat(captor.getValue().item().get("sequenceNumber").n()).isEqualTo(String.valueOf(PARTITION_SLICE_SIZE + 1));
  }

  @Test
  void producingEventOnAWholeSecondStillWritesThreeFractionalDigits() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(1, ZonedDateTime.parse("2026-01-01T00:00:00Z"))));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient).putItem(captor.capture());

    assertThat(captor.getValue().item().get("timestamp").s()).isEqualTo("2026-01-01T00:00:00.000Z");
  }

  @Test
  void producingEventOutsideUtcWritesTheSameInstantAsUtc() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(1, ZonedDateTime.parse("2026-01-01T03:00:00.5+03:00"))));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient).putItem(captor.capture());

    assertThat(captor.getValue().item().get("timestamp").s()).isEqualTo("2026-01-01T00:00:00.500Z");
  }

  @Test
  void storedTimestampsOfTheSameSecondCompareLexicographicallyInInstantOrder() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(1, ZonedDateTime.parse("2026-01-01T00:00:00Z"))));
    producer.produce(List.of(event(2, ZonedDateTime.parse("2026-01-01T00:00:00.123Z"))));

    ArgumentCaptor<PutItemRequest> captor = ArgumentCaptor.forClass(PutItemRequest.class);
    verify(dynamoDbClient, times(2)).putItem(captor.capture());

    List<String> storedTimestamps = captor.getAllValues().stream()
        .map(put -> put.item().get("timestamp").s())
        .toList();

    assertThat(storedTimestamps).isSorted();
  }

  @Test
  void producingDuplicateSingleEventThrowsDuplicateEventProductionException() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");
    when(dynamoDbClient.putItem(any(PutItemRequest.class)))
        .thenThrow(ConditionalCheckFailedException.builder().message("exists").build());

    assertThatThrownBy(() -> producer.produce(List.of(event(1))))
        .isExactlyInstanceOf(DuplicateEventProductionException.class)
        .hasMessageContaining("entity")
        .hasMessageContaining("sequenceNumber=1");
  }

  @Test
  void producingEmptyListOfEventsDoesNothing() {
    producer.produce(List.of());

    verifyNoInteractions(dynamoDbClient);
  }

  @Test
  void producingSingleElementListDelegatesToSinglePutItem() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(1)));

    verify(dynamoDbClient).putItem(any(PutItemRequest.class));
    verify(dynamoDbClient, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
  }

  @Test
  void producingSeveralEventsUsesTransactionWithOnePutPerEventKeyedByItsOwnSlice() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");

    producer.produce(List.of(event(PARTITION_SLICE_SIZE), event(PARTITION_SLICE_SIZE + 1)));

    ArgumentCaptor<TransactWriteItemsRequest> captor =
        ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
    verify(dynamoDbClient).transactWriteItems(captor.capture());
    verify(dynamoDbClient, never()).putItem(any(PutItemRequest.class));

    List<Map<String, AttributeValue>> items = captor.getValue().transactItems().stream()
        .map(transactWriteItem -> transactWriteItem.put().item())
        .toList();

    assertThat(items).hasSize(2);
    assertThat(items.get(0).get("entityReference").s()).isEqualTo("entity#reference-1#0");
    assertThat(items.get(0).get("sequenceNumber").n()).isEqualTo(String.valueOf(PARTITION_SLICE_SIZE));
    assertThat(items.get(1).get("entityReference").s()).isEqualTo("entity#reference-1#1");
    assertThat(items.get(1).get("sequenceNumber").n()).isEqualTo(String.valueOf(PARTITION_SLICE_SIZE + 1));
  }

  @SuppressWarnings("unchecked")
  @Test
  void producingMoreThanMaxTransactionItemsFailsWithoutCallingDynamoDb() {
    List<? extends Event<?>> events = LongStream.rangeClosed(1, 101)
        .mapToObj(DynamoDbBasedEventStoreTest::event)
        .toList();

    assertThatThrownBy(() -> producer.produce((List<Event<?>>) events))
        .isExactlyInstanceOf(EventProductionException.class);

    verifyNoInteractions(dynamoDbClient);
  }

  @Test
  void singleDuplicateInTransactionThrowsDuplicateEventProductionException() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");
    when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
        .thenThrow(TransactionCanceledException.builder()
            .message("cancelled")
            .cancellationReasons(
                CancellationReason.builder().code("None").build(),
                CancellationReason.builder().code("ConditionalCheckFailed").build())
            .build());

    assertThatThrownBy(() -> producer.produce(List.of(event(1), event(2))))
        .isExactlyInstanceOf(DuplicateEventProductionException.class)
        .hasMessageContaining("sequenceNumber=2");
  }

  @Test
  void multipleDuplicatesInTransactionAreAllReportedInTheFailureMessage() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");
    when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
        .thenThrow(TransactionCanceledException.builder()
            .message("cancelled")
            .cancellationReasons(
                CancellationReason.builder().code("ConditionalCheckFailed").build(),
                CancellationReason.builder().code("ConditionalCheckFailed").build())
            .build());

    assertThatThrownBy(() -> producer.produce(List.of(event(1), event(2))))
        .isExactlyInstanceOf(DuplicateEventProductionException.class)
        .hasMessageContaining("sequenceNumber=1")
        .hasMessageContaining("sequenceNumber=2");
  }

  @Test
  void transactionCancellationWithNoDuplicatesThrowsPlainEventProductionException() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");
    when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
        .thenThrow(TransactionCanceledException.builder()
            .message("cancelled due to throttling")
            .cancellationReasons(
                CancellationReason.builder().code("ThrottlingError").build(),
                CancellationReason.builder().code("None").build())
            .build());

    assertThatThrownBy(() -> producer.produce(List.of(event(1), event(2))))
        .isExactlyInstanceOf(EventProductionException.class)
        .isNotInstanceOf(DuplicateEventProductionException.class);
  }

  @Test
  void genericDynamoDbFailureDuringTransactionIsWrappedAsEventProductionException() {
    when(eventPayloadSerializer.serializePayload(any())).thenReturn("{}");
    when(dynamoDbClient.transactWriteItems(any(TransactWriteItemsRequest.class)))
        .thenThrow(DynamoDbException.builder().message("service unavailable").build());

    assertThatThrownBy(() -> producer.produce(List.of(event(1), event(2))))
        .isExactlyInstanceOf(EventProductionException.class)
        .isNotInstanceOf(DuplicateEventProductionException.class)
        .hasMessageContaining("service unavailable");
  }

  private static Event<?> event(long sequenceNumber) {
    return event(sequenceNumber, ZonedDateTime.now());
  }

  private static Event<?> event(long sequenceNumber, ZonedDateTime timestamp) {
    return Event.sequenced()
        .entityReference(ENTITY_REFERENCE)
        .eventName("Incremented")
        .sequenceNumber(sequenceNumber)
        .timestamp(timestamp)
        .payload(new Incremented())
        .build();
  }

  private static Map<String, AttributeValue> item(long sequenceNumber) {
    var attributes = new LinkedHashMap<String, AttributeValue>();
    attributes.put("sequenceNumber", AttributeValue.fromN(String.valueOf(sequenceNumber)));
    attributes.put("eventName", AttributeValue.fromS("Incremented"));
    attributes.put("timestamp", AttributeValue.fromS("2026-01-01T00:00:00Z"));
    attributes.put("payload", AttributeValue.fromS("{}"));
    return attributes;
  }
}
