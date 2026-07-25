package app.pforge.app.codex.protocol;

import java.util.Objects;

/**
 * Deterministic retry state for automatically resolving an app-server interaction.
 *
 * <p>A {@link Action#SCHEDULE} transition is authoritative: replace both the Handler callback
 * and the ELAPSED_REALTIME_WAKEUP alarm with the returned schedule, and include its token in both
 * delivery paths. Keeping an attempt in {@link Phase#ATTEMPTING} until the writer reports success
 * or failure prevents the Handler and alarm from submitting the same response twice.</p>
 */
public final class AutoResolutionRetry {
    public static final int DEFAULT_MAX_ATTEMPTS = 6;
    public static final long DEFAULT_INITIAL_RETRY_DELAY_MILLIS = 1_000L;
    public static final long DEFAULT_MAX_RETRY_DELAY_MILLIS = 30_000L;
    public static final Policy DEFAULT_POLICY = new Policy(
        DEFAULT_MAX_ATTEMPTS,
        DEFAULT_INITIAL_RETRY_DELAY_MILLIS,
        DEFAULT_MAX_RETRY_DELAY_MILLIS);

    public enum Phase {
        WAITING,
        ATTEMPTING,
        SUCCEEDED,
        EXHAUSTED,
        CANCELLED
    }

    public enum Action {
        SCHEDULE,
        ATTEMPT,
        IGNORE,
        GIVE_UP
    }

    public static final class Policy {
        private final int maxAttempts;
        private final long initialRetryDelayMillis;
        private final long maxRetryDelayMillis;

        public Policy(int maxAttempts, long initialRetryDelayMillis, long maxRetryDelayMillis) {
            if (maxAttempts <= 0) throw new IllegalArgumentException("maxAttempts must be positive");
            if (initialRetryDelayMillis <= 0L) {
                throw new IllegalArgumentException("initialRetryDelayMillis must be positive");
            }
            if (maxRetryDelayMillis < initialRetryDelayMillis) {
                throw new IllegalArgumentException(
                    "maxRetryDelayMillis must not be shorter than initialRetryDelayMillis");
            }
            this.maxAttempts = maxAttempts;
            this.initialRetryDelayMillis = initialRetryDelayMillis;
            this.maxRetryDelayMillis = maxRetryDelayMillis;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public long getInitialRetryDelayMillis() {
            return initialRetryDelayMillis;
        }

        public long getMaxRetryDelayMillis() {
            return maxRetryDelayMillis;
        }

        public long retryDelayAfterAttempt(int attemptsStarted) {
            if (attemptsStarted <= 0) {
                throw new IllegalArgumentException("attemptsStarted must be positive");
            }
            long delayMillis = initialRetryDelayMillis;
            int remainingDoublings = attemptsStarted - 1;
            while (remainingDoublings > 0 && delayMillis < maxRetryDelayMillis) {
                delayMillis = delayMillis > maxRetryDelayMillis / 2L
                    ? maxRetryDelayMillis
                    : delayMillis * 2L;
                remainingDoublings--;
            }
            return Math.min(delayMillis, maxRetryDelayMillis);
        }
    }

    public static final class State {
        private final Phase phase;
        private final int attemptsStarted;
        private final long nextAttemptAtElapsedRealtime;
        private final long scheduleToken;

        private State(
            Phase phase,
            int attemptsStarted,
            long nextAttemptAtElapsedRealtime,
            long scheduleToken
        ) {
            this.phase = phase;
            this.attemptsStarted = attemptsStarted;
            this.nextAttemptAtElapsedRealtime = nextAttemptAtElapsedRealtime;
            this.scheduleToken = scheduleToken;
        }

        public Phase getPhase() {
            return phase;
        }

        public int getAttemptsStarted() {
            return attemptsStarted;
        }

        public long getNextAttemptAtElapsedRealtime() {
            return nextAttemptAtElapsedRealtime;
        }

        public long getScheduleToken() {
            return scheduleToken;
        }

        public boolean isTerminal() {
            return phase == Phase.SUCCEEDED || phase == Phase.EXHAUSTED || phase == Phase.CANCELLED;
        }
    }

    public static final class Schedule {
        private final long token;
        private final long triggerAtElapsedRealtime;
        private final long handlerDelayMillis;

        private Schedule(long token, long triggerAtElapsedRealtime, long handlerDelayMillis) {
            this.token = token;
            this.triggerAtElapsedRealtime = triggerAtElapsedRealtime;
            this.handlerDelayMillis = handlerDelayMillis;
        }

        public long getToken() {
            return token;
        }

        public long getTriggerAtElapsedRealtime() {
            return triggerAtElapsedRealtime;
        }

        public long getHandlerDelayMillis() {
            return handlerDelayMillis;
        }

        public boolean isImmediate() {
            return handlerDelayMillis == 0L;
        }
    }

    public static final class Transition {
        private final Action action;
        private final State state;
        private final Schedule schedule;

        private Transition(Action action, State state, Schedule schedule) {
            this.action = action;
            this.state = state;
            this.schedule = schedule;
        }

        public Action getAction() {
            return action;
        }

        public State getState() {
            return state;
        }

        public Schedule getSchedule() {
            return schedule;
        }
    }

    private AutoResolutionRetry() {}

    public static Transition start(long triggerAtElapsedRealtime, long nowElapsedRealtime) {
        requireElapsedRealtime(triggerAtElapsedRealtime, "triggerAtElapsedRealtime");
        requireElapsedRealtime(nowElapsedRealtime, "nowElapsedRealtime");
        State state = new State(Phase.WAITING, 0, triggerAtElapsedRealtime, 1L);
        return scheduled(state, nowElapsedRealtime);
    }

