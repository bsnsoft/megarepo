package de.bsnsoft.megarepo.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RepositorySizesTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AtomicLong now = new AtomicLong();
    private final RepositorySizes sizes = new RepositorySizes(jdbc, now::get);

    @Test
    @DisplayName("a quick answer is asked for every time")
    void small() {
        countingTakes(Duration.ofMillis(20));

        sizes.current();
        sizes.current();

        verifyCounted(2);
    }

    @Test
    @DisplayName("a slow one is used again for ten times as long")
    void large() {
        countingTakes(Duration.ofSeconds(2));

        sizes.current();
        pass(Duration.ofSeconds(19));
        sizes.current();
        verifyCounted(1);

        pass(Duration.ofSeconds(2));
        sizes.current();
        verifyCounted(2);
    }

    @Test
    @DisplayName("but not for longer than a minute")
    void veryLarge() {
        countingTakes(Duration.ofSeconds(30));

        sizes.current();
        pass(Duration.ofSeconds(61));
        sizes.current();

        verifyCounted(2);
    }

    private void countingTakes(Duration duration) {
        doAnswer(call -> {
            pass(duration);
            return null;
        }).when(jdbc).query(anyString(), any(RowCallbackHandler.class));
    }

    private void pass(Duration duration) {
        now.addAndGet(duration.toNanos());
    }

    private void verifyCounted(int times) {
        verify(jdbc, times(times)).query(anyString(), any(RowCallbackHandler.class));
    }
}
