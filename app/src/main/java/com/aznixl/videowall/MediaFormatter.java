package com.aznixl.videowall;

/** 媒体库通用格式化工具。 */
final class MediaFormatter {
    private MediaFormatter() {}

    static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1048576) return (bytes / 1024) + " KB";
        return String.format("%.1f MB", bytes / 1048576.0);
    }

    static String mmss(long ms) {
        long s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }
}
