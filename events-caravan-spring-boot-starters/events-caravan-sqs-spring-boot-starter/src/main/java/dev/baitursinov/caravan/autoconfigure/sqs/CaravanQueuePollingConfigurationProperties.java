package dev.baitursinov.caravan.autoconfigure.sqs;

import dev.baitursinov.caravan.queue.polling.MessageBatchDeletionProperties;
import dev.baitursinov.caravan.queue.polling.QueuePollingProperties;
import dev.baitursinov.caravan.queue.polling.QueuePollingSetupException;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.Map;
import java.util.Set;

import static java.util.Objects.requireNonNullElse;

/**
 * Configures the SQS-backed queue polling autoconfigured under the {@value #PREFIX} prefix: one
 * queue per subscribed entity of each handler group, each polled continuously.
 * <p>
 * {@code subscribedEntities} and the polling properties are the defaults of every handler group.
 * An entry of {@code groups}, keyed by the group name, overrides any of them for one group;
 * whatever it leaves out keeps the default. {@code queueNamePrefix} and
 * {@code gracefulShutdownSeconds} are the same for every group.
 *
 * @param queueNamePrefix         prefix prepended to each queue name; lowercase letters, digits
 *                                and '-' only
 * @param gracefulShutdownSeconds how long to wait for in-flight polling and processing of all
 *                                groups to finish when the application shuts down
 * @param subscribedEntities      the entity names every group polls a queue for, unless
 *                                overridden for the group
 * @param concurrency             the maximum number of messages processed concurrently per queue;
 *                                pollers make next poll once throughput of minPollSize gets free
 * @param maxPollSize             the maximum number of messages requested in a single poll
 * @param minPollSize             the minimum number of messages worth requesting in a single poll
 * @param pollersCountCap         the maximum number of concurrent poller threads per queue; 0
 *                                for no cap beyond what {@code concurrency}/{@code maxPollSize}
 *                                implies
 * @param pollWaitSeconds         how long a single poll request waits for messages to become
 *                                available
 * @param deletion                how consumed messages are batched for deletion
 * @param groups                  overrides of the above per handler group, keyed by group name
 */
@ConfigurationProperties(CaravanQueuePollingConfigurationProperties.PREFIX)
public record CaravanQueuePollingConfigurationProperties(@Nullable String queueNamePrefix,
                                                         @DefaultValue("10") int gracefulShutdownSeconds,
                                                         @Nullable Set<String> subscribedEntities,
                                                         @DefaultValue("10") int concurrency,
                                                         @DefaultValue("10") int maxPollSize,
                                                         @DefaultValue("3") int minPollSize,
                                                         @DefaultValue("0") int pollersCountCap,
                                                         @DefaultValue("10") int pollWaitSeconds,
                                                         @DefaultValue DeletionConfigurationProperties deletion,
                                                         @Nullable Map<String, HandlerGroupConfigurationProperties> groups) {

  public static final String PREFIX = "caravan.event.consuming.sqs";

  /**
   * Configures how successfully consumed messages are batched before being deleted from their queue.
   *
   * @param maxBatchSize  the maximum number of messages deleted in a single batch
   * @param periodSeconds how long to wait for a batch to fill up to {@code maxBatchSize} before
   *                      deleting whatever has accumulated so far
   * @param concurrency   the maximum number of delete batches in flight at once
   */
  public record DeletionConfigurationProperties(@DefaultValue("10") int maxBatchSize,
                                                @DefaultValue("1") int periodSeconds,
                                                @DefaultValue("3") int concurrency) {

  }

  /**
   * Overrides the defaults for one handler group. Every property left out keeps its default.
   *
   * @param subscribedEntities the entity names the group polls a queue for, replacing the default
   *                           ones; absent to keep the default ones
   */
  public record HandlerGroupConfigurationProperties(@Nullable Set<String> subscribedEntities,
                                                    @Nullable Integer concurrency,
                                                    @Nullable Integer maxPollSize,
                                                    @Nullable Integer minPollSize,
                                                    @Nullable Integer pollersCountCap,
                                                    @Nullable Integer pollWaitSeconds,
                                                    @Nullable HandlerGroupDeletionConfigurationProperties deletion) {

  }

  /**
   * Overrides the deletion defaults for one handler group. Every property left out keeps its
   * default.
   */
  public record HandlerGroupDeletionConfigurationProperties(@Nullable Integer maxBatchSize,
                                                            @Nullable Integer periodSeconds,
                                                            @Nullable Integer concurrency) {

  }

  /**
   * The names of the groups having overrides.
   */
  public Set<String> overriddenGroupNames() {
    return groups != null ? groups.keySet() : Set.of();
  }

  /**
   * The entity names the given group polls a queue for: its overridden ones, if present, otherwise
   * the default ones.
   */
  public Set<String> subscribedEntitiesOf(String groupName) {
    var overrides = overridesOf(groupName);
    if (overrides.subscribedEntities() != null) {
      return overrides.subscribedEntities();
    }
    return subscribedEntities != null ? subscribedEntities : Set.of();
  }

  /**
   * The transport-agnostic {@link QueuePollingProperties} the given group's queues are polled
   * with: its overridden properties, each falling back to the default.
   *
   * @throws SqsQueuesSetupException if the resulting properties are invalid
   */
  public QueuePollingProperties queuePollingPropertiesOf(String groupName) {
    var overrides = overridesOf(groupName);
    var deletionOverrides = requireNonNullElse(
        overrides.deletion(), new HandlerGroupDeletionConfigurationProperties(null, null, null));

    try {
      return QueuePollingProperties.builder()
          .concurrency(requireNonNullElse(overrides.concurrency(), concurrency))
          .maxPollSize(requireNonNullElse(overrides.maxPollSize(), maxPollSize))
          .minPollSize(requireNonNullElse(overrides.minPollSize(), minPollSize))
          .pollersCountCap(requireNonNullElse(overrides.pollersCountCap(), pollersCountCap))
          .pollWaitSeconds(requireNonNullElse(overrides.pollWaitSeconds(), pollWaitSeconds))
          .messageBatchDeletionProperties(
              MessageBatchDeletionProperties.builder()
                  .maxBatchSize(requireNonNullElse(deletionOverrides.maxBatchSize(), deletion.maxBatchSize()))
                  .periodSeconds(requireNonNullElse(deletionOverrides.periodSeconds(), deletion.periodSeconds()))
                  .concurrency(requireNonNullElse(deletionOverrides.concurrency(), deletion.concurrency()))
                  .build())
          .build();
    } catch (QueuePollingSetupException exception) {
      throw new SqsQueuesSetupException(
          "Invalid polling properties of handler group %s: %s".formatted(groupName, exception.getMessage()),
          exception);
    }
  }

  private HandlerGroupConfigurationProperties overridesOf(String groupName) {
    var overrides = groups != null ? groups.get(groupName) : null;
    return overrides != null
        ? overrides
        : new HandlerGroupConfigurationProperties(null, null, null, null, null, null, null);
  }
}
