package com.aznixl.videowall;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 全部设置项的唯一入口。
 *
 * 词汇参考 NextPlayer 的 settings 模块：分组页 → 子页，子页里只有两类条目
 * —— 开关项（switch）与可选项（点击弹单选）。这里把两种都压成了 int/boolean 键。
 */
public final class Prefs {

    private static final String FILE = "videowall";

    // 排布
    public static final int LAYOUT_GRID = 0;   // 自适应宫格
    public static final int LAYOUT_ROW = 1;
    public static final int LAYOUT_COMPOSITE = 2;
    public static final int LAYOUT_TOP_GRID = 3;

    // 音频
    public static final int AUDIO_ALL = 0;     // 全部视频同时出声
    public static final int AUDIO_FOCUS = 1;   // 只让选中格出声
    public static final int AUDIO_MUTE = 2;
    public static final int AUDIO_MIX = 3;
    public static final int AUDIO_DUCK = 4;
    static final String[] AUDIO_NAMES = {"全部出声", "单路独听", "全部静音", "自定义混音", "焦点增强"};
    static final String[] PICTURE_NAMES = {"适应窗口", "裁剪铺满", "拉伸铺满"};
    static final String[] RANDOM_NAMES = {"各自所在文件夹", "全部本地视频", "本地收藏夹"};
    static final float[] BOOSTS = {1.5f, 2f, 2.5f, 3f};

    // 文件夹排序
    public static final int FOLDER_BY_COUNT = 0;
    public static final int FOLDER_BY_NAME = 1;

    // 视频排序
    public static final int VIDEO_BY_DATE = 0;
    public static final int VIDEO_BY_NAME = 1;
    public static final int VIDEO_BY_DURATION = 2;
    public static final int VIDEO_BY_SIZE = 3;

    /** 控制条自动隐藏的候选时长（毫秒），0 = 从不隐藏。 */
    public static final int[] HIDE_TIMEOUTS = {0, 2000, 4000, 8000};

    private final SharedPreferences sp;

