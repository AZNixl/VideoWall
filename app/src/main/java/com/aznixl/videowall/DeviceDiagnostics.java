package com.aznixl.videowall;

import android.app.Activity;
import android.graphics.Typeface;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.os.Build;
import android.util.Log;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.lang.reflect.Field;

/** 设备解码能力查询与诊断展示，不依赖 MainActivity。 */
final class DeviceDiagnostics {
    private static final String TAG = "VideoWall";
    private DeviceDiagnostics() {}

    static void showDiagnosticsOn(Activity activity) {
        String text = collectDiagnostics();
        Log.i(TAG, "----- diagnostics -----\n" + text);

        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(14);
        // 从主题取色 —— 之前写死 Color.WHITE，亮色主题下会白底白字看不见
        tv.setTextColor(Palette.of(activity).textPrimary);
        tv.setTypeface(Typeface.MONOSPACE);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView sv = new ScrollView(activity);
        sv.addView(tv);

        new MaterialAlertDialogBuilder(activity)
                .setTitle("设备并发解码能力")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private static String collectDiagnostics() {
        StringBuilder sb = new StringBuilder();
        sb.append("Android ").append(Build.VERSION.RELEASE)
                .append("  (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("机型  ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("SoC   ").append(reflectString("SOC_MODEL")).append('\n');
        sb.append("MPC   ").append(reflectInt("MEDIA_PERFORMANCE_CLASS")).append('\n');
        sb.append("核心  ").append(Runtime.getRuntime().availableProcessors()).append(" 核\n\n");

        for (String mime : new String[]{"video/avc", "video/hevc", "video/vp9", "video/av01"}) {
            sb.append(mime).append("   声明上限 ").append(maxInstances(mime)).append('\n');
            sb.append(codecLines(mime));
        }

        sb.append("\n声明上限只是参考，真实瓶颈常是内存带宽 ——").append('\n');
        sb.append("以不同分辨率下实际能够稳定播放的路数为准。");
        return sb.toString();
    }

    private static String codecLines(String mime) {
        StringBuilder sb = new StringBuilder();
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                try {
                    int inst = info.getCapabilitiesForType(mime).getMaxSupportedInstances();
                    String n = info.getName();
                    boolean hw = !(n.startsWith("OMX.google") || n.startsWith("c2.android"));
                    sb.append("   ").append(hw ? "[HW] " : "[SW] ").append(n)
                            .append("  max=").append(inst).append('\n');
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static int maxInstances(String mime) {
        int best = 0;
        try {
            MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (info.isEncoder()) continue;
                try {
                    best = Math.max(best, info.getCapabilitiesForType(mime).getMaxSupportedInstances());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    private static int reflectInt(String field) {
        try {
            Field f = Build.VERSION.class.getField(field);
            return f.getInt(null);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String reflectString(String field) {
        try {
            Field f = Build.class.getField(field);
            Object v = f.get(null);
            return v == null ? "unknown" : v.toString();
        } catch (Throwable t) {
            return "unknown";
        }
    }

}