    /** Recreates a state from primitives stored by the parent process. */
    public static State restoreState(
        Phase phase,
        int attemptsStarted,
        long nextAttemptAtElapsedRealtime,
        long scheduleToken
    ) {
        Objects.requireNonNull(phase, "phase");
        if (attemptsStarted < 0) throw new IllegalArgumentException("attemptsStarted must not be negative");
        requireElapsedRealtime(nextAttemptAtElapsedRealtime, "nextAttemptAtElapsedRealtime");
        if (scheduleToken <= 0L) throw new IllegalArgumentException("scheduleToken must be positive");
        if (phase == Phase.ATTEMPTING && attemptsStarted == 0) {
            throw new IllegalArgumentException("ATTEMPTING state requires a started attempt");
        }
        return new State(phase, attemptsStarted, nextAttemptAtElapsedRealtime, scheduleToken);
    }

    public static Transition onWake(
        State state,
        long deliveredScheduleToken,
        long nowElapsedRealtime
    ) {
        Objects.requireNonNull(state, "state");
        requireElapsedRealtime(nowElapsedRealtime, "nowElapsedRealtime");
        if (state.phase != Phase.WAITING || deliveredScheduleToken != state.scheduleToken) {
            return ignored(state);
        }
        if (nowElapsedRealtime < state.nextAttemptAtElapsedRealtime) {
            return scheduled(state, nowElapsedRealtime);
        }
        State attempting = new State(
            Phase.ATTEMPTING,
            incrementAttempts(state.attemptsStarted),
            state.nextAttemptAtElapsedRealtime,
            state.scheduleToken);
        return new Transition(Action.ATTEMPT, attempting, null);
    }

    public static Transition onFailure(State state, long nowElapsedRealtime, Policy policy) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(policy, "policy");
        requireElapsedRealtime(nowElapsedRealtime, "nowElapsedRealtime");
        requirePhase(state, Phase.ATTEMPTING);
        if (state.attemptsStarted >= policy.maxAttempts) {
            State exhausted = new State(
                Phase.EXHAUSTED,
                state.attemptsStarted,
                state.nextAttemptAtElapsedRealtime,
                state.scheduleToken);
            return new Transition(Action.GIVE_UP, exhausted, null);
        }
        long delayMillis = policy.retryDelayAfterAttempt(state.attemptsStarted);
        State waiting = new State(
            Phase.WAITING,
            state.attemptsStarted,
            saturatedAdd(nowElapsedRealtime, delayMillis),
            nextScheduleToken(state.scheduleToken));
        return scheduled(waiting, nowElapsedRealtime);
    }

    /**
     * Rearms a waiting state after service recreation. An interrupted attempt is treated as a
     * failed attempt so it receives a fresh token and cannot race a stale pre-restart alarm.
     */
    public static Transition resume(State state, long nowElapsedRealtime, Policy policy) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(policy, "policy");
        requireElapsedRealtime(nowElapsedRealtime, "nowElapsedRealtime");
        if (state.phase == Phase.WAITING) return scheduled(state, nowElapsedRealtime);
        if (state.phase == Phase.ATTEMPTING) return onFailure(state, nowElapsedRealtime, policy);
        return ignored(state);
    }

    public static State onSuccess(State state) {
        Objects.requireNonNull(state, "state");
        requirePhase(state, Phase.ATTEMPTING);
        return new State(
            Phase.SUCCEEDED,
            state.attemptsStarted,
            state.nextAttemptAtElapsedRealtime,
            state.scheduleToken);
    }

    public static State cancel(State state) {
        Objects.requireNonNull(state, "state");
        if (state.isTerminal()) return state;
        return new State(
            Phase.CANCELLED,
            state.attemptsStarted,
            state.nextAttemptAtElapsedRealtime,
            state.scheduleToken);
    }

    private static Transition scheduled(State state, long nowElapsedRealtime) {
        long delayMillis = state.nextAttemptAtElapsedRealtime <= nowElapsedRealtime
            ? 0L
            : state.nextAttemptAtElapsedRealtime - nowElapsedRealtime;
        Schedule schedule = new Schedule(
            state.scheduleToken,
            state.nextAttemptAtElapsedRealtime,
            delayMillis);
        return new Transition(Action.SCHEDULE, state, schedule);
    }

    private static Transition ignored(State state) {
        return new Transition(Action.IGNORE, state, null);
    }

    private static void requirePhase(State state, Phase expected) {
        if (state.phase != expected) {
            throw new IllegalStateException("Expected " + expected + " state but was " + state.phase);
        }
    }

    private static int incrementAttempts(int attemptsStarted) {
        if (attemptsStarted == Integer.MAX_VALUE) {
            throw new IllegalStateException("attempt counter overflow");
        }
        return attemptsStarted + 1;
    }

    private static long nextScheduleToken(long currentToken) {
        if (currentToken == Long.MAX_VALUE) {
            throw new IllegalStateException("schedule token overflow");
        }
        return currentToken + 1L;
    }

    private static long saturatedAdd(long value, long increment) {
        return value > Long.MAX_VALUE - increment ? Long.MAX_VALUE : value + increment;
    }

    private static void requireElapsedRealtime(long value, String name) {
        if (value < 0L) throw new IllegalArgumentException(name + " must not be negative");
    }
}
