package kkachi.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class MaildirNamesTest {

    private static Clock fixedClock() {
        return Clock.fixed(Instant.ofEpochSecond(1734420000, 482_913_000), ZoneOffset.UTC);
    }

    @Test
    void formatsName() {
        var n = new MaildirNames(fixedClock(), 5124, "mail.kkachi.test");
        assertThat(n.next(2048)).isEqualTo("1734420000.M482913P5124Q1.mail.kkachi.test,S=2048");
        assertThat(n.next(10)).isEqualTo("1734420000.M482913P5124Q2.mail.kkachi.test,S=10");
    }

    @Test
    void microsecondsAreNotZeroPadded() {
        var clock = Clock.fixed(Instant.ofEpochSecond(1734420000, 5_000), ZoneOffset.UTC);
        var n = new MaildirNames(clock, 1, "h");
        assertThat(n.next(1)).isEqualTo("1734420000.M5P1Q1.h,S=1");
    }

    @Test
    void escapesSlashAndColonInHost() {
        var n = new MaildirNames(fixedClock(), 1, "a/b:c");
        var name = n.next(1);
        assertThat(name).contains("a\\057b\\072c");
        assertThat(name).doesNotContain(":").doesNotContain("/");
    }

    @Test
    void namesAreUniqueAcrossThreads() throws InterruptedException {
        var n = new MaildirNames(fixedClock(), 1, "h");
        Set<String> names = ConcurrentHashMap.newKeySet();
        int threads = 8;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            Thread.ofPlatform().start(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 1000; i++) {
                        names.add(n.next(1));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await();
        assertThat(names).hasSize(8000);
    }
}
