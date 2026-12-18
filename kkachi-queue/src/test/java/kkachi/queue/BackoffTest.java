package kkachi.queue;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class BackoffTest {
    @Test
    void doublesFromMinimum() {
        Duration min = Duration.ofSeconds(300), max = Duration.ofSeconds(4000);
        assertThat(Backoff.delay(1, min, max)).isEqualTo(Duration.ofSeconds(300));
        assertThat(Backoff.delay(2, min, max)).isEqualTo(Duration.ofSeconds(600));
        assertThat(Backoff.delay(4, min, max)).isEqualTo(Duration.ofSeconds(2400));
        assertThat(Backoff.delay(5, min, max)).isEqualTo(Duration.ofSeconds(4000));
        assertThat(Backoff.delay(500, min, max)).isEqualTo(Duration.ofSeconds(4000));
    }
}
