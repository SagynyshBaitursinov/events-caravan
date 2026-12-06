package dev.baitursinov.caravan.test;

import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.junit.jupiter.SpringExtension;

import java.time.Duration;

import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = SpringBootTestApplication.class)
@ExtendWith(SpringExtension.class)
public abstract class AbstractSpringBootTest {

  private static final Duration EVENTUALLY_TIMEOUT = Duration.ofSeconds(60);
  private static final Duration POLL_INTERVAL = Duration.ofMillis(100);

  protected static void eventually(ThrowingRunnable assertion) {
    await()
        .atMost(EVENTUALLY_TIMEOUT)
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(assertion);
  }

  protected static void consistently(Duration duration, ThrowingRunnable assertion) {
    await()
        .during(duration)
        .atMost(duration.plusSeconds(1))
        .pollInterval(POLL_INTERVAL)
        .untilAsserted(assertion);
  }

}
