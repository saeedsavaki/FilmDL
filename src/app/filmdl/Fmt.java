package app.filmdl;

import java.util.Locale;

/** Number formatting for the UI. Pure Java. */
public final class Fmt {
    private Fmt() {}

    public static String bytes(long b) {
        if (b < 0) return "?";
        if (b < 1024) return b + " B";
        if (b < 1024L * 1024) return String.format(Locale.US, "%.0f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024));
        }
        return String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024 * 1024));
    }

    public static String speed(long bps) {
        if (bps <= 0) return "";
        return bytes(bps) + "/s";
    }

    public static String duration(double seconds) {
        if (seconds <= 0) return "?";
        long s = Math.round(seconds);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, sec);
        return String.format(Locale.US, "%d:%02d", m, sec);
    }

    public static String eta(long remainingBytes, long bps) {
        if (bps <= 0 || remainingBytes <= 0) return "";
        return duration(remainingBytes / (double) bps);
    }
}
