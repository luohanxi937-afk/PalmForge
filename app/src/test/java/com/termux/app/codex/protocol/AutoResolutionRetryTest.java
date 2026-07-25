package app.pforge.app.codex.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class AutoResolutionRetryTest {
    private static final AutoResolutionRetry.Policy POLICY =
        new AutoResolutionRetry.Policy(4, 1_000L, 4_000L);

    @Test
    public void startSchedulesHandlerAndAlarmAtSameElapsedRealtimeDeadline() {
        AutoResolutionRetry.Transition transition = AutoResolutionRetry.start(70_000L, 10_000L);

        assertEquals(AutoResolutionRetry.Action.SCHEDULE, transition.getAction());
        assertEquals(AutoResolutionRetry.Phase.WAITING, transition.getState().getPhase());
        assertEquals(0, transition.getState().getAttemptsStarted());
        assertEquals(1L, transition.getSchedule().getToken());
        assertEquals(70_000L, transition.getSchedule().getTriggerAtElapsedRealtime());
        assertEquals(60_000L, transition.getSchedule().getHandlerDelayMillis());
        assertFalse(transition.getSchedule().isImmediate());
    }

    @Test
    public void overdueStartSchedulesImmediateDeliveryWithoutChangingDeadline() {
        AutoResolutionRetry.Transition transition = AutoResolutionRetry.start(10_000L, 12_000L);

        assertTrue(transition.getSchedule().isImmediate());
        assertEquals(10_000L, transition.getSchedule().getTriggerAtElapsedRealtime());
    }

    @Test
    public void earlyWakeRearmsSameTokenInsteadOfAttempting() {
        AutoResolutionRetry.State waiting = AutoResolutionRetry.start(20_000L, 10_000L).getState();

        AutoResolutionRetry.Transition transition = AutoResolutionRetry.onWake(waiting, 1L, 15_000L);

        assertEquals(AutoResolutionRetry.Action.SCHEDULE, transition.getAction());
        assertSame(waiting, transition.getState());
        assertEquals(1L, transition.getSchedule().getToken());
        assertEquals(5_000L, transition.getSchedule().getHandlerDelayMillis());
    }

    @Test
    public void handlerAndAlarmCanOnlyStartOneAttempt() {
        AutoResolutionRetry.State waiting = AutoResolutionRetry.start(20_000L, 10_000L).getState();

        AutoResolutionRetry.Transition first = AutoResolutionRetry.onWake(waiting, 1L, 20_000L);
        AutoResolutionRetry.Transition duplicate = AutoResolutionRetry.onWake(first.getState(), 1L, 20_001L);

        assertEquals(AutoResolutionRetry.Action.ATTEMPT, first.getAction());
        assertEquals(AutoResolutionRetry.Phase.ATTEMPTING, first.getState().getPhase());
        assertEquals(1, first.getState().getAttemptsStarted());
        assertEquals(AutoResolutionRetry.Action.IGNORE, duplicate.getAction());
        assertSame(first.getState(), duplicate.getState());
    }

    @Test
    public void failureUsesExponentialBackoffAndFreshScheduleTokens() {
        AutoResolutionRetry.State state = dueAttempt();

        AutoResolutionRetry.Transition retryOne = AutoResolutionRetry.onFailure(state, 20_100L, POLICY);
        assertRetry(retryOne, 1, 2L, 21_100L, 1_000L);

        AutoResolutionRetry.Transition attemptTwo = AutoResolutionRetry.onWake(
            retryOne.getState(), retryOne.getSchedule().getToken(), 21_100L);
        AutoResolutionRetry.Transition retryTwo = AutoResolutionRetry.onFailure(
            attemptTwo.getState(), 21_200L, POLICY);
        assertRetry(retryTwo, 2, 3L, 23_200L, 2_000L);

        AutoResolutionRetry.Transition attemptThree = AutoResolutionRetry.onWake(
            retryTwo.getState(), retryTwo.getSchedule().getToken(), 23_200L);
        AutoResolutionRetry.Transition retryThree = AutoResolutionRetry.onFailure(
            attemptThree.getState(), 23_300L, POLICY);
        assertRetry(retryThree, 3, 4L, 27_300L, 4_000L);
    }

    @Test
    public void staleAlarmIsIgnoredAfterRetryWasRescheduled() {
        AutoResolutionRetry.Transition retry = AutoResolutionRetry.onFailure(dueAttempt(), 21_000L, POLICY);

        AutoResolutionRetry.Transition stale = AutoResolutionRetry.onWake(retry.getState(), 1L, 30_000L);

        assertEquals(AutoResolutionRetry.Action.IGNORE, stale.getAction());
        assertSame(retry.getState(), stale.getState());
        assertNull(stale.getSchedule());
    }

    @Test
    public void finalFailureGivesUpWithoutAnotherAlarm() {
        AutoResolutionRetry.State attempting = AutoResolutionRetry.restoreState(
            AutoResolutionRetry.Phase.ATTEMPTING, 4, 20_000L, 4L);

        AutoResolutionRetry.Transition transition = AutoResolutionRetry.onFailure(
            attempting, 30_000L, POLICY);

        assertEquals(AutoResolutionRetry.Action.GIVE_UP, transition.getAction());
        assertEquals(AutoResolutionRetry.Phase.EXHAUSTED, transition.getState().getPhase());
        assertTrue(transition.getState().isTerminal());
        assertNull(transition.getSchedule());
    }

    @Test
    public void successMakesLateAlarmHarmless() {
        AutoResolutionRetry.State succeeded = AutoResolutionRetry.onSuccess(dueAttempt());

        AutoResolutionRetry.Transition lateAlarm = AutoResolutionRetry.onWake(succeeded, 1L, 30_000L);

        assertEquals(AutoResolutionRetry.Phase.SUCCEEDED, succeeded.getPhase());
        assertEquals(AutoResolutionRetry.Action.IGNORE, lateAlarm.getAction());
    }

    @Test
    public void resumeRearmsOverdueWaitingStateImmediately() {
        AutoResolutionRetry.State restored = AutoResolutionRetry.restoreState(
            AutoResolutionRetry.Phase.WAITING, 2, 20_000L, 7L);

        AutoResolutionRetry.Transition transition = AutoResolutionRetry.resume(restored, 30_000L, POLICY);

        assertEquals(AutoResolutionRetry.Action.SCHEDULE, transition.getAction());
        assertEquals(7L, transition.getSchedule().getToken());
        assertEquals(20_000L, transition.getSchedule().getTriggerAtElapsedRealtime());
        assertTrue(transition.getSchedule().isImmediate());
    }

    @Test
    public void resumeTreatsInterruptedAttemptAsFailureAndInvalidatesOldAlarm() {
        AutoResolutionRetry.State restored = AutoResolutionRetry.restoreState(
            AutoResolutionRetry.Phase.ATTEMPTING, 2, 20_000L, 7L);

        AutoResolutionRetry.Transition transition = AutoResolutionRetry.resume(restored, 30_000L, POLICY);

        assertRetry(transition, 2, 8L, 32_000L, 2_000L);
    }

    @Test
    public void retryDeadlineSaturatesOnElapsedRealtimeOverflow() {
        AutoResolutionRetry.State attempting = AutoResolutionRetry.restoreState(
            AutoResolutionRetry.Phase.ATTEMPTING, 1, Long.MAX_VALUE - 10L, 9L);

        AutoResolutionRetry.Transition transition = AutoResolutionRetry.onFailure(
            attempting, Long.MAX_VALUE - 500L, POLICY);

        assertEquals(Long.MAX_VALUE, transition.getSchedule().getTriggerAtElapsedRealtime());
        assertEquals(500L, transition.getSchedule().getHandlerDelayMillis());
    }

    @Test
    public void policyCapsBackoffWithoutOverflow() {
        AutoResolutionRetry.Policy policy = new AutoResolutionRetry.Policy(
            Integer.MAX_VALUE, Long.MAX_VALUE / 2L + 1L, Long.MAX_VALUE);

        assertEquals(Long.MAX_VALUE / 2L + 1L, policy.retryDelayAfterAttempt(1));
        assertEquals(Long.MAX_VALUE, policy.retryDelayAfterAttempt(Integer.MAX_VALUE));
    }

    @Test
    public void invalidTransitionDoesNotSilentlyCorruptState() {
        AutoResolutionRetry.State waiting = AutoResolutionRetry.start(20_000L, 10_000L).getState();

        try {
            AutoResolutionRetry.onFailure(waiting, 11_000L, POLICY);
            fail("Expected invalid phase to be rejected");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("ATTEMPTING"));
        }
    }

    private static AutoResolutionRetry.State dueAttempt() {
        AutoResolutionRetry.State waiting = AutoResolutionRetry.start(20_000L, 10_000L).getState();
        return AutoResolutionRetry.onWake(waiting, 1L, 20_000L).getState();
    }

    private static void assertRetry(
        AutoResolutionRetry.Transition transition,
        int attemptsStarted,
        long token,
        long triggerAt,
        long delay
    ) {
        assertEquals(AutoResolutionRetry.Action.SCHEDULE, transition.getAction());
        assertEquals(AutoResolutionRetry.Phase.WAITING, transition.getState().getPhase());
        assertEquals(attemptsStarted, transition.getState().getAttemptsStarted());
        assertEquals(token, transition.getSchedule().getToken());
        assertEquals(triggerAt, transition.getSchedule().getTriggerAtElapsedRealtime());
        assertEquals(delay, transition.getSchedule().getHandlerDelayMillis());
    }
}
