package com.aznixl.videowall;

/**
 * 多路视频墙的纯 Java 布局计算引擎。
 * 不持有 Activity、Surface 或播放器，不改变视频播放状态。
 * 使用整数边界分割，避免独立四舍五入导致相邻窗口出现缝隙。
 */
final class WallLayoutEngine {
    static final int GRID = 0;
    static final int ROW = 1;
    static final int COMPOSITE = 2;
    static final int TOP_GRID = 3;

    static boolean hasTopGrid(int n, int mode, boolean fill) {
        if (n < 3) return false;
        if (mode == TOP_GRID) return true;
        return mode == GRID && (fill || n >= 4) && n % 2 == 1 && n != 9;
    }

    static final class Box {
        final int x, y, width, height;
        final boolean secondary;
        Box(int left, int top, int right, int bottom, boolean secondary) {
            this.x = left;
            this.y = top;
            this.width = right - left;
            this.height = bottom - top;
            this.secondary = secondary;
        }
    }

    static final class Plan {
        final Box[] boxes;
        int columns;
        int rows;
        Plan(int count) {
            boxes = new Box[count];
        }
    }

    private WallLayoutEngine() {}

    private static int cut(int total, int part, int count) {
        return (int) ((long) total * part / count);
    }

    /**
     * 空位置返回 null。放大只改变矩形，不改变视频身份。
     * order 为显示顺序，允许主副屏交换而不重建播放器。
     */
    static Plan calculate(int width, int height, int capacity, int active,
                          int mode, boolean fill, int zoom, int[] order) {
        if (capacity < 0 || active < 0 || active > capacity)
            throw new IllegalArgumentException("Invalid window count");
        Plan plan = new Plan(capacity);
        if (width <= 0 || height <= 0 || active == 0) return plan;

        if (zoom >= 0 && zoom < active) {
            plan.columns = plan.rows = 1;
            plan.boxes[zoom] = new Box(0, 0, width, height, false);
            return plan;
        }

        int n = !fill && active < 4 && mode != COMPOSITE && mode != TOP_GRID
                ? Math.min(4, capacity) : active;
        int[] ids = new int[n];
        boolean[] taken = new boolean[n];
        for (int i = 0; i < n; i++) {
            int id = order != null && i < order.length ? order[i] : i;
            if (id < 0 || id >= n || taken[id])
                throw new IllegalArgumentException("Invalid window order");
            ids[i] = id;
            taken[id] = true;
        }

        if (n == 1) {
            plan.columns = plan.rows = 1;
            plan.boxes[ids[0]] = new Box(0, 0, width, height, false);
            return plan;
        }

        if (hasTopGrid(active, mode, fill)) {
            int top = Math.max(1, Math.min((int) Math.round(width * 9.0 / 16),
                    (int) Math.round(height * 0.42)));
            plan.boxes[ids[0]] = new Box(0, 0, width, top, false);
            int rest = n - 1;
            int cols = rest == 2 ? 2 : (int) Math.ceil(Math.sqrt(rest));
            if (height > width && rest > 2) cols = (rest + cols - 1) / cols;
            if (rest == 8) cols = height > width ? 2 : 4;
            int rows = (rest + cols - 1) / cols;
            plan.columns = cols;
            plan.rows = rows + 1;
            for (int r = 0; r < rows; r++) {
                int count = Math.min(cols, rest - r * cols);
                int y0 = top + cut(height - top, r, rows);
                int y1 = top + cut(height - top, r + 1, rows);
                for (int c = 0; c < count; c++) {
                    plan.boxes[ids[1 + r * cols + c]] = new Box(
                            cut(width, c, count), y0, cut(width, c + 1, count), y1, false);
                }
            }
            return plan;
        }

        if (mode == COMPOSITE && n >= 3) {
            int sideCount = n - 2;
            // 顶部默认 16:9，横屏时限制高度，避免挤掉下方主屏。
            int topHeight = Math.max(1, Math.min(
                    (int) Math.round(width * 9.0 / 16.0),
                    (int) Math.round(height * 0.42)));
            int remaining = height - topHeight;
            int split = cut(width, sideCount, sideCount + 1);
            plan.columns = 2;
            plan.rows = sideCount + 1;

            // 第一路主屏，第二路顶部，其余视频在右侧依次排列。
            plan.boxes[ids[0]] = new Box(0, topHeight, split, height, false);
            plan.boxes[ids[1]] = new Box(0, 0, width, topHeight, false);
            for (int i = 0; i < sideCount; i++) {
                int y0 = topHeight + cut(remaining, i, sideCount);
                int y1 = topHeight + cut(remaining, i + 1, sideCount);
                plan.boxes[ids[i + 2]] = new Box(split, y0, width, y1, true);
            }
            return plan;
        }

        if (mode != ROW && n == 3) {
            // 兼容原版三路一大两小。
            int split = width / 2;
            plan.columns = plan.rows = 2;
            plan.boxes[ids[0]] = new Box(0, 0, split, height, false);
            plan.boxes[ids[1]] = new Box(split, 0, width, height / 2, false);
            plan.boxes[ids[2]] = new Box(split, height / 2, width, height, false);
            return plan;
        }

        int cols;
        if (mode == ROW) {
            cols = n;
        } else if (n == 2) {
            cols = width >= height ? 2 : 1;
        } else if (n == 4) {
            cols = 2;
        } else {
            // 竖屏六路为 2×3，横屏六路为 3×2，九路为 3×3。
            int longer = (int) Math.ceil(Math.sqrt(n));
            int shorter = (n + longer - 1) / longer;
            cols = width >= height ? longer : shorter;
        }
        int rows = (n + cols - 1) / cols;
        plan.columns = cols;
        plan.rows = rows;
        for (int r = 0; r < rows; r++) {
            int count = Math.min(cols, n - r * cols);
            int y0 = cut(height, r, rows);
            int y1 = cut(height, r + 1, rows);
            for (int c = 0; c < count; c++) {
                int i = r * cols + c;
                int x0 = cut(width, c, count);
                int x1 = cut(width, c + 1, count);
                plan.boxes[ids[i]] = new Box(x0, y0, x1, y1, false);
            }
        }
        return plan;
    }
}