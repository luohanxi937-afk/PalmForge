package app.pforge.app.codex.protocol;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AutoResolutionTimerTest {
    @Test
    public void clampsShortDelayAndUsesElapsedRealtimeDeadline() {
        AutoResolutionTimer.Schedule schedule = AutoResolutionTimer.schedule(12_345L, 1L);

        assertEquals(60_000L, schedule.getDelayMillis());
        assertEquals(72_345L, schedule.getTriggerAtElapsedRealtime());
    }

    @Test
    public void clampsLongDelay() {
        AutoResolutionTimer.Schedule schedule = AutoResolutionTimer.schedule(12_345L, 999_999L);

        assertEquals(240_000L, schedule.getDelayMillis());
        assertEquals(252_345L, schedule.getTriggerAtElapsedRealtime());
    }

    @Test
    public void saturatesDeadlineOnOverflow() {
        AutoResolutionTimer.Schedule schedule = AutoResolutionTimer.schedule(Long.MAX_VALUE - 10L, 60_000L);

        assertEquals(Long.MAX_VALUE, schedule.getTriggerAtElapsedRealtime());
    }
}
