package app.pforge.app.codex.protocol;

public final class AutoResolutionTimer {
    public static final long MIN_DELAY_MILLIS = 60_000L;
    public static final long MAX_DELAY_MILLIS = 240_000L;

    private AutoResolutionTimer() {}

    public static Schedule schedule(long nowElapsedRealtime, long requestedDelayMillis) {
        long delayMillis = Math.max(MIN_DELAY_MILLIS, Math.min(MAX_DELAY_MILLIS, requestedDelayMillis));
        long triggerAtElapsedRealtime = nowElapsedRealtime > Long.MAX_VALUE - delayMillis
            ? Long.MAX_VALUE
            : nowElapsedRealtime + delayMillis;
        return new Schedule(delayMillis, triggerAtElapsedRealtime);
    }

    public static final class Schedule {
        private final long delayMillis;
        private final long triggerAtElapsedRealtime;

        Schedule(long delayMillis, long triggerAtElapsedRealtime) {
            this.delayMillis = delayMillis;
            this.triggerAtElapsedRealtime = triggerAtElapsedRealtime;
        }

        public long getDelayMillis() {
            return delayMillis;
        }

        public long getTriggerAtElapsedRealtime() {
            return triggerAtElapsedRealtime;
        }
    }
}
