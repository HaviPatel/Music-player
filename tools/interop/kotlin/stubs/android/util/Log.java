package android.util;

/** Interop-harness stub: logcat goes to stderr when INTEROP_VERBOSE=1. */
public final class Log {
    private static final boolean VERBOSE = "1".equals(System.getenv("INTEROP_VERBOSE"));

    private Log() {}

    private static int print(String level, String tag, String msg, Throwable tr) {
        if (VERBOSE) System.err.println(level + " " + tag + ": " + msg + (tr == null ? "" : " (" + tr + ")"));
        return 0;
    }

    public static int d(String tag, String msg, Throwable tr) { return print("D", tag, msg, tr); }
    public static int i(String tag, String msg, Throwable tr) { return print("I", tag, msg, tr); }
    public static int w(String tag, String msg, Throwable tr) { return print("W", tag, msg, tr); }
    public static int e(String tag, String msg, Throwable tr) { return print("E", tag, msg, tr); }
}
