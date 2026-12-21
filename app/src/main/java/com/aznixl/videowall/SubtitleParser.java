package com.aznixl.videowall;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.List;

/** 独立的 SRT 字幕解析与时间格式化，不依赖 Android 生命周期。 */
final class SubtitleParser {
    private SubtitleParser() {}

    static void parse(BufferedReader br, List<long[]> cues, List<String> texts)
            throws IOException {
        String line;
        long[] pending = null;
        StringBuilder body = new StringBuilder();
        while ((line = br.readLine()) != null) {
            String s = line.trim();
            if (s.isEmpty()) {
                if (pending != null) {
                    cues.add(pending);
                    texts.add(body.toString().trim());
                }
                pending = null;
                body.setLength(0);
                continue;
            }
            if (s.contains("-->")) {
                String[] parts = s.split("-->");
                if (parts.length == 2) {
                    long st = srtTime(parts[0].trim());
                    long en = srtTime(parts[1].trim());
                    if (st >= 0 && en > st) pending = new long[]{st, en};
                }
                continue;
            }
            if (pending == null) continue;      // 序号行，跳过
            if (body.length() > 0) body.append('\n');
            // 去掉 SRT 里常见的行内标签 <i> </i> <font ...>
            body.append(s.replaceAll("<[^>]+>", ""));
        }
        if (pending != null) {
            cues.add(pending);
            texts.add(body.toString().trim());
        }
    }

    /** "00:00:01,000" / "00:01,000" → 毫秒。解析不了返回 -1。 */
    private static long srtTime(String s) {
        try {
            String t = s.replace(',', '.');
            String[] hms = t.split(":");
            double h = 0, m = 0, sec;
            if (hms.length == 3) {
                h = Double.parseDouble(hms[0]);
                m = Double.parseDouble(hms[1]);
                sec = Double.parseDouble(hms[2]);
            } else if (hms.length == 2) {
                m = Double.parseDouble(hms[0]);
                sec = Double.parseDouble(hms[1]);
            } else {
                return -1;
            }
            return (long) ((h * 3600 + m * 60 + sec) * 1000);
        } catch (Throwable t) {
            return -1;
        }
    }

    static String formatTime(long ms) {
        long h = ms / 3600000;
        long m = (ms % 3600000) / 60000;
        long s = (ms % 60000) / 1000;
        long msec = ms % 1000;
        return String.format(java.util.Locale.ROOT, "%02d:%02d:%02d,%03d", h, m, s, msec);
    }

}
