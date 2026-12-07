package android.os;

/**
 * Interop-harness stub. The clock is driven by the harness (virtual time of the coroutine test
 * scheduler), so positions, heartbeats and timeouts in LinkEngine are deterministic.
 */
public final class SystemClock {
    public static volatile java.util.function.LongSupplier clock = () -> 0L;

    private SystemClock() {}

    public static long elapsedRealtime() {
        return clock.getAsLong();
    }
}