    public Prefs(Context context) {
        sp = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    // ---- 排布

    // 收藏独立于选片列表；复制集合后再写入，不修改 SharedPreferences 返回值。
    public java.util.Set<String> favoriteIds() {
        return new java.util.HashSet<>(sp.getStringSet("favoriteVideoIds",
                java.util.Collections.emptySet()));
    }

    public boolean toggleFavorite(long id) {
        java.util.Set<String> ids = favoriteIds();
        String key = Long.toString(id);
        boolean added = ids.add(key);
        if (!added) ids.remove(key);
        sp.edit().putStringSet("favoriteVideoIds", ids).apply();
        return added;
    }

    public int layoutMode() {
        int mode = sp.getInt("layout", LAYOUT_GRID);
        return mode >= LAYOUT_GRID && mode <= LAYOUT_TOP_GRID ? mode : LAYOUT_GRID;
    }

    public void setLayoutMode(int v) {
        sp.edit().putInt("layout", v).apply();
    }

    /**
     * 选的视频不足 4 个时，是否让它们弹性铺满屏幕（而不是留着黑格）。
     * 见 MainActivity.applyLayoutMode —— 铺满时的排布由数量决定。
     */
    public boolean fillScreen() {
        return sp.getBoolean("fillScreen", true);
    }

    public void setFillScreen(boolean v) {
        sp.edit().putBoolean("fillScreen", v).apply();
    }

    /**
     * 起播前是否探测各视频分辨率并在有 4K/2K 时先提醒。
     * 关掉会省掉一次元数据读取，但 4K 并发起不来时就只能靠格子上的错误码发现。
     */
    public boolean preflightCheck() {
        return sp.getBoolean("preflight", true);
    }

    public void setPreflightCheck(boolean v) {
        sp.edit().putBoolean("preflight", v).apply();
    }

    // ---- 明暗主题

    /** 跟随系统。 */
    public static final int THEME_SYSTEM = 0;
    /** 始终亮色。 */
    public static final int THEME_LIGHT = 1;
    /** 始终暗色。 */
    public static final int THEME_DARK = 2;

    public int materialStyle(){return bounded("material_style",0,2);}
    public void setMaterialStyle(int style){
        if(style<0||style>2)return;
        sp.edit().putInt("material_style",style).apply();
        FinishUi.use(style);
    }
    // Do not overwrite the user's original light/dark preference when trying a finish.
    public int themeMode() {
        if(materialStyle()!=FinishUi.CLASSIC)return THEME_LIGHT;
        return sp.getInt("themeMode", THEME_SYSTEM);
    }

    public void setThemeMode(int v) {
        sp.edit().putInt("themeMode", v).apply();
    }

    // ---- 从哪儿开始播

    /** 每次都从头播。 */
    public static final int START_FRESH = 0;
    /** 接着上次看到的位置播（按视频 id 记住每路的位置）。 */
    public static final int START_RESUME = 1;

    public int startMode() {
        return sp.getInt("startMode", START_FRESH);
    }

    public void setStartMode(int v) {
        sp.edit().putInt("startMode", v).apply();
    }

    // 播放进度表："mediaId\tpositionMs" 多行。
    // 只记"看到一半"的：看到尾巴 3 秒内、或开头 2 秒内的都不记，
    // 这样下次要么从头、要么接着看，不会停在"刚播完"的尴尬位置。

    public String resumePositions() {
        return sp.getString("resumePositions", "");
    }

    public void setResumePositions(String v) {
        sp.edit().putString("resumePositions", v).apply();
    }

    /** 解析 "id\t数值" 多行文本；非法行跳过。 */
    public static LinkedHashMap<Long, Long> parseNumbers(String raw) {
        LinkedHashMap<Long, Long> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                out.put(Long.parseLong(line.substring(0, tab)),
                        Long.parseLong(line.substring(tab + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static String formatNumbers(Map<Long, Long> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, Long> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('\t').append(e.getValue());
        }
        return sb.toString();
    }

    // ---- 首次启动的介绍页

    /** 是否已经看过启动介绍页并完成授权。 */
    public boolean onboarded() {
        return sp.getBoolean("onboarded", false);
    }

    public void setOnboarded(boolean v) {
        sp.edit().putBoolean("onboarded", v).apply();
    }

    /** 一次性标志：设置页点「查看使用指引」时置位，主界面消费一次后清掉。 */
    public boolean introRequested() {
        return sp.getBoolean("introRequested", false);
    }

    public void setIntroRequested(boolean v) {
        sp.edit().putBoolean("introRequested", v).apply();
    }

    // ---- 音频

    private int bounded(String key, int fallback, int max) {
        int value = sp.getInt(key, fallback);
        return value >= 0 && value <= max ? value : fallback;
    }

    public int audioMode() { return bounded("audio", AUDIO_ALL, AUDIO_DUCK); }
    public void setAudioMode(int v) {
        if (v >= 0 && v < AUDIO_NAMES.length) sp.edit().putInt("audio", v).apply();
    }
    int backgroundLevel() { return bounded("mixBackground", 20, 100); }
    void setBackgroundLevel(int v) { sp.edit().putInt("mixBackground", v).apply(); }
    int fadeMs() { return bounded("mixFade", 250, 1000); }
    void setFadeMs(int v) { sp.edit().putInt("mixFade", v).apply(); }
    boolean showHandles() { return sp.getBoolean("showHandles", true); }
    void setShowHandles(boolean v) { sp.edit().putBoolean("showHandles", v).apply(); }
    int pictureMode() { return bounded("pictureDefault", 0, 2); }
    void setPictureMode(int v) { sp.edit().putInt("pictureDefault", v).apply(); }
    int randomSource() { return bounded("randomSource", 0, 2); }
    void setRandomSource(int v) { sp.edit().putInt("randomSource", v).apply(); }
    boolean randomPosition() { return sp.getBoolean("randomPosition", false); }
    void setRandomPosition(boolean v) { sp.edit().putBoolean("randomPosition", v).apply(); }
    int boostIndex() { return bounded("boostIndex", 1, BOOSTS.length-1); }
    void setBoostIndex(int v) { sp.edit().putInt("boostIndex", v).apply(); }

    // ---- 播放行为

    public boolean autoPlay() {
        return sp.getBoolean("autoplay", true);
    }

    public void setAutoPlay(boolean v) {
        sp.edit().putBoolean("autoplay", v).apply();
    }

    int defaultPolicy() {
        int type=WallPolicy.validMode(sp.getInt("wallPolicy",0));
        return type==0 ? (loopEach() ? WallPolicy.LOOP : WallPolicy.STOP) : type;
    }
    int rotationSeconds() { return WallPolicy.interval(sp.getInt("rotationSeconds",30)); }
    void setDefaultPolicy(int type,int seconds) {
        sp.edit().putInt("wallPolicy",type).putBoolean("loop",type==WallPolicy.LOOP)
                .putInt("rotationSeconds",WallPolicy.interval(seconds)).apply();
    }

    public boolean loopEach() {
        return sp.getBoolean("loop", false);
    }

    public void setLoopEach(boolean v) {
        setDefaultPolicy(v ? WallPolicy.LOOP : WallPolicy.STOP, rotationSeconds());
    }

    public boolean keepScreenOn() {
        return sp.getBoolean("keepScreenOn", true);
    }

    public void setKeepScreenOn(boolean v) {
        sp.edit().putBoolean("keepScreenOn", v).apply();
    }

    public boolean rememberPick() {
        return sp.getBoolean("rememberPick", true);
    }

    public void setRememberPick(boolean v) {
        sp.edit().putBoolean("rememberPick", v).apply();
    }

    // ---- 界面（需求：播放时默认隐藏这些信息）

    public boolean showSeekBar() {
        return sp.getBoolean("showSeekBar", false);
    }

    public void setShowSeekBar(boolean v) {
        sp.edit().putBoolean("showSeekBar", v).apply();
    }

    public boolean showName() {
        return sp.getBoolean("showName", false);
    }

    public void setShowName(boolean v) {
        sp.edit().putBoolean("showName", v).apply();
    }

    public boolean showBadge() {
        return sp.getBoolean("showBadge", false);
    }

    public void setShowBadge(boolean v) {
        sp.edit().putBoolean("showBadge", v).apply();
    }

    public int hideTimeout() {
        return sp.getInt("hideTimeout", 4000);
    }

    public void setHideTimeout(int v) {
        sp.edit().putInt("hideTimeout", v).apply();
    }

    // ---- 媒体库

    public boolean showThumbnails() {
        return sp.getBoolean("thumbs", true);
    }

    public void setShowThumbnails(boolean v) {
        sp.edit().putBoolean("thumbs", v).apply();
    }

    public int folderSort() {
        return sp.getInt("folderSort", FOLDER_BY_COUNT);
    }

    public void setFolderSort(int v) {
        sp.edit().putInt("folderSort", v).apply();
    }

    /**
     * 升序还是降序。默认**降序** —— 因为这个开关的含义随排序依据变：
     * 按数量降序＝最多的在前，按日期降序＝最新的在前，两个默认都是合理的。
     * （界面上不写"升序/降序"，而是按依据显示 A-Z / Z-A、最短 / 最长优先…，
     *   和 NextPlayer 的做法一致。）
     */
    public boolean folderSortAsc() {
        return sp.getBoolean("folderSortAsc", false);
    }

    public void setFolderSortAsc(boolean v) {
        sp.edit().putBoolean("folderSortAsc", v).apply();
    }

    public boolean videoSortAsc() {
        return sp.getBoolean("videoSortAsc", false);
    }

    public void setVideoSortAsc(boolean v) {
        sp.edit().putBoolean("videoSortAsc", v).apply();
    }

    // 浏览模式
    /** 按文件夹（默认）：文件夹列表 → 点进去是视频。 */
    public static final int BROWSE_FOLDER = 0;
    /** 树形目录：按真实路径层级展开。 */
    public static final int BROWSE_TREE = 1;
    /** 视频：不分文件夹，所有视频平铺。 */
    public static final int BROWSE_VIDEO = 2;

    public int browseMode() {
        int v = sp.getInt("browseMode", BROWSE_FOLDER);
        return (v >= BROWSE_FOLDER && v <= BROWSE_VIDEO) ? v : BROWSE_FOLDER;
    }

    public void setBrowseMode(int v) {
        sp.edit().putInt("browseMode", v).apply();
    }

    // ---- 语音识别（实时字幕）

    public boolean asrEnabled() {
        return sp.getBoolean("asrEnabled", false);
    }

    public void setAsrEnabled(boolean v) {
        sp.edit().putBoolean("asrEnabled", v).apply();
    }

    /** 选中的模型名（{@code AsrModels.Model.name}）。空串 = 用扫到的第一个。 */
    public String asrModel() {
        String s = sp.getString("asrModel", "");
        return s == null ? "" : s;
    }

    public void setAsrModel(String v) {
        sp.edit().putString("asrModel", v == null ? "" : v).apply();
    }

    /** Whisper 语言码；"auto" 让它自己判断。 */
    public String asrLanguage() {
        String s = sp.getString("asrLang", "auto");
        return s == null || s.isEmpty() ? "auto" : s;
    }

    public void setAsrLanguage(String v) {
        sp.edit().putString("asrLang", v == null ? "auto" : v).apply();
    }

    /** 推理线程数。手机上 4 是个稳妥值：再多收益递减，还会跟视频解码抢核。 */
    public int asrThreads() {
        int v = sp.getInt("asrThreads", 4);
        return Math.max(1, Math.min(8, v));
    }

    public void setAsrThreads(int v) {
        sp.edit().putInt("asrThreads", Math.max(1, Math.min(8, v))).apply();
    }

    /**
     * 字幕翻译模式。
     *
     * <ul>
     *   <li>0 = 原文</li>
     *   <li>1 = Whisper 翻成英文（离线，只能出英文 —— 它的 translate 任务固定成这样）</li>
     *   <li>2 = 走在线 API 翻成中文（OpenAI 兼容端点，用户自己填）</li>
     * </ul>
     */
    public static final int TR_NONE = 0;
    public static final int TR_WHISPER_EN = 1;
    public static final int TR_API = 2;
    /** 本地 llama.cpp + GGUF 翻译模型（离线，慢但不出设备）。 */
    public static final int TR_LOCAL = 3;

    public int asrTranslateMode() {
        int v = sp.getInt("asrTrMode", TR_NONE);
        return (v >= 0 && v <= 3) ? v : TR_NONE;
    }

    public void setAsrTranslateMode(int v) {
        sp.edit().putInt("asrTrMode", Math.max(0, Math.min(3, v))).apply();
    }

    // ---- 本地翻译模型

    /** 选中的 GGUF 文件名（{@code AsrModels.Model.name}）。空串 = 扫到的第一个。 */
    public String mtModel() {
        String s = sp.getString("mtModel", "");
        return s == null ? "" : s;
    }

    public void setMtModel(String v) {
        sp.edit().putString("mtModel", v == null ? "" : v).apply();
    }

    public int mtThreads() {
        int v = sp.getInt("mtThreads", 4);
        return Math.max(1, Math.min(8, v));
    }

    public void setMtThreads(int v) {
        sp.edit().putInt("mtThreads", Math.max(1, Math.min(8, v))).apply();
    }

    /** 实时字幕是否也走本地翻译（默认关 —— 7B 在手机上实时很勉强）。 */
    public boolean mtRealtime() {
        return sp.getBoolean("mtRealtime", false);
    }

    public void setMtRealtime(boolean v) {
        sp.edit().putBoolean("mtRealtime", v).apply();
    }

    // ---- 在线翻译接口（OpenAI 兼容）

    public String trBase() {
        return nz(sp.getString("trBase", ""));
    }

    public void setTrBase(String v) {
        sp.edit().putString("trBase", v == null ? "" : v.trim()).apply();
    }

    public String trKey() {
        return nz(sp.getString("trKey", ""));
    }

    public void setTrKey(String v) {
        sp.edit().putString("trKey", v == null ? "" : v.trim()).apply();
    }

    public String trModel() {
        String s = sp.getString("trModel", "");
        return nz(s).isEmpty() ? "gpt-4o-mini" : s.trim();
    }

    public void setTrModel(String v) {
        sp.edit().putString("trModel", v == null ? "" : v.trim()).apply();
    }

    /** 目标语言。目前只暴露"简体中文"，留着这个字段方便以后加。 */
    public String trTarget() {
        String s = sp.getString("trTarget", "简体中文");
        return nz(s).isEmpty() ? "简体中文" : s.trim();
    }

    public void setTrTarget(String v) {
        sp.edit().putString("trTarget", v == null ? "简体中文" : v.trim()).apply();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ---- 字幕

    /** 字幕文字大小（sp）。 */
    public int subtitleSize() {
        return sp.getInt("subSize", 16);
    }

    public void setSubtitleSize(int v) {
        sp.edit().putInt("subSize", v).apply();
    }

    /**
     * 字幕字符编码。空串 = 自动（先按 UTF-8 解，出现替换字符再转 GB18030）。
     * 之所以让用户能手动指定：网上的中文字幕什么编码都有，
     * 自动猜错就是满屏问号，得留一个人工兜底。
     */
    public String subtitleCharset() {
        String s = sp.getString("subCharset", "");
        return s == null ? "" : s;
    }

    public void setSubtitleCharset(String v) {
        sp.edit().putString("subCharset", v == null ? "" : v).apply();
    }

    /** 首页文件夹用两列网格还是单列列表。 */
    public boolean folderGrid() {
        return sp.getBoolean("folderGrid", false);
    }

    public void setFolderGrid(boolean v) {
        sp.edit().putBoolean("folderGrid", v).apply();
    }

    public int videoSort() {
        return sp.getInt("videoSort", VIDEO_BY_DATE);
    }

    public void setVideoSort(int v) {
        sp.edit().putInt("videoSort", v).apply();
    }

    // ---- 不显示的文件夹
    //
    // 存成多行文本，每行 "bucketId\t文件夹名"。
    // 之所以连名字一起存：这样即使某个文件夹暂时没有视频了，
    // 在设置页里也仍然能看到它、并且取消排除。
    // 目录名里的换行/制表符会被压成空格（极端路径，不为此上转义）。
    //
    // 解析/序列化放在这里而不是各自 Activity 里，保证读写格式只有一份定义。

    public String excludedFolders() {
        return sp.getString("excludedFolders", "");
    }

    public void setExcludedFolders(String v) {
        sp.edit().putString("excludedFolders", v).apply();
    }

    /** 解析 "bucketId\t名称" 多行文本；非法行直接跳过。 */
    public static LinkedHashMap<Long, String> parseFolders(String raw) {
        LinkedHashMap<Long, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                out.put(Long.parseLong(line.substring(0, tab)), line.substring(tab + 1));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static String formatFolders(Map<Long, String> map) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Long, String> e : map.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            String name = e.getValue() == null ? "" : e.getValue();
            sb.append(e.getKey()).append('\t')
                    .append(name.replace('\n', ' ').replace('\t', ' '));
        }
        return sb.toString();
    }

    // ---- 记住上次的选择（媒体 id 列表，逗号分隔；空串表示没有）

    public String pickedIds() {
        return sp.getString("pickedIds", "");
    }

    public void setPickedIds(String v) {
        sp.edit().putString("pickedIds", v).apply();
    }

    public long lastBucket() {
        return sp.getLong("lastBucket", Long.MIN_VALUE);
    }

    public void setLastBucket(long v) {
        sp.edit().putLong("lastBucket", v).apply();
    }
}
