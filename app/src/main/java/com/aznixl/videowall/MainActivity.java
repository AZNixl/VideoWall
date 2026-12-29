package com.aznixl.videowall;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.Size;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import com.aznixl.videowall.asr.AsrModels;
import com.aznixl.videowall.asr.AsrWorker;
import com.aznixl.videowall.asr.LocalMt;
import com.aznixl.videowall.asr.TrEngine;
import com.aznixl.videowall.asr.Translator;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 视频墙 —— 多路视频同时铺满屏幕播放。
 *
 * 流程：进入 → 按文件夹挑视频→ 开始播放 → 按选定排布铺满全屏。
 *
 * 血统：UI 骨架与交互思路来自一份 Tasker「Java 代码」动作里的 650 行内嵌脚本，
 * 本文件把它重写为正规 Activity，并按实际使用反馈逐步重做交互与设置。
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "VideoWall";
    // 实验版防止误选大量视频；布局引擎不依赖此值。
    private static final int EXPERIMENT_LIMIT = 16;
    private static final int REQ_PERM = 1001;
    /** 用 SAF 让用户选一个字幕文件。 */
    private static final int REQ_PICK_SRT = 1002;
    private static final int THUMB_CACHE_BYTES = (int) Math.min(
            24L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 8);
    private static final long SEEK_STEP_MS = 10_000L;

    // 界面用色。
    //
    // 以前这些是 static final 常量（写死的暗色）。现在改成实例字段、在 onCreate 里
    // 从当前主题解析 —— 名字保持不变，所以下面所有使用点都不用改。
    // 想加新色值就加一个字段 + 在 applyPalette() 里赋一次。
    private int BG;
    private int CARD;
    private int STROKE;
    private int ACCENT;
    private int ON_ACCENT;
    private int WARN;
    private int MUTED;
    private int SECTION_ACCENT;
    /** 正文主色（列表项标题等）。 */
    private int TEXT_PRIMARY;
    /** 中性胶囊底色（设置键、禁用态主按钮）。 */
    private int CHIP;
    /** 选中态胶囊底色（已选槽位、文件夹图标、选中行）。 */
    private int CHIP_ON;
    /** 占位/禁用文字。 */
    private int TEXT3;

    /**
     * 播放页里那些压在**视频画面**上的元素（顶栏底衬、编号、文件名、逐格按钮）
     * 一律保持深色半透明 —— 它们底下是不确定亮度的视频，
     * 跟主题走反而会在亮色主题下糊成一片。这是有意为之，不是漏改。
     */
    private static final int OVER_VIDEO_SCRIM = PlayerUi.SCRIM;
    private static final int OVER_VIDEO_CHIP = PlayerUi.CHIP;

    private float dp;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final android.util.LruCache<Long, Bitmap> thumbCache =
            new android.util.LruCache<Long, Bitmap>(THUMB_CACHE_BYTES) {
                @Override protected int sizeOf(Long id, Bitmap bitmap) {
                    return bitmap.getAllocationByteCount();
                }
            };

    private Prefs prefs;
    private CoverArt covers;
    private long coverVersion;
    private volatile int imageEpoch;
    private String lastHidden="";
    private void invalidateArtwork(){
        imageEpoch++;
        coverVersion=CoverArt.version(this);
        thumbCache.evictAll();
    }
    private void artworkChanged(){
        invalidateArtwork();
        if(!loading&&!playing)refreshPickUi();
    }

    /**
     * 窗口内边距（状态栏 / 导航栏 / 挖孔）。四个方向都只记录「见过的最大值」：
     * 进沉浸式后系统栏隐藏、insets 归零，此时必须继续用缓存值，
     * 否则控制条会顶进状态栏或刘海。
     */
    private int insetTop;
    private int insetBottom;
    private int insetLeft;
    private int insetRight;
    /** 系统手势区（底部"上滑回桌面"那条）的高度。用来把最下排的控件抬出去。 */
    private int insetGestureBottom;
    /**
     * 系统手势区在左右两侧的宽度。
     *
     * 实测（6.7 寸、Android 15、640dpi 机型 + 手势导航）：竖屏下 systemGestures 是
     *   left  [0,0][120,3168]      ← 左边缘 120px（30dp）整条
     *   right [1320,0][1440,3168]  ← 右边缘 120px 整条
     *   bottom 高度 0（导航栏在沉浸式下已隐藏）
     * 也就是说**冲突在左右两侧，不在底部** —— 进度条横跨整格宽度，
     * 最外两列的进度条末端正落在手势带里，拖到边上就触发返回手势。
     */
    private int insetGestureLeft;
    private int insetGestureRight;

    // ---- 数据
    private final List<MediaItem> allItems = new ArrayList<>();
    private final List<MediaFolder> folders = new ArrayList<>();
    private final List<MediaItem> picked = new ArrayList<>();
    private MediaFolder openedFolder;
    private boolean loading = true;
    /** 媒体库只会加载一次；介绍页和 onResume 都可能触发，得防重入。 */
    private boolean libraryLoadStarted;
    /** 首页的下拉刷新容器。 */
    private SwipeRefreshLayout pickRefresh;
    /** 本次启动是否已经弹过一次系统权限框 —— 用来区分"还没问过"和"问过被拒了"。 */
    private boolean permAskedOnce;
    /** onCreate 时用的主题档位；onResume 发现设置变了就重建自己。 */
    private int themeModeAtCreate,finishAtCreate;
    /** onCreate 时系统是不是深色。用于「跟随系统」时把系统变化也接住。 */
    private boolean nightAtCreate;

    // ---- 选择页
    private FrameLayout root;
    private View introView;
    private TextView introPrimary;
    private TextView introStatus;
    private boolean introShowing;
    private LinearLayout pickView;
    private LinearLayout pickBottomBar;
    private LinearLayout listContainer;
    private TextView breadcrumb;
    private LinearLayout slotsBar;
    private TextView startButton, compare;
    /** 顶栏的主题切换键（图标表示当前是亮色还是暗色）。 */
    private ImageView themeButton;
    /** 顶栏的文件夹排布切换键（图标）。 */
    private ImageView layoutToggleButton;

    // ---- 播放页
    private FrameLayout playView;
    private FrameLayout grid;
    private WallDividers dividers;
    private TextView resumeWall;
    private long lastWallSave;
    private final Runnable delayedWallSave = this::saveWall;

    private void scheduleWallSave() {
        ui.removeCallbacks(delayedWallSave);
        if (playing && playbackForeground) ui.postDelayed(delayedWallSave, 900);
    }
    private int[] displayOrder = new int[0];
    // 普通宫格与横排使用自然顺序，置顶和复合布局共享另一套顺序。
    private int[] flatOrder = new int[0];
    private boolean manualTopOrder;
    private Cell dragSource, dragTarget;
    private Object dragToken;
    private HorizontalScrollView slotScroller;
    private int prepareRequest;
    private int windowRequest;
    private boolean windowProbePending;
    private LinearLayout topBar;
    private Cell[] cells = new Cell[0];
    private TextView autoButton;
    private ImageView audioButton;
    private ImageView layoutButton;
    /** 播放页顶栏的「播放/暂停」全局键（图标随在播状态变）。 */
    private ImageView playPauseAllButton;
    /** 上一次的"有没有在播"，用来避免每 400ms 无脑换图标。 */
    private boolean lastAnyPlaying = true;

    // ---- 单视频专属：手势 + A-B 循环 + 字幕
    //
    // 这些只在"屏幕上只有一路视频"时启用（只选了 1 个，或把某一路放大到全屏）。
    // 多路时沿用原来的交互 —— 四宫格里做全屏手势既没地方滑，也容易误触。

    /** A-B 循环的两个点（毫秒）。abA < 0 表示没设。 */
    private long abA = -1;
    private long abB = -1;
    /** 字幕：已解析出的条目。下标一一对应。 */
    private final List<long[]> subCues = new ArrayList<>();
    private final List<String> subTexts = new ArrayList<>();
    private boolean subOn;
    /** 字幕文件的原始字节。留着它，改编码时才能直接重解码而不用再读一遍文件。 */
    private byte[] subRaw;
    /** 字幕来源的简短说明（显示在弹窗里）。 */
    private String subSourceName = "";
    /** 字幕文字层。 */
    private TextView subLabel;
    /** 记住"哪个视频配了哪个字幕文件"，用 ActionOpenDocument 拿到的 URI。 */
    private final Map<Long, String> subUriByVideo = new HashMap<>();

    private ImageView abButton;
    private ImageView subtitleButton;
    /** 单视频时的音轨（语言）选择键。 */
    private ImageView languageButton;
    /** 每格当前选中的音轨下标（全局 track index）。-1 = 没手动选过，用播放器默认。 */
    private int[] selectedAudioTrack = new int[0];
    private AudioManager audioManager;

    // ---- 语音识别（实时字幕）。只在单视频时用。
    private AsrWorker asrWorker;
    /** 识别出来的字幕，按时间累积。所有写操作都在 UI 线程（见 newAsrListener）。 */
    private final List<AsrWorker.Cue> asrCues = new ArrayList<>();
    /** 正在用识别结果的那一格是哪个视频；换了视频就重起。 */
    private long asrForVideoId = -1;
    private String asrStatus = "";
    /** 改写 nameLabel 前存下的原文，停识别时还原。 */
    private String asrSavedLabel;

    /** 手势提示浮层（调亮度/音量时中间弹一下）。 */
    private TextView gestureHud;
    private float gStartValue;
    private float gStartXb;
    private boolean playing;
    private boolean playbackForeground;
    private int focused;
    private boolean controlsVisible = true;
    /** 本次播放实际用到的格子数，「弹性铺满」按它决定排布。 */
    private int assignedCount;
    /** 上次应用的排布指纹（模式/数量/屏幕宽高/是否铺满），避免无谓重排。 */
    private String appliedLayoutSig = "";
    /** 当前列数。1×4 时每格太窄放不下逐格控制条，只给选中格显示。 */
    private int appliedCols = 2;
    /** 当前行数。用来判断哪些格子在最下排（最下排的控件要抬离系统手势区）。 */
    private int appliedRows = 2;
    /**
     * 正在"放大为全屏"的那一格；-1 表示没有。
     * 放大时该格独占整个容器，其余格子隐藏并**暂停**（不是释放）。
     */
    private int zoomed = -1;
    /** 放大前哪些格在播，用于还原时把它们接着放回去。 */
    private boolean[] wasPlayingBeforeZoom = new boolean[0];
    /** 「降到 2 路」的建议每次播放最多弹一次。 */
    private boolean degradeSuggested;
    /** 进播放页的操作提示每次启动只提示一次，别每次播放都烦人。 */
    private boolean hintShown;

    private Runnable ticker;
    private Runnable autoHide;

    // ------------------------------------------------------------------ 模型

    private boolean policyResumed, planning;
    private int planEpoch;

    private class Cell {
        final WallPolicy policy = new WallPolicy();
        final WallAudioController channel = new WallAudioController();
        FrameLayout root;
        // 显示槽位可变，播放器身份与 Cell 对象绑定。
        int slot = -1;
        WallVideoView vv;
        /** 铺在视频纹理之上的透明手势层。 */
        View tapCatcher;
        PlayerGestureController gestures;
        TextView gestureTip;
        MediaPlayer boostOwner;
        MediaPlayer pendingSpeedOwner;
        float previousSpeed = 1f;
        MediaPlayer mp;
        SeekBar sb;
        TextView placeholder;
        TextView error;
        TextView stateIcon;
        TextView badge, policyTag;
        TextView nameLabel;
        LinearLayout ctrlStrip;
        LinearLayout bottomOverlay;
        /** 逐格控制条的播放/暂停键（图标）。 */
        ImageView toggleButton;
        /** 上一帧这个键画的是不是"暂停"图标，避免每 400ms 无脑重设。 */
        boolean toggleShowsPause;
        /** 「全屏 / 还原」键（图标）。 */
        ImageView zoomButton;
        boolean userSeeking;
        boolean highlighted;
        boolean secondary;
        boolean leftEdge;
        boolean rightEdge;
        boolean bottomEdge;
        int controlSizeMode = -1;
        boolean zoomIconActive;
        int lastSeekSecond = -1;
        /** 这一格已被作废（reset 过或已解码失败）。迟到的 onPrepared 一律不再当作有效事件。 */
        boolean stale;
        String name = "";
        /** 媒体库里的 id 与原始文件名 —— 字幕要靠它们找"同名 .srt"。 */
        long videoId = -1;
        String displayName = "";
        MediaItem current;
        boolean resumeAfterSwipe;
        WallSession.Row restored;
        boolean shuffleLocked, randomStart, preservePause;

        void reset() {
            channel.detach();
            if (gestures != null) gestures.cancel();
            // 先使旧回调失效，再停止并释放本格的播放器。
            stale = true;
            pendingSpeedOwner = null;
            boostOwner = null;
            try {
                vv.pause();
            } catch (Throwable ignored) {
            }
            try {
                vv.stopPlayback();
            } catch (Throwable ignored) {
            }
            mp = null;
            name = "";
            sb.setProgress(0);
            sb.setMax(0);
            error.setVisibility(View.GONE);
            stateIcon.setVisibility(View.GONE);
            placeholder.setVisibility(View.VISIBLE);
            nameLabel.setText("");
            highlighted = false;
            userSeeking = false;
            lastSeekSecond = -1;
            root.setBackgroundColor(Color.BLACK);
            root.setForeground(null);
            badge.setTextColor(PlayerUi.FOCUS);
        }
    }

    // ------------------------------------------------------------- 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FinishUi.applyTheme(this);
        dp = getResources().getDisplayMetrics().density;
        prefs = new Prefs(this);
        covers=new CoverArt(this,this::artworkChanged);
        coverVersion=CoverArt.version(this);
        lastHidden=prefs.excludedFolders();
        applyPalette();
        // 启动就把识别模型目录建出来。放在 Android/media 下，文件管理器能直接读写，
        // 用户下完 .bin 丢进去即可 —— 但目录得先存在，否则用户找不到该往哪儿放。
        AsrModels.rootDir(this);
        buildRoot();

        if (!prefs.onboarded()) {
            // 首次启动：先讲清楚这个应用是干什么的、要什么权限，再让用户自己点授权
            showIntro();
        } else if (!hasMediaPermission()) {
            requestPermissions(new String[]{mediaPermission()}, REQ_PERM);
        } else {
            loadLibrary();
        }
    }

    /** 界面用色都在这里一次性从主题取出来。主题变了必须重建 Activity —— 已画好的 View 不会自己变色。 */
    private void applyPalette() {
        Palette p = Palette.of(this);
        BG = p.bg;
        CARD = p.card;
        STROKE = p.stroke;
        ACCENT = p.accent;
        ON_ACCENT = p.onAccent;
        WARN = p.warn;
        MUTED = p.textSecondary;
        SECTION_ACCENT = p.section;
        TEXT_PRIMARY = p.textPrimary;
        CHIP = p.chip;
        CHIP_ON = p.chipOn;
        TEXT3 = p.textTertiary;
        themeModeAtCreate = prefs.themeMode();
        finishAtCreate=prefs.materialStyle();
        nightAtCreate = isNightNow();
    }

    /** 系统当前是不是深色。 */
    private boolean isNightNow() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private boolean hasMediaPermission() {
        return checkSelfPermission(mediaPermission()) == PackageManager.PERMISSION_GRANTED;
    }
    private String mediaPermission() {
        return Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    @Override
    protected void onResume() {
        super.onResume();
        playbackForeground = true;
        policyResumed = true;
        // 用户可能刚在设置里改了明暗。manifest 里为了不打断播放而声明了 uiMode，
        // 系统不会自动重建 Activity —— 这里自己比对、自己重建一次。
        //
        // 顺带接住"系统自己切到深色"：那种情况同样不会重建，所以回到前台时补一次。
        // 但**正在播放时不动** —— 那条 uiMode 声明本来就是为了别把视频打断。
        boolean themePrefChanged = prefs.themeMode() != themeModeAtCreate || prefs.materialStyle()!=finishAtCreate;
        boolean systemThemeChanged = !playing && isNightNow() != nightAtCreate;
        if (themePrefChanged || systemThemeChanged) {
            recreate();
            return;
        }
        // 设置页里的「查看使用指引」把介绍页重新叫出来
        if (prefs.introRequested()) {
            prefs.setIntroRequested(false);
            showIntro();
            return;
        }
        // 用户可能刚从系统设置里把权限打开，回来时补上
        if (introShowing && hasMediaPermission()) {
            finishIntro();
            return;
        }
        // 设置页可能改过排布/音频/显隐，回来统一重放一遍
        if (playing) {
            applyLayoutMode(false);
            applyAudio();
            applyKeepScreenOn();
            updateCellChrome();
        }
        syncQuickButtons();
        syncTopButtons();
        if(coverVersion!=CoverArt.version(this))invalidateArtwork();
        if (loading || playing) return;
        sortFolders();
        sortVideosInFolders();
        refreshPickUi();
    }

    /**
     * 横竖屏变化：Activity 不重建（manifest 里声明了 configChanges），
     * 排布模式也不跟着变 —— 但平台尺寸变了，必须让 insets 用新方向重新量一次。
     */
    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        cancelPlayerGestures();
        insetTop = 0;
        insetBottom = 0;
        insetLeft = 0;
        insetRight = 0;
        root.requestApplyInsets();
        if (playing) {
            applyImmersive(true);
            // 「弹性铺满」时 2 路是按屏幕宽高决定左右还是上下的，旋转后必须重排一次；
            // 手动模式不受影响（指纹里的 wide 变了但 fill=false，实际 spec 相同）。
            applyLayoutMode(true);
            showControls();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (introShowing) {
                finishIntro();
            } else {
                prefs.setOnboarded(true);
                loadLibrary();
            }
        } else if (introShowing) {
            // 别只弹个 toast 就完事 —— 介绍页要把"怎么补救"写清楚
            updateIntroPermissionState();
        } else {
            toast("没有媒体读取权限，无法列出视频");
        }
    }

    /**
     * 选完字幕文件。
     *
     * 这里**故意不 takePersistableUriPermission** —— 字幕只在本次播放里用，
     * 用完即弃；持久授权会一直占着那个文件的读权限，没必要。
     */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_SRT || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        if (!loadSrt(uri)) return;
        subSourceName = "手动选择";
        int idx = gestureCell();
        if (idx >= 0 && idx < cells.length && cells[idx] != null) {
            subUriByVideo.put(cells[idx].videoId, uri.toString());
        }
        showControls();
    }

    private void cancelPlayerGestures() {
        clearWindowDrag();
        for (Cell c : cells) {
            if (c != null && c.gestures != null) c.gestures.cancel();
        }
    }

    @Override
    protected void onPause() {
        cancelScan();
        policyResumed = false;
        invalidatePlan();
        cancelPlayerGestures();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && cells != null) invalidatePlan();
        if (!hasFocus && cells != null) {
            cancelPlayerGestures();
            if (dividers != null && dividers.dragging()) {
                dividers.cancelDrag();
                if (playing) applyLayoutMode(true, true);
            }
        }
    }

    @Override
    protected void onStop() {
        ++prepareRequest;
        for (Cell c : cells) if (c != null) c.policy.ended = c.policy.waitingAtEnd = false;
        saveWall();
        playbackForeground = false;
        for (Cell c : cells) {
            if (c != null && c.mp == null) {
                c.preservePause = true;
                c.resumeAfterSwipe = false;
            }
        }
        ++windowRequest;
        windowProbePending = false;
        cancelZoomWork();
        java.util.Arrays.fill(wasPlayingBeforeZoom, false);
        cancelPlayerGestures();
        super.onStop();
        // 不再用 if (playing) 兜着 —— 只要还有活着的播放器就压住，
        // 免得"已经退出播放页但某个播放器没被清干净"时继续在后台出声。
        for (Cell c : cells) {
            if (mpIsPlaying(c)) mpPause(c);
        }
        savePositions();                 // 切出去时把进度记下，回来能续播
    }

    /**
     * 记下每一路当前播放到哪，供「继续播放」下次接着放。
     *
     * 写入与读取（assign 的 onPrepared）共用同一套判据：
     *   · 位置 < 2 秒 —— 没什么可续的，删掉记录，下次从头
     *   · 位置 > 时长 − 3 秒 —— 视作已看完，删掉记录，下次从头
     * 显式 remove 而不是跳过，避免旧记录一直躺在偏好里让用户困惑。
     */
    private void saveWall() {
        ui.removeCallbacks(delayedWallSave);
        if(!playing||!playbackForeground)return;
        lastWallSave=android.os.SystemClock.elapsedRealtime();
        if(!prefs.rememberPick()){WallSession.clear(this);return;}
        WallSession wall=captureWall();if(wall!=null)wall.save(this);
    }
    private WallSession captureWall() {
        if (!playing || !playbackForeground || assignedCount<1 || cells.length<assignedCount) return null;
        WallSession wall=new WallSession();
        wall.layout=prefs.layoutMode();
        wall.audio=prefs.audioMode();
        wall.fill=prefs.fillScreen();
        wall.focus=focused;
        wall.shuffle=shuffleMode;
        wall.random=shufflePosition;
        wall.manual=manualTopOrder;
        wall.flat=flatOrder;
        wall.top=displayOrder;
        for (int i=0;i<assignedCount;i++) {
            Cell c=cells[i];
            if (c.current==null) return null;
            if (c.restored!=null) {
                c.restored.locked=c.shuffleLocked;
                c.restored.policy=c.policy.mode;
                c.restored.sourceOverride=c.policy.sourceOverride;
                c.restored.positionOverride=c.policy.positionOverride;
                c.restored.interval=c.policy.seconds;
                c.restored.level=c.channel.level;
                c.restored.audible=c.channel.audible;
                wall.rows.add(c.restored);
                continue;
            }
            boolean running=mpIsPlaying(c) || (i!=zoomed && wasPlayingBeforeZoom[i]);
            if (c.mp==null && !c.stale)
                running=!c.preservePause && (c.resumeAfterSwipe || prefs.autoPlay());
            WallSession.Row row = new WallSession.Row(c.current,mpPosition(c),running,c.shuffleLocked,c.vv);
            row.level = c.channel.level;
            row.audible = c.channel.audible;
            row.policy = c.policy.mode;
            row.sourceOverride = c.policy.sourceOverride;
            row.positionOverride = c.policy.positionOverride;
            row.interval = c.policy.seconds;
            wall.rows.add(row);
        }
        return wall;
    }

    private void updateResumeWall() {
        if (resumeWall==null) return;
        if (!prefs.rememberPick()) WallSession.clear(this);
        WallSession wall=WallSession.load(this,EXPERIMENT_LIMIT);
        resumeWall.setVisibility(wall==null || loading ? View.GONE : View.VISIBLE);
        if (wall!=null) resumeWall.setText("▶  恢复上次视频墙 · "+wall.rows.size()+" 路");
    }

    private void restoreWall() {
        if (playing || loading || !prefs.rememberPick()) return;
        restoreSaved(WallSession.load(this,EXPERIMENT_LIMIT),false);
    }
    private void restoreSaved(WallSession wall,boolean named){
        if (wall==null||playing||loading) return;
        int request=++prepareRequest;
        Map<Long,String> hidden=Prefs.parseFolders(prefs.excludedFolders());
        Map<Long,MediaItem> available=new HashMap<>();
        for (MediaItem item:allItems)
            if (!hidden.containsKey(item.bucketId)) available.put(item.id,item);
        pool.execute(() -> {
            List<Integer> kept=new ArrayList<>();
            List<MediaItem> sources=new ArrayList<>();
            for (int i=0;i<wall.rows.size();i++) {
                WallSession.Row row=wall.rows.get(i);
                MediaItem item=available.get(row.id);
                if (item==null || !row.matches(item)) continue;
                try (ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(item.uri(),"r")) {
                    if (fd==null) continue;
                } catch (IOException | RuntimeException ignored) { continue; }
                kept.add(i);
                sources.add(item);
            }
            ui.post(() -> {
                if (request!=prepareRequest || playing || !playbackForeground || isFinishing()
                        || isDestroyed() || (!named&&!prefs.rememberPick())) return;
                if (kept.isEmpty()) { toast("视频已隐藏、移动或不可读，请检查文件和权限"); return; }
                Runnable resume=() -> {
                    if (request==prepareRequest && !playing && playbackForeground && !isFinishing()
                            && !isDestroyed() && (named||prefs.rememberPick())) openWall(sources,wall,kept);
                };
                if (kept.size()==wall.rows.size()) resume.run();
                else new MaterialAlertDialogBuilder(this).setTitle("部分视频不可用")
                        .setMessage("可读取 "+kept.size()+" / "+wall.rows.size()+" 路。恢复后将按剩余视频重新排布。")
                        .setPositiveButton("恢复其余视频",(d,w) -> resume.run())
                        .setNegativeButton("取消",null).show();
            });
        });
    }

    private void savePositions() {
        if (prefs.startMode() != Prefs.START_RESUME) return;
        LinkedHashMap<Long, Long> map = Prefs.parseNumbers(prefs.resumePositions());
        for (int i = 0; i < cells.length && i < assignedCount; i++) {
            Cell c = cells[i];
            if (c == null || c.mp == null) continue;
            long id = c.videoId;
            int pos = mpPosition(c);
            int dur = mpDuration(c);
            if (pos < 2000 || (dur > 0 && pos > dur - 3000)) {
                map.remove(id);
                continue;
            }
            map.put(id, (long) pos);
        }
        prefs.setResumePositions(Prefs.formatNumbers(map));
    }

    @Override
    protected void onDestroy() {
        playbackForeground = false;
        cancelZoomWork();
        cancelPlayerGestures();
        if (ticker != null) ui.removeCallbacks(ticker);
        if (autoHide != null) ui.removeCallbacks(autoHide);
        ui.removeCallbacksAndMessages(null);
        for (Cell c : cells) {
            if (c != null) {
                try {
                    c.channel.detach();
                    c.vv.stopPlayback();
                } catch (Throwable ignored) {
                }
            }
        }
        cancelScan();borderWorker.shutdownNow();
        if(covers!=null)covers.close();
        thumbCache.evictAll();
        pool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (playing) {
            exitPlayMode();
            return;
        }
        if(filter!=null&&!introShowing){clearFilter();return;}
        if (openedFolder != null) {
            showFolders();
            return;
        }
        super.onBackPressed();
    }

    // -------------------------------------------------------------- 窗口骨架

    private void buildRoot() {
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        // targetSdk 35+ 强制 edge-to-edge，必须自己消费 insets，
        // 否则顶栏会被状态栏压住。
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int t;
            int b;
            int l;
            int r;
            int g = 0;
            int gl = 0;
            int gr = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                t = bars.top;
                b = bars.bottom;
                l = bars.left;
                r = bars.right;
                Insets ges = insets.getInsets(WindowInsets.Type.systemGestures());
                g = ges.bottom;
                gl = ges.left;
                gr = ges.right;
            } else {
                t = legacyTop(insets);
                b = legacyBottom(insets);
                l = legacyLeft(insets);
                r = legacyRight(insets);
                if (Build.VERSION.SDK_INT >= 29) {
                    g = legacyGestureBottom(insets);
                    gl = legacyGestureLeft(insets);
                    gr = legacyGestureRight(insets);
                }
            }
            if (t > insetTop || b > insetBottom || l > insetLeft || r > insetRight
                    || g > insetGestureBottom || gl > insetGestureLeft || gr > insetGestureRight) {
                insetTop = Math.max(insetTop, t);
                insetBottom = Math.max(insetBottom, b);
                insetLeft = Math.max(insetLeft, l);
                insetRight = Math.max(insetRight, r);
                insetGestureBottom = Math.max(insetGestureBottom, g);
                insetGestureLeft = Math.max(insetGestureLeft, gl);
                insetGestureRight = Math.max(insetGestureRight, gr);
                applyInsetPadding();
            }
            return insets;
        });

        pickView = buildPickView();
        root.addView(pickView, new FrameLayout.LayoutParams(-1, -1));

        introView = buildIntroView();
        introView.setVisibility(View.GONE);
        root.addView(introView, new FrameLayout.LayoutParams(-1, -1));

        playView = buildPlayView();
        playView.setVisibility(View.GONE);
        root.addView(playView, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        root.requestApplyInsets();
    }

    @SuppressWarnings("deprecation")
    private int legacyTop(WindowInsets i) {
        return i.getSystemWindowInsetTop();
    }

    @SuppressWarnings("deprecation")
    private int legacyBottom(WindowInsets i) {
        return i.getSystemWindowInsetBottom();
    }

    @SuppressWarnings("deprecation")
    private int legacyLeft(WindowInsets i) {
        return i.getSystemWindowInsetLeft();
    }

    @SuppressWarnings("deprecation")
    private int legacyRight(WindowInsets i) {
        return i.getSystemWindowInsetRight();
    }

    @SuppressWarnings("deprecation")
    private int legacyGestureBottom(WindowInsets i) {
        return i.getSystemGestureInsets().bottom;
    }

    @SuppressWarnings("deprecation")
    private int legacyGestureLeft(WindowInsets i) {
        return i.getSystemGestureInsets().left;
    }

    @SuppressWarnings("deprecation")
    private int legacyGestureRight(WindowInsets i) {
        return i.getSystemGestureInsets().right;
    }

    private void applyInsetPadding() {
        if (pickView != null) {
            pickView.setPadding(insetLeft, insetTop, insetRight, 0);
        }
        if (pickBottomBar != null) {
            pickBottomBar.setPadding(d(16), d(10), d(16), insetBottom + d(12));
        }
        if (topBar != null) {
            topBar.setPadding(insetLeft + d(12), insetTop + d(8), insetRight + d(12), d(8));
        }
        applyCellChromeInsets();
    }

    /**
     * 把格内控件从屏幕边缘让开。
     *
     * **控件区本身只做垂直让位，不做左右内缩** —— 一内缩它就比视频窄，
     * 看着像整体错位（这正是上一版被说"不对劲"的原因）。
     * 左右只收**进度条**：它横跨整格宽度，最外两列的轨道末端正压在左右两条
     * 返回手势带上（实测该机 systemGestures 是左右各 120px 的整条边），
     * 拖到边上会把系统手势触发出来。按钮是点击不是拖动，不需要躲。
     */
    private void applyCellChromeInsets() {
        if (cells.length == 0 || cells[0] == null) return;
        int lift = insetGestureBottom + d(20);

        for (int i = 0; i < cells.length; i++) {
            Cell c = cells[i];
            if (c == null || c.bottomOverlay == null) continue;

            boolean leftEdge = c.leftEdge;
            boolean rightEdge = c.rightEdge;
            boolean bottomRow = c.bottomEdge;

            int wantBottom = bottomRow ? lift : d(6);
            if (c.bottomOverlay.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp =
                        (FrameLayout.LayoutParams) c.bottomOverlay.getLayoutParams();
                if (lp.bottomMargin != wantBottom) {
                    lp.bottomMargin = wantBottom;
                    c.bottomOverlay.setLayoutParams(lp);
                }
            }

            if (c.sb.getLayoutParams() instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams sp =
                        (ViewGroup.MarginLayoutParams) c.sb.getLayoutParams();
                // 两列共用同一安全距离，扣除 SeekBar 本身已有的轨道留白。
                int gesture = (leftEdge || rightEdge)
                        ? Math.max(insetGestureLeft, insetGestureRight) : 0;
                int padding = Math.min(c.sb.getPaddingLeft(), c.sb.getPaddingRight());
                int sl = d(4) + Math.max(0, gesture - padding);
                int width = c.root.getWidth();
                // 极窄的多列布局也要留出可拖动的轨道。
                if (width > 0) sl = Math.min(sl, Math.max(0, (width - d(48)) / 2 - padding));
                int sr = sl;
                if (sp.leftMargin != sl || sp.rightMargin != sr) {
                    sp.leftMargin = sl;
                    sp.rightMargin = sr;
                    c.sb.setLayoutParams(sp);
                }
            }
        }
    }

    /** 播放页沉浸式：隐藏系统栏，让排布真正铺满。 */
    private void applyImmersive(boolean on) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (on) {
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        } else {
            setLegacyImmersive(on);
        }
    }

    @SuppressWarnings("deprecation")
    private void setLegacyImmersive(boolean on) {
        View dv = getWindow().getDecorView();
        if (on) {
            dv.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        } else {
            dv.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void applyKeepScreenOn() {
        if (playing && prefs.keepScreenOn()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    // ------------------------------------------------------------ 启动介绍页

    /**
     * 首次启动的介绍页：讲清楚这东西干什么、怎么用、要什么权限。
     *
     * 权限不在这里自动弹 —— 先把「为什么需要」讲明白，再让用户自己点授权。
     * 上来就弹系统权限框、用户不知道要给什么的时候，拒绝率最高，
     * 拒了之后又没有补救指引，就卡死在空列表上。
     */
    private View buildIntroView() {
        ScrollView sv = new ScrollView(this);
        FinishUi.backdrop(sv,BG);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(d(22), d(34), d(22), d(28));
        sv.addView(col);

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setLayoutParams(new LinearLayout.LayoutParams(d(88), d(88)));
        col.addView(icon);

        TextView title = new TextView(this);
        title.setText("视频墙");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(24);
        title.getPaint().setFakeBoldText(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-2, -2);
        tLp.setMargins(0, d(14), 0, 0);
        title.setLayoutParams(tLp);
        col.addView(title);

        TextView sub = new TextView(this);
        sub.setText("动态布局 · 多路视频同时播放");
        sub.setTextColor(MUTED);
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-2, -2);
        sLp.setMargins(0, d(6), 0, 0);
        sub.setLayoutParams(sLp);
        col.addView(sub);

        // ---- 指引卡片
        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        guide.setPadding(d(14), d(14), d(14), d(14));
        card(guide);
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(-1, -2);
        gLp.setMargins(0, d(26), 0, 0);
        guide.setLayoutParams(gLp);

        guide.addView(introSection("怎么用"));
        guide.addView(guideRow("1", "挑视频", "按文件夹找，最多勾 4 个；底部槽位可移除"));
        guide.addView(guideRow("2", "开始播放", "铺满全屏，可选 2×2 网格或一字排开"));
        guide.addView(guideRow("3", "点画面唤出菜单", "顶栏只有 5 个键，静置几秒自动收起"));
        guide.addView(guideRow("4", "每格独立控制", "暂停 / 快进 / 重播 / 拖动进度互不影响"));
        col.addView(guide);

        // ---- 权限卡片
        LinearLayout perm = new LinearLayout(this);
        perm.setOrientation(LinearLayout.VERTICAL);
        perm.setPadding(d(14), d(14), d(14), d(14));
        card(perm);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, -2);
        pLp.setMargins(0, d(14), 0, 0);
        perm.setLayoutParams(pLp);

        perm.addView(introSection("关于权限"));
        perm.addView(introBody("需要「" + permLabel() + "」权限才能列出本机视频。\n\n"
                + "· 本地视频播放和封面提取均在本机完成，不上传视频\n"
                + "· 可选联网功能：TMDB 搜索提交确认的片名，在线翻译提交字幕文本\n"
                + "· 不授权也能安装，但列表会是空的（什么都播不了）"));
        col.addView(perm);

        introStatus = new TextView(this);
        introStatus.setTextColor(WARN);
        introStatus.setTextSize(12);
        introStatus.setLineSpacing(0, 1.15f);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(-1, -2);
        stLp.setMargins(0, d(16), 0, 0);
        introStatus.setLayoutParams(stLp);
        introStatus.setVisibility(View.GONE);
        col.addView(introStatus);

        introPrimary = new TextView(this);
        introPrimary.setText("开始使用");
        introPrimary.setTextColor(Color.WHITE);
        introPrimary.setTextSize(16);
        introPrimary.setGravity(Gravity.CENTER);
        introPrimary.setPadding(0, d(15), 0, d(15));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.setMargins(0, d(20), 0, 0);
        introPrimary.setLayoutParams(bLp);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ACCENT);
        bg.setCornerRadius(12 * dp);
        introPrimary.setBackground(FinishUi.styled()?WallUi.ripple(this,ACCENT,14,Color.WHITE):bg);
        introPrimary.setOnClickListener(v -> onIntroPrimary());
        col.addView(introPrimary);

        TextView recheck = new TextView(this);
        recheck.setText("已经授权了？点这里再检查一次");
        recheck.setTextColor(MUTED);
        recheck.setTextSize(12);
        recheck.setGravity(Gravity.CENTER);
        recheck.setPadding(d(8), d(16), d(8), d(8));
        recheck.setOnClickListener(v -> {
            if (hasMediaPermission()) finishIntro();
            else toast("还没拿到权限");
        });
        col.addView(recheck);

        // 返回 sv，不是 col。
        // col 已经被 sv.addView(col) 收编成子 View 了，它已经有父容器；
        // 再拿它去 root.addView() 会直接抛
        //   IllegalStateException: The specified child already has a parent.
        // 而且是在 buildRoot() 里、Activity 还没显示出来就崩 —— 打开即闪退。
        return sv;
    }

    private String permLabel() {
        return Build.VERSION.SDK_INT >= 33 ? "照片和视频" : "存储";
    }

    private TextView introSection(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(SECTION_ACCENT);
        t.setTextSize(12);
        t.getPaint().setFakeBoldText(true);
        t.setPadding(d(2), 0, d(2), d(4));
        return t;
    }

    private TextView introBody(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(MUTED);
        t.setTextSize(12);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(d(2), 0, d(2), 0);
        return t;
    }

    private View guideRow(String index, String title, String desc) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.TOP);
        r.setPadding(0, d(9), 0, d(9));

        TextView num = new TextView(this);
        num.setText(index);
        num.setTextColor(Color.WHITE);
        num.setTextSize(11);
        num.setGravity(Gravity.CENTER);
        GradientDrawable nb = new GradientDrawable();
        nb.setColor(ACCENT);
        nb.setShape(GradientDrawable.OVAL);
        num.setBackground(nb);
        r.addView(num, new LinearLayout.LayoutParams(d(21), d(21)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(11), 0, 0, 0);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(14);
        TextView s = new TextView(this);
        s.setText(desc);
        s.setTextColor(MUTED);
        s.setTextSize(11);
        s.setPadding(0, d(3), 0, 0);
        col.addView(t);
        col.addView(s);
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        return r;
    }

    private void showIntro() {
        introShowing = true;
        pickView.setVisibility(View.GONE);
        playView.setVisibility(View.GONE);
        introView.setVisibility(View.VISIBLE);
        updateIntroPermissionState();
    }

    private void onIntroPrimary() {
        if (hasMediaPermission()) {
            finishIntro();
            return;
        }
        if (!permAskedOnce || shouldShowRequestPermissionRationale(mediaPermission())) {
            permAskedOnce = true;
            requestPermissions(new String[]{mediaPermission()}, REQ_PERM);
        } else {
            openAppSettings();
        }
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            toast("打开「权限」，允许「" + permLabel() + "」后再回来");
        } catch (Throwable t) {
            toast("请到 系统设置 → 应用 → 视频墙 → 权限 里打开");
        }
    }

    private void updateIntroPermissionState() {
        if (introStatus == null || introPrimary == null) return;
        if (hasMediaPermission()) {
            introStatus.setVisibility(View.GONE);
            introPrimary.setText("开始使用");
            return;
        }
        boolean canAsk = !permAskedOnce || shouldShowRequestPermissionRationale(mediaPermission());
        if (canAsk) {
            introStatus.setVisibility(View.GONE);
            introPrimary.setText("授予" + permLabel() + "权限");
        } else {
            introStatus.setText("权限被拒绝了。点下面的按钮去系统设置里打开，回来会自动继续；"
                    + "也可以点最下面那行再检查一次。");
            introStatus.setVisibility(View.VISIBLE);
            introPrimary.setText("去系统设置授权");
        }
    }

    private void finishIntro() {
        introShowing = false;
        prefs.setOnboarded(true);
        introView.setVisibility(View.GONE);
        pickView.setVisibility(View.VISIBLE);
        loadLibrary();
    }

    // ------------------------------------------------------------ 选择页顶栏

    /**
     * 主题切换：亮色 → 暗色 → 跟随系统 → 亮色。
     *
     * 三档都保留（和设置页一致），只是把最常用的搬到手边。
     * 改完必须自己重建 Activity —— manifest 里为了不打断播放声明了 uiMode，
     * 系统不会自动重建。
     */
    private void toggleTheme() {
        if(FinishUi.styled()){
            startActivity(new Intent(this,SettingsActivity.class).putExtra("settingsPage",7));
            return;
        }
        int next;
        switch (prefs.themeMode()) {
            case Prefs.THEME_LIGHT:
                next = Prefs.THEME_DARK;
                break;
            case Prefs.THEME_DARK:
                next = Prefs.THEME_SYSTEM;
                break;
            default:
                next = Prefs.THEME_LIGHT;
                break;
        }
        prefs.setThemeMode(next);
        AppCompatDelegate.setDefaultNightMode(App.nightModeOf(next));
        // 延到下一轮再重建：在点击回调里直接 recreate 会踩到"视图正在派发事件"的状态
        ui.post(this::recreate);
    }

    /** 文件夹排布：单列列表 ⇄ 两列网格。 */
    private void toggleFolderGrid() {
        prefs.setFolderGrid(!prefs.folderGrid());
        syncTopButtons();
        refreshPickUi();
    }

    // ------------------------------------------------- 浏览设置弹窗（排布 + 排序）

    /** 弹窗里的一行选择回调。 */
    private interface OnPick {
        void on(int index);
    }

    /**
     * 「浏览设置」弹窗：排布 + 文件夹排序 + 视频排序。
     *
     * 词汇和选项划分参考 NextPlayer 的 QuickSettingsDialog：
     * 排序顺序不写"升序/降序"，而是按排序依据显示 A-Z / Z-A、最短优先 / 最长优先……
     * —— 对用户来说"最少优先"比"升序"好懂得多。
     */
    private void showBrowseDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(4), d(20), d(4));

        fillBrowseDialog(box);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box, new ScrollView.LayoutParams(-1, -2));
        new MaterialAlertDialogBuilder(this)
                .setTitle("浏览设置")
                .setView(scroll)
                .setPositiveButton("完成", null)
                .show();
    }

    /**
     * 建一次弹窗内容。之后每次选择只让 [chipRow] 原地刷新，
     * 不再整体重建 —— 详见 [chipRow] 的说明。
     */
    private void fillBrowseDialog(LinearLayout box) {
        box.addView(browseSection("浏览模式"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"文件夹", "树形目录", "视频"};
            }

            @Override
            public int selected() {
                return prefs.browseMode();
            }
        }, i -> {
            filter=null;
            pageStart=0;
            prefs.setBrowseMode(i);
            // 换模式时把"当前文件夹"归零，否则从文件夹切到视频再切回来会停在上次那个文件夹里
            openedFolder = null;
            breadcrumb.setVisibility(View.GONE);
            refreshPickUi();
        }));

        box.addView(browseSection("排布"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"单列列表", "两列网格"};
            }

            @Override
            public int selected() {
                return prefs.folderGrid() ? 1 : 0;
            }
        }, i -> {
            prefs.setFolderGrid(i == 1);
            syncTopButtons();
            refreshPickUi();
        }));

        box.addView(browseSection("文件夹排序"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"名称", "数量"};
            }

            @Override
            public int selected() {
                return prefs.folderSort() == Prefs.FOLDER_BY_NAME ? 0 : 1;
            }
        }, i -> {
            prefs.setFolderSort(i == 0 ? Prefs.FOLDER_BY_NAME : Prefs.FOLDER_BY_COUNT);
            resortAndRefresh();
        }));
        // 顺序键的文字会随排序依据变（A→Z / 最多优先），所以文字也得走 RowState
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{folderOrderLabel()};
            }

            @Override
            public int selected() {
                return 0;
            }
        }, i -> {
            prefs.setFolderSortAsc(!prefs.folderSortAsc());
            resortAndRefresh();
        }));

        box.addView(browseSection("视频排序"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"名称", "时长", "大小", "日期"};
            }

            @Override
            public int selected() {
                return videoSortIndex();
            }
        }, i -> {
            prefs.setVideoSort(new int[]{Prefs.VIDEO_BY_NAME, Prefs.VIDEO_BY_DURATION,
                    Prefs.VIDEO_BY_SIZE, Prefs.VIDEO_BY_DATE}[i]);
            resortAndRefresh();
        }));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{videoOrderLabel()};
            }

            @Override
            public int selected() {
                return 0;
            }
        }, i -> {
            prefs.setVideoSortAsc(!prefs.videoSortAsc());
            resortAndRefresh();
        }));
    }

    private int videoSortIndex() {
        switch (prefs.videoSort()) {
            case Prefs.VIDEO_BY_NAME:
                return 0;
            case Prefs.VIDEO_BY_DURATION:
                return 1;
            case Prefs.VIDEO_BY_SIZE:
                return 2;
            default:
                return 3;
        }
    }

    private String folderOrderLabel() {
        if (prefs.folderSort() == Prefs.FOLDER_BY_NAME) {
            return prefs.folderSortAsc() ? "A → Z" : "Z → A";
        }
        return prefs.folderSortAsc() ? "最少优先" : "最多优先";
    }

    private String videoOrderLabel() {
        switch (prefs.videoSort()) {
            case Prefs.VIDEO_BY_NAME:
                return prefs.videoSortAsc() ? "A → Z" : "Z → A";
            case Prefs.VIDEO_BY_DURATION:
                return prefs.videoSortAsc() ? "最短优先" : "最长优先";
            case Prefs.VIDEO_BY_SIZE:
                return prefs.videoSortAsc() ? "最小优先" : "最大优先";
            default:
                return prefs.videoSortAsc() ? "最旧优先" : "最新优先";
        }
    }

    /** 排序或顺序变了：重排 + 重画。 */
    private void resortAndRefresh() {
        sortFolders();
        sortVideosInFolders();
        refreshPickUi();
    }

    /**
     * 一行胶囊的「值来源」。
     *
     * 之所以要这个东西：胶囊的选中态和文字都可能随操作变
     * （排序换了依据，"Z → A" 就得变成"最多优先"；字幕换了编码，选中项要跟着走）。
     */
    private interface RowState {
        /** 每项当前该显示的文字。 */
        String[] labels();

        /** 当前选中的下标。 */
        int selected();
    }

    /**
     * 弹窗里的一行可选胶囊。
     *
     * **点完在原地改颜色和文字，不重建视图树。**
     * 原来是每次选择都 box.removeAllViews() 整体重建 —— 普通界面没问题，
     * 但对话框的窗口尺寸是 show() 的时候定下来的，重建之后要靠一次完整 relayout
     * 才反映得出来，实测不稳（表现为"选完没变，关掉重开才看到"）。
     * 原地 setTextColor/setBackground 只触发重绘，不依赖布局流程。
     */
    private View chipRow(RowState state, OnPick onPick) {
        String[] labels = state.labels();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setTextSize(14);
            chip.setMinHeight(d(48));
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(d(14), d(8), d(14), d(8));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.setMargins(0, 0, d(8), d(6));
            chip.setLayoutParams(lp);
            chip.setOnClickListener(v -> {
                onPick.on(idx);
                restyleChips(chips, state);
            });
            chips.add(chip);
            row.addView(chip);
        }
        restyleChips(chips, state);

        // 套一层横向滚动：模型名可能很长（ggml-tiny-q5_1 这种），
        // 直接铺开在手机上会溢出屏幕，右边的选项就点不到了。
        HorizontalScrollView sc = new HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        sc.addView(row);
        return sc;
    }

    /** 按当前状态给这一行的胶囊上色 / 换字。只改属性，不增删 View。 */
    private void restyleChips(List<TextView> chips, RowState state) {
        String[] labels = state.labels();
        int sel = state.selected();
        for (int i = 0; i < chips.size(); i++) {
            TextView chip = chips.get(i);
            if (labels != null && i < labels.length && !labels[i].contentEquals(chip.getText())) {
                chip.setText(labels[i]);
            }
            boolean on = i == sel;
            chip.setTextColor(on ? ACCENT : TEXT_PRIMARY);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(on ? CHIP_ON : CHIP);
            bg.setCornerRadius(50 * dp);
            bg.setStroke(d(on ? 2 : 0), ACCENT);
            chip.setBackground(FinishUi.styled()?FinishUi.panel(this,on?CHIP_ON:CHIP,18,true,on):bg);
        }
    }

    private TextView browseSection(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(MUTED);
        t.setTextSize(12);
        t.setPadding(d(2), d(14), 0, d(6));
        return t;
    }

    /** 一行可选的胶囊。选中的用强调色描边 + 强调色文字。 */
    /** 刷新选择页顶栏两个切换键的图标（都表示"当前是什么"）。 */
    private void syncTopButtons() {
        if (themeButton != null) {
            // 三档三个图标：太阳 / 月亮 / A（Auto，跟随系统）
            int res;
            switch (prefs.themeMode()) {
                case Prefs.THEME_LIGHT:
                    res = R.drawable.ic_light_mode;
                    break;
                case Prefs.THEME_DARK:
                    res = R.drawable.ic_dark_mode;
                    break;
                default:
                    res = R.drawable.ic_theme_auto;
                    break;
            }
            themeButton.setImageResource(res);
        }
        if (layoutToggleButton != null) {
            layoutToggleButton.setImageResource(prefs.folderGrid()
                    ? R.drawable.ic_view_grid : R.drawable.ic_view_list);
        }
    }

    // ------------------------------------------------------------ 选择页 UI

    private LinearLayout buildPickView() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        FinishUi.backdrop(col,BG);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(d(16), d(8), d(8), d(8));

        TextView title = WallUi.title(this, "视频墙", TEXT_PRIMARY);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        // 顶栏三个操作键，全用图标：主题切换、文件夹排布切换、设置。
        // 纯文字按钮在标题旁边显得散，图标紧凑也更容易一眼认出来。
        themeButton = WallUi.icon(this, R.drawable.ic_theme_auto, TEXT_PRIMARY, "切换主题", v -> toggleTheme());
        TextView favoritesButton = new TextView(this);
        favoritesButton.setText("★");
        favoritesButton.setTextSize(25);
        favoritesButton.setTextColor(ACCENT);
        favoritesButton.setGravity(Gravity.CENTER);
        favoritesButton.setContentDescription("我的收藏");
        favoritesButton.setBackground(WallUi.ripple(this, Color.TRANSPARENT, 24, ACCENT));
        favoritesButton.setOnClickListener(v -> showLibraryFavorites());
        top.addView(favoritesButton, new LinearLayout.LayoutParams(d(48), d(48)));
        top.addView(themeButton);

        // 这个键现在开的是「浏览设置」弹窗，里面既有排布也有排序 ——
        // 单独一个"列表/网格"切换键能表达的东西太少，排序只能窝在设置页深处。
        layoutToggleButton = WallUi.icon(this, R.drawable.ic_view_list, TEXT_PRIMARY, "浏览与排序", v -> showBrowseDialog());
        top.addView(layoutToggleButton);

        top.addView(WallUi.icon(this, R.drawable.ic_settings, TEXT_PRIMARY, "设置",
                v -> startActivity(new Intent(this, SettingsActivity.class))));
        if(FinishUi.styled()){
            top.setPadding(d(12),d(6),d(5),d(6));
            title.setSingleLine(true);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            title.setTextSize(22);
            themeButton.setContentDescription("外观与主题");
        }
        FinishUi.toolbar(top,CARD);
        col.addView(top);
        LinearLayout shortcuts=new LinearLayout(this);shortcuts.setPadding(d(12),0,d(12),d(5));
        searchButton=libraryButton("搜索与筛选",v->filterDialog());
        shortcuts.addView(searchButton,new LinearLayout.LayoutParams(0,-2,1));
        shortcuts.addView(libraryButton("我的视频墙",v->{
            if(loading){toast("正在加载媒体库");return;}
            new WallShelf(this).show(w->restoreSaved(w,true));
        }),new LinearLayout.LayoutParams(0,-2,1));
        col.addView(shortcuts);
        resumeWall = new TextView(this);
        resumeWall.setTextSize(16);
        resumeWall.setTextColor(ACCENT);
        resumeWall.setGravity(Gravity.CENTER);
        resumeWall.setMinHeight(d(48));
        resumeWall.setBackground(WallUi.ripple(this, CHIP, 12, ACCENT));
        resumeWall.setVisibility(View.GONE);
        resumeWall.setOnClickListener(v -> restoreWall());
        resumeWall.setOnLongClickListener(v -> {
            new MaterialAlertDialogBuilder(this).setTitle("清除上次视频墙？")
                    .setMessage("不会删除视频、收藏或单片续播记录。")
                    .setPositiveButton("清除", (dialog,which) -> {
                        ++prepareRequest;
                        WallSession.clear(this);
                        updateResumeWall();
                    }).setNegativeButton("取消", null).show();
            return true;
        });
        LinearLayout.LayoutParams resumeLp=new LinearLayout.LayoutParams(-1,-2);
        if(FinishUi.styled())resumeLp.setMargins(d(16),0,d(16),d(8));
        col.addView(resumeWall,resumeLp);

        breadcrumb = new TextView(this);
        breadcrumb.setTextColor(TEXT_PRIMARY);
        breadcrumb.setTextSize(16);
        breadcrumb.setMinHeight(d(48));
        breadcrumb.setGravity(Gravity.CENTER_VERTICAL);
        breadcrumb.setPadding(d(14), d(4), d(14), d(10));
        breadcrumb.setVisibility(View.GONE);
        breadcrumb.setOnClickListener(v -> {if(filter!=null)clearFilter();else showFolders();});
        col.addView(breadcrumb);

        ScrollView sv = new ScrollView(this);
        libraryScroll=sv;
        if(!FinishUi.styled())sv.setBackgroundColor(BG);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setPadding(d(WallUi.PAGE), 0, d(WallUi.PAGE), d(16));
        sv.addView(listContainer);

        // 下拉刷新。媒体库是启动时一次性缓存的 —— 在别的应用里刚拍了视频、
        // 或者刚把文件传进手机，不该非得重启应用才看得到。
        pickRefresh = new SwipeRefreshLayout(this);
        pickRefresh.addView(sv);
        pickRefresh.setColorSchemeColors(ACCENT);
        pickRefresh.setProgressBackgroundColorSchemeColor(CARD);
        pickRefresh.setOnRefreshListener(this::reloadLibrary);
        col.addView(pickRefresh, new LinearLayout.LayoutParams(-1, 0, 1f));

        pickBottomBar = new LinearLayout(this);
        pickBottomBar.setOrientation(LinearLayout.VERTICAL);
        if(FinishUi.styled())pickBottomBar.setBackground(WallUi.surface(this,CARD,0));
        else pickBottomBar.setBackgroundColor(CARD);
        pickBottomBar.setPadding(d(16), d(10), d(16), d(12));

        slotsBar = new LinearLayout(this);
        slotsBar.setOrientation(LinearLayout.HORIZONTAL);
        slotScroller = new HorizontalScrollView(this);
        slotScroller.setHorizontalScrollBarEnabled(false);
        slotsBar.setOnDragListener(this::slotDrag);
        slotScroller.addView(slotsBar, new FrameLayout.LayoutParams(-2, -2));
        pickBottomBar.addView(slotScroller, new LinearLayout.LayoutParams(-1, -2));

        compare = new TextView(this);
        compare.setGravity(Gravity.CENTER);
        compare.setMinHeight(d(48));
        compare.setTextSize(17);
        compare.setTextColor(ACCENT);
        compare.setText("同片多看  ·  多区域 / 时间切片");
        compare.setBackground(WallUi.ripple(this, CHIP, 12, ACCENT));
        compare.setVisibility(View.GONE);
        compare.setOnClickListener(v -> {
            if (picked.size()==1) CompareActivity.choose(this,picked.get(0).uri());
        });
        pickBottomBar.addView(compare);
        startButton = new TextView(this);
        startButton.setText("先选视频");
        startButton.setTextColor(TEXT3);
        startButton.setTextSize(17);
        startButton.setMinHeight(d(54));
        startButton.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        startButton.setGravity(Gravity.CENTER);
        startButton.setPadding(0, d(15), 0, d(15));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(-1, -2);
        sbLp.setMargins(0, d(8), 0, 0);
        startButton.setLayoutParams(sbLp);
        startButton.setOnClickListener(v -> startPlayMode());
        pickBottomBar.addView(startButton);

        col.addView(pickBottomBar);
        return col;
    }

    private TextView searchButton;
    private WallFilter filter;
    private ScrollView libraryScroll;
    private int pageStart;
    private TextView libraryButton(String text,View.OnClickListener tap){
        TextView v=new TextView(this);v.setText(text);v.setTextSize(16);v.setTextColor(ACCENT);
        v.setGravity(Gravity.CENTER);v.setMinHeight(d(48));v.setBackground(WallUi.ripple(this,CHIP,14,ACCENT));
        v.setOnClickListener(tap);return v;
    }
    private boolean slotDrag(View area,android.view.DragEvent e){
        if(!(e.getLocalState() instanceof MediaItem)||playing||loading)return false;
        MediaItem item=(MediaItem)e.getLocalState();int action=e.getAction();
        if(action==android.view.DragEvent.ACTION_DRAG_ENDED){
            for(int i=0;i<slotsBar.getChildCount();i++)slotsBar.getChildAt(i).setAlpha(1);return true;
        }
        if(!picked.contains(item))return false;
        if(action==android.view.DragEvent.ACTION_DRAG_STARTED)return true;
        if(action==android.view.DragEvent.ACTION_DRAG_EXITED){
            for(int i=0;i<slotsBar.getChildCount();i++)slotsBar.getChildAt(i).setAlpha(1);return true;
        }
        if(action!=android.view.DragEvent.ACTION_DRAG_LOCATION&&action!=android.view.DragEvent.ACTION_DROP)return true;
        int x=Math.round(e.getX());
        int local=x-slotScroller.getScrollX();
        if(action==android.view.DragEvent.ACTION_DRAG_LOCATION){
            if(local<d(24))slotScroller.scrollBy(-d(9),0);
            else if(local>slotScroller.getWidth()-d(24))slotScroller.scrollBy(d(9),0);
        }
        // Android transforms drag coordinates to the receiving view's local content space.
        int closest=-1,dist=Integer.MAX_VALUE;
        for(int i=0;i<slotsBar.getChildCount();i++){
            View child=slotsBar.getChildAt(i);int delta=Math.abs(x-(child.getLeft()+child.getRight())/2);
            if(delta<dist){closest=i;dist=delta;}
        }
        if(closest<0||closest>=picked.size())return false;
        if(action==android.view.DragEvent.ACTION_DRAG_LOCATION){
            for(int i=0;i<slotsBar.getChildCount();i++)slotsBar.getChildAt(i).setAlpha(i==closest?.55f:1f);
            return true;
        }
        if(WallFilter.move(picked,item,picked.get(closest))){++prepareRequest;savePick();ui.post(this::renderSlots);}
        return true;
    }
    private android.widget.Spinner selector(LinearLayout box,String label,String[] options,int index){
        TextView t=new TextView(this);t.setText(label);t.setTextSize(15);t.setTextColor(MUTED);t.setPadding(0,d(10),0,0);box.addView(t);
        android.widget.Spinner spin=new android.widget.Spinner(this);spin.setContentDescription(label);
        android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<>(this,android.R.layout.simple_spinner_item,options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);spin.setAdapter(adapter);spin.setSelection(index);
        box.addView(spin,new LinearLayout.LayoutParams(-1,d(48)));return spin;
    }
    private void filterDialog(){
        if(loading){toast("正在读取媒体库");return;}
        WallFilter old=filter==null?new WallFilter():filter;
        LinearLayout p=new LinearLayout(this);p.setOrientation(LinearLayout.VERTICAL);p.setPadding(d(22),d(6),d(22),d(8));
        android.widget.EditText input=new android.widget.EditText(this);input.setSingleLine();input.setTextSize(17);
        input.setHint("文件名或目录 · 空格分隔关键词");input.setText(old.query);input.setSelection(old.query.length());p.addView(input);
        android.widget.Spinner shape=selector(p,"画面方向",WallFilter.SHAPES,old.shape);
        android.widget.Spinner time=selector(p,"视频时长",WallFilter.TIMES,old.time);
        android.widget.Spinner size=selector(p,"分辨率 · 按短边像素",WallFilter.SIZES,old.size);
        ScrollView scroll=new ScrollView(this);scroll.addView(p);
        new MaterialAlertDialogBuilder(this).setTitle("搜索与筛选 · 全媒体库").setView(scroll)
            .setNegativeButton("取消",null).setNeutralButton("清空",(dlg,i)->clearFilter())
            .setPositiveButton("查看结果",(dlg,i)->{
                filter=new WallFilter();filter.search(input.getText().toString());filter.shape=shape.getSelectedItemPosition();
                filter.time=time.getSelectedItemPosition();filter.size=size.getSelectedItemPosition();pageStart=0;
                refreshPickUi();libraryScroll.scrollTo(0,0);
            }).show();
    }
    private void clearFilter(){
        filter=null;pageStart=0;
        if(openedFolder!=null){breadcrumb.setText("‹  "+openedFolder.name);breadcrumb.setVisibility(View.VISIBLE);}
        else breadcrumb.setVisibility(View.GONE);
        refreshPickUi();libraryScroll.scrollTo(0,0);
    }
    private void renderMatches(){
        MediaFolder results=new MediaFolder(-1,"筛选结果");
        java.util.Set<Long> hidden=Prefs.parseFolders(prefs.excludedFolders()).keySet();
        for(MediaItem it:allItems)if(!hidden.contains(it.bucketId)&&filter.matches(it.name,it.bucketName+" "+it.relDir,it.videoW,it.videoH,it.durationMs))results.items.add(it);
        Collections.sort(results.items,itemComparator());
        searchButton.setText("修改筛选 · "+results.items.size());
        breadcrumb.setText("‹  退出筛选  "+filter.query);breadcrumb.setSingleLine(true);breadcrumb.setEllipsize(android.text.TextUtils.TruncateAt.END);breadcrumb.setVisibility(View.VISIBLE);
        renderVideos(results);
        if(results.items.isEmpty())listContainer.addView(hint("无匹配视频，请修改筛选条件"));
        else listContainer.addView(libraryButton("从结果随机组墙",v->randomWall(results.items)),0);
    }
    private void randomWall(List<MediaItem> source){
        if(playing||loading)return;
        java.util.Set<Long> hidden=Prefs.parseFolders(prefs.excludedFolders()).keySet();
        Map<Long,MediaItem> eligible=new LinkedHashMap<>();
        for(MediaItem it:source)if(!hidden.contains(it.bucketId))eligible.put(it.id,it);
        int max=Math.min(EXPERIMENT_LIMIT,eligible.size());if(max<1){toast("没有可用视频");return;}
        String[] names=new String[max];for(int i=0;i<max;i++)names[i]=(i+1)+" 路";
        new MaterialAlertDialogBuilder(this).setTitle("随机组墙 · 替换当前选片并播放")
            .setItems(names,(dlg,i)->{
                if(playing||loading)return;
                List<MediaItem> draw=WallFilter.sample(new ArrayList<>(eligible.values()),i+1,wallRandom);
                picked.clear();picked.addAll(draw);savePick();refreshPickUi();startPlayMode();
            }).setNegativeButton("取消",null).show();
    }
    private View pager(MediaFolder source,int first,int last){
        LinearLayout line=new LinearLayout(this);
        for(int direction:new int[]{-1,0,1}){
            TextView button=libraryButton(direction<0?"上一页":direction>0?"下一页":(first/80+1)+" / "+((source.items.size()+79)/80),v->{
                pageStart=first+direction*80;
                if(filter!=null)renderMatches();else renderVideos(source);
                libraryScroll.scrollTo(0,0);
            });
            boolean enabled=direction<0?first>0:direction>0&&last<source.items.size();
            button.setEnabled(enabled);if(!enabled&&direction!=0)button.setAlpha(.45f);
            line.addView(button,new LinearLayout.LayoutParams(0,-2,1));
        }
        return line;
    }

    private void renderSlots() {
        slotsBar.removeAllViews();
        int count = picked.size();
        slotScroller.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        for (int i = 0; i < count; i++) {
            MediaItem item = picked.get(i);
            FrameLayout slot = new FrameLayout(this);
            slot.setBackground(WallUi.surface(this, item == null ? CHIP : CHIP_ON, 12));
            slot.setClipToOutline(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(d(72), d(56));
            lp.setMargins(i == 0 ? 0 : d(4), 0, i == count - 1 ? 0 : d(4), 0);
            slotsBar.addView(slot, lp);

            if (item != null) {
                if (prefs.showThumbnails()) {
                    ImageView image = new ImageView(this);
                    WallUi.roundImage(image, CHIP_ON);
                    slot.addView(image, new FrameLayout.LayoutParams(-1, -1));
                    loadThumb(item, image);
                }
                TextView label = new TextView(this);
                label.setText((i + 1) + "   ×");
                label.setTextColor(Color.WHITE);
                label.setTextSize(14);
                label.setGravity(Gravity.CENTER);
                label.setBackground(WallUi.surface(this, 0xB3000000, 10));
                FrameLayout.LayoutParams badge = new FrameLayout.LayoutParams(d(46), d(28));
                badge.gravity = Gravity.CENTER;
                slot.addView(label, badge);
                slot.setContentDescription("移除第 " + (i + 1) + " 路：" + item.name);
                slot.setFocusable(true);
                slot.setOnLongClickListener(v->{
                    if(picked.size()<2||playing||loading)return false;
                    return v.startDragAndDrop(android.content.ClipData.newPlainText("排序",""),new View.DragShadowBuilder(v),item,0);
                });
                slot.setOnClickListener(v -> {
                    if (!picked.remove(item)) return;
                    savePick();
                    refreshPickUi();
                });
            } else {
                TextView empty = new TextView(this);
                empty.setText(String.valueOf(i + 1));
                empty.setGravity(Gravity.CENTER);
                empty.setTextColor(TEXT3);
                empty.setTextSize(16);
                slot.addView(empty, new FrameLayout.LayoutParams(-1, -1));
            }
        }

        boolean ready = count > 0;
        compare.setVisibility(count==1 ? View.VISIBLE : View.GONE);
        startButton.setEnabled(ready);
        startButton.setBackground(WallUi.ripple(this, ready ? ACCENT : CHIP,
                WallUi.BUTTON_RADIUS, ready ? ON_ACCENT : TEXT_PRIMARY));
        startButton.setTextColor(ready ? ON_ACCENT : MUTED);
        startButton.setText(ready ? "开始播放 · " + count + " 路" : "选择视频后播放");
    }

    private void refreshPickUi() {
        String raw=prefs.excludedFolders();
        if(!lastHidden.equals(raw)){
            filter=null;pageStart=0;
            lastHidden=raw;
            openedFolder=null;
            breadcrumb.setVisibility(View.GONE);
            treeExpanded.clear();
            ++prepareRequest;
        }
        java.util.Set<Long> hidden=Prefs.parseFolders(raw).keySet();
        if(picked.removeIf(item->item!=null&&hidden.contains(item.bucketId)))savePick();
        updateResumeWall();
        renderSlots();

        if(filter!=null&&!loading){renderMatches();return;}
        if(searchButton!=null)searchButton.setText("搜索与筛选");
        // 树形 / 视频模式没有"当前文件夹"的概念，先归零
        int mode = prefs.browseMode();
        if (mode != Prefs.BROWSE_FOLDER) {
            openedFolder = null;
            breadcrumb.setVisibility(View.GONE);
            if (mode == Prefs.BROWSE_TREE) renderTree();
            else renderAllVideos();
            return;
        }

        // 正在看的文件夹在设置里被排除了 → 退回首页，别停在"看不见的"列表里
        if (openedFolder != null
                && Prefs.parseFolders(prefs.excludedFolders()).containsKey(openedFolder.id)) {
            openedFolder = null;
            breadcrumb.setVisibility(View.GONE);
        }
        if (openedFolder == null) {
            breadcrumb.setVisibility(View.GONE);
            renderFolders();
        } else {
            renderVideos(openedFolder);
        }
    }

    // ---- 视频模式：所有视频平铺，不分文件夹

    private void renderAllVideos() {
        listContainer.removeAllViews();
        if (loading) {
            listContainer.addView(hint("正在读取媒体库…"));
            return;
        }
        if (allItems.isEmpty()) {
            listContainer.addView(hint("媒体库里还没有视频"));
            return;
        }
        MediaFolder all = new MediaFolder(-1, "全部视频");
        LinkedHashMap<Long, String> hidden = Prefs.parseFolders(prefs.excludedFolders());
        for (MediaItem item : allItems) {
            if (!hidden.containsKey(item.bucketId)) all.items.add(item);
        }
        if (all.items.isEmpty()) {
            listContainer.addView(hint("没有可显示的视频，请检查隐藏文件夹设置"));
            return;
        }
        Collections.sort(all.items, itemComparator());
        renderVideos(all);
    }

    // ---- 树形目录模式：按真实路径层级展开

    private static class TreeNode {
        final String name;
        /** 从根到这里的路径（"A/B"），用作展开状态的 key。 */
        final String path;
        final Map<String, TreeNode> children = new LinkedHashMap<>();
        final List<MediaItem> videos = new ArrayList<>();

        TreeNode(String name, String path) {
            this.name = name;
            this.path = path;
        }
    }

    /** 已展开的目录路径。放内存里 —— 展开状态不值得持久化。 */
    private final java.util.Set<String> treeExpanded = new java.util.HashSet<>();

    private void renderTree() {
        listContainer.removeAllViews();
        if (loading) {
            listContainer.addView(hint("正在读取媒体库…"));
            return;
        }
        if (allItems.isEmpty()) {
            listContainer.addView(hint("媒体库里还没有视频"));
            return;
        }
        TreeNode root = buildTree();
        if(root.children.isEmpty()&&root.videos.isEmpty()){
            listContainer.addView(hint("暂无可见视频，可在设置中恢复隐藏文件夹"));return;
        }
        Log.i(TAG, "树形目录：" + countNodes(root) + " 个目录，顶层 " + root.children.size()
                + " 个，根下视频 " + root.videos.size());
        for (TreeNode child : root.children.values()) {
            addTreeRows(child, 0);
        }
        // 直接躺在存储根目录下的视频（relDir 为空）
        for (MediaItem it : root.videos) {
            listContainer.addView(treeVideoRow(it));
        }
    }

    private TreeNode buildTree() {
        TreeNode root = new TreeNode("", "");
        java.util.Set<Long> hidden=Prefs.parseFolders(prefs.excludedFolders()).keySet();
        for (MediaItem it : allItems) {
            if(hidden.contains(it.bucketId))continue;
            TreeNode node = root;
            if (it.relDir != null && !it.relDir.isEmpty()) {
                StringBuilder path = new StringBuilder();
                for (String seg : it.relDir.split("/")) {
                    if (seg.isEmpty()) continue;
                    if (path.length() > 0) path.append('/');
                    path.append(seg);
                    TreeNode child = node.children.get(seg);
                    if (child == null) {
                        child = new TreeNode(seg, path.toString());
                        node.children.put(seg, child);
                    }
                    node = child;
                }
            }
            node.videos.add(it);
        }
        return root;
    }

    private void addTreeRows(TreeNode node, int depth) {
        boolean open = treeExpanded.contains(node.path);
        listContainer.addView(treeFolderRow(node, depth, open));
        if (!open) return;
        for (TreeNode child : node.children.values()) {
            addTreeRows(child, depth + 1);
        }
        for (MediaItem it : node.videos) {
            listContainer.addView(treeVideoRow(it));
        }
    }

    /** 树里的一行目录：缩进 + ▸/▾ + 名字 + 子树里的视频数。 */
    private View treeFolderRow(TreeNode node, int depth, boolean open) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(6) + d(16) * depth, d(12), d(10), d(12));
        card(r);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, d(4), 0, d(4));
        r.setLayoutParams(lp);

        TextView arrow = new TextView(this);
        arrow.setText(open ? "▾" : "▸");
        arrow.setTextSize(12);
        arrow.setTextColor(ACCENT);
        arrow.setWidth(d(20));
        r.addView(arrow);

        TextView n = new TextView(this);
        n.setText(node.name);
        n.setTextColor(TEXT_PRIMARY);
        n.setTextSize(14);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(n, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView c = new TextView(this);
        c.setText(subtreeCount(node) + " 个");
        c.setTextColor(MUTED);
        c.setTextSize(11);
        c.setPadding(d(8), 0, 0, 0);
        r.addView(c);

        r.setOnClickListener(v -> {
            if (open) treeExpanded.remove(node.path);
            else treeExpanded.add(node.path);
            renderTree();
        });
        r.setOnLongClickListener(v->{
            List<MediaItem> branch=new ArrayList<>();
            collectTree(node,branch);
            folderTools(node.path,branch,true);
            return true;
        });
        return r;
    }

    private void collectTree(TreeNode node,List<MediaItem> result){
        result.addAll(node.videos);
        for(TreeNode child:node.children.values())collectTree(child,result);
    }
    private void folderTools(String label,List<MediaItem> items,boolean canHide){
        String[] actions=canHide?new String[]{"批量刮削本地封面","随机组墙","隐藏文件夹"}:new String[]{"批量刮削本地封面","随机组墙"};
        new MaterialAlertDialogBuilder(this).setTitle(label).setItems(actions,(dialog,index)->{
            if(index==0){covers.batch(items);return;}
            if(index==1){randomWall(items);return;}
            LinkedHashMap<Long,String> add=new LinkedHashMap<>();
            for(MediaItem it:items)add.put(it.bucketId,it.relDir==null||it.relDir.isEmpty()?it.bucketName:it.relDir);
            new MaterialAlertDialogBuilder(this).setTitle("隐藏「"+label+"」？")
                .setMessage("将在 VideoWall 中隐藏已列出的 "+add.size()+" 个目录及其视频，并移除相应选片。不删除文件或收藏。可在设置 → 媒体库与随机播放 → 隐藏文件夹中恢复。")
                .setNegativeButton("取消",null).setPositiveButton("隐藏",(d,w)->{
                    LinkedHashMap<Long,String> hidden=Prefs.parseFolders(prefs.excludedFolders());
                    hidden.putAll(add);prefs.setExcludedFolders(Prefs.formatFolders(hidden));
                    refreshPickUi();toast("已隐藏，可在设置中恢复");
                }).show();
        }).setNegativeButton("取消",null).show();
    }
    private int subtreeCount(TreeNode n) {
        int c = n.videos.size();
        for (TreeNode ch : n.children.values()) c += subtreeCount(ch);
        return c;
    }

    private int countNodes(TreeNode n) {
        int c = n.children.size();
        for (TreeNode ch : n.children.values()) c += countNodes(ch);
        return c;
    }

    /** 树里的视频行：拿普通的行加个左边距当缩进。 */
    private View treeVideoRow(MediaItem it) {
        View v = videoRow(it);
        if (v.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            lp.leftMargin = d(34);
            v.setLayoutParams(lp);
        }
        return v;
    }

    /**
     * 把 RELATIVE_PATH（"DCIM/Camera/"）或 DATA（绝对路径）统一成 "DCIM/Camera"。
     *
     * 两个来源取到的形状不一样，树形目录要的是同一种：不带首尾斜杠的相对目录。
     */
    private static String toRelDir(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replace('\\', '/');
        if (s.startsWith("/")) {
            int lastSlash = s.lastIndexOf('/');
            if (lastSlash > 0) s = s.substring(0, lastSlash);   // 去掉文件名
            for (String p : new String[]{"/storage/emulated/0/", "/storage/self/primary/",
                    "/sdcard/", "/storage/emulated/0", "/sdcard"}) {
                if (s.startsWith(p)) {
                    s = s.substring(p.length());
                    break;
                }
            }
        }
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    // ---- 文件夹列表

    private void showFolders() {
        pageStart=0;
        openedFolder = null;
        breadcrumb.setVisibility(View.GONE);
        renderFolders();
    }

    private void renderFolders() {
        listContainer.removeAllViews();
        if (loading) {
            listContainer.addView(hint("正在读取媒体库…"));
            return;
        }
        if (folders.isEmpty()) {
            listContainer.addView(hint("媒体库里没有视频"));
            return;
        }

        // 设置页里勾掉的文件夹不进首页。
        // 连同「全部视频」里的对应条目也一并排除 —— 排除的语义是"我不想看到这些"，
        // 只藏文件夹磁贴、却让它们从「全部视频」里冒出来是自相矛盾的。
        // 底部有明确的一行提示 + 可点进设置，所以不是静默隐藏。
        LinkedHashMap<Long, String> hidden = Prefs.parseFolders(prefs.excludedFolders());

        // 先收集要显示的文件夹（「全部视频」+ 未被排除的），再决定用列表还是网格渲染
        List<MediaFolder> show = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();

        MediaFolder all = new MediaFolder(-1, "全部视频");
        for (MediaItem it : allItems) {
            if (!hidden.containsKey(it.bucketId)) all.items.add(it);
        }
        Collections.sort(all.items, itemComparator());
        show.add(all);
        counts.add(all.items.size());

        int hiddenCount = 0;
        for (MediaFolder f : folders) {
            if (hidden.containsKey(f.id)) {
                hiddenCount++;
                continue;
            }
            show.add(f);
            counts.add(f.items.size());
        }

        if (prefs.folderGrid()) {
            // 两列网格：每两个文件夹并成一行，用 weight 平分宽度。
            // 不用 GridLayout —— 这里不需要跨行跨列，配 weight 的 LinearLayout 更省事也不会踩校验。
            for (int i = 0; i < show.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.setMargins(0, d(4), 0, d(4));
                row.setLayoutParams(rlp);
                for (int k = 0; k < 2; k++) {
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
                    clp.setMargins(k == 0 ? 0 : d(4), 0, k == 0 ? d(4) : 0, 0);
                    if (i + k < show.size()) {
                        row.addView(folderCard(show.get(i + k), counts.get(i + k)), clp);
                    } else {
                        // 奇数个时补一个等宽占位，否则最后一张卡会被拉满整行
                        row.addView(new View(this), clp);
                    }
                }
                listContainer.addView(row);
            }
        } else {
            for (int i = 0; i < show.size(); i++) {
                listContainer.addView(folderRow(show.get(i), counts.get(i)));
            }
        }

        if (hiddenCount > 0) {
            listContainer.addView(hiddenFooter(hiddenCount));
        }
    }

    private void openFolder(MediaFolder f) {
        pageStart=0;libraryScroll.scrollTo(0,0);
        openedFolder = f;
        breadcrumb.setText("‹  " + f.name);
        breadcrumb.setVisibility(View.VISIBLE);
        renderVideos(f);
    }

    /** 两列网格里的文件夹卡：图标 + 名称 + 数量，竖排。 */
    private View folderCard(MediaFolder f, int count) {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(d(12), d(12), d(12), d(12));
        card(v);

        if (prefs.showThumbnails() && !f.items.isEmpty()) {
            ImageView cover = new ImageView(this);
            WallUi.roundImage(cover, CHIP);
            v.addView(cover, new LinearLayout.LayoutParams(-1, d(90)));
            loadThumb(f.items.get(0), cover);
        } else {
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_view_grid);
            icon.setColorFilter(ACCENT);
            icon.setPadding(d(9), d(9), d(9), d(9));
            icon.setBackground(WallUi.surface(this, CHIP_ON, 12));
            v.addView(icon, new LinearLayout.LayoutParams(d(42), d(42)));
        }

        TextView n = new TextView(this);
        n.setText(f.name);
        n.setTextColor(TEXT_PRIMARY);
        n.setTextSize(16);
        n.setMaxLines(2);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.setMargins(0, d(9), 0, 0);
        v.addView(n, nlp);

        TextView c = new TextView(this);
        c.setText(count + " 个视频");
        c.setTextColor(MUTED);
        c.setTextSize(14);
        v.addView(c, new LinearLayout.LayoutParams(-1, -2));

        v.setOnClickListener(x -> openFolder(f));
        v.setOnLongClickListener(x->{folderTools(f.name,f.items,f.id!=-1);return true;});
        return v;
    }

    /** 首页底部那行"已隐藏 N 个文件夹"，点一下去设置里调整。 */
    private View hiddenFooter(int count) {
        TextView t = new TextView(this);
        t.setText("已隐藏 " + count + " 个文件夹（其中的视频也不进「全部视频」）· 点这里调整");
        t.setTextColor(MUTED);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setPadding(d(14), d(18), d(14), d(18));
        t.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class).putExtra("settingsPage",4)));
        return t;
    }

    private View folderRow(MediaFolder f, int count) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(12), d(14), d(12), d(14));
        card(r);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, d(4), 0, d(4));
        r.setLayoutParams(lp);

        TextView icon = new TextView(this);
        icon.setText("▤");
        icon.setTextSize(16);
        icon.setTextColor(ACCENT);
        icon.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(d(34), d(34));
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(CHIP_ON);
        ibg.setCornerRadius(9 * dp);
        icon.setBackground(FinishUi.styled()?WallUi.surface(this,CHIP_ON,10):ibg);
        r.addView(icon, ilp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(12), 0, 0, 0);
        TextView n = new TextView(this);
        n.setText(f.name);
        n.setTextColor(TEXT_PRIMARY);
        n.setTextSize(16);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView c = new TextView(this);
        c.setText(count + " 个视频");
        c.setTextColor(MUTED);
        c.setTextSize(14);
        col.addView(n);
        col.addView(c);
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextColor(MUTED);
        arrow.setTextSize(18);
        r.addView(arrow);

        r.setOnClickListener(v -> openFolder(f));
        r.setOnLongClickListener(v->{folderTools(f.name,f.items,f.id!=-1);return true;});
        return r;
    }

    // ---- 视频列表（多选）
    //
    // 排布跟着首页那个列表/网格开关走：首页用网格，进来也是网格 ——
    // 否则"我选了网格，点进文件夹又变回一列"，观感上就是没生效。

    private void renderVideos(MediaFolder f) {
        listContainer.removeAllViews();
        if(loading){listContainer.addView(hint("正在读取媒体库…"));return;}
        int first=pageStart>=f.items.size()||pageStart<0?0:pageStart;
        int last=Math.min(f.items.size(),first+80);
        if(f.items.size()>80)listContainer.addView(pager(f,first,last));
        if (prefs.folderGrid()) {
            for (int i = first; i < last; i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.setMargins(0, d(4), 0, d(4));
                row.setLayoutParams(rlp);
                for (int k = 0; k < 2; k++) {
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
                    clp.setMargins(k == 0 ? 0 : d(4), 0, k == 0 ? d(4) : 0, 0);
                    if (i + k < last) {
                        row.addView(videoCard(f.items.get(i + k)), clp);
                    } else {
                        row.addView(new View(this), clp);
                    }
                }
                listContainer.addView(row);
            }
        } else {
            for (int i=first;i<last;i++)listContainer.addView(videoRow(f.items.get(i)));
        }
        if(f.items.size()>80)listContainer.addView(pager(f,first,last));
    }

    /** 两列网格里的视频卡：缩略图（右上角带勾）+ 文件名 + 时长/大小。 */
    private View videoCard(MediaItem it) {
        boolean selected = picked.contains(it);

        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(d(6), d(6), d(6), d(8));
        card(v);
        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CHIP_ON);
            bg.setCornerRadius(WallUi.CARD_RADIUS * dp);
            bg.setStroke(d(2), ACCENT);
            v.setBackground(FinishUi.styled()?FinishUi.panel(this,CHIP_ON,16,false,true):bg);
        }

        // 缩略图 + 右上角勾选标记：用 FrameLayout 叠上去。
        // 高度写死 —— 建视图时拿不到卡片宽度，2 列在 360dp 屏上约 165dp 宽，
        // 16:9 就是 ~92dp。
        FrameLayout thumbBox = new FrameLayout(this);
        v.addView(thumbBox, new LinearLayout.LayoutParams(-1, d(92)));

        ImageView th = new ImageView(this);
        th.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setColor(CHIP);
        tbg.setCornerRadius(9 * dp);
        th.setBackground(tbg);
        th.setClipToOutline(true);
        thumbBox.addView(th, new FrameLayout.LayoutParams(-1, -1));
        if (prefs.showThumbnails()) loadThumb(it, th);

        TextView check = new TextView(this);
        check.setText(selected ? "✓" : "");
        check.setTextSize(13);
        check.setTextColor(selected ? ON_ACCENT : Color.WHITE);
        check.setGravity(Gravity.CENTER);
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(selected ? ACCENT : 0x66000000);
        cb.setShape(GradientDrawable.OVAL);
        check.setBackground(cb);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(d(24), d(24));
        cLp.gravity = Gravity.TOP | Gravity.END;
        cLp.setMargins(0, d(5), d(5), 0);
        thumbBox.addView(check, cLp);

        TextView n = new TextView(this);
        n.setText(it.name);
        n.setTextColor(TEXT_PRIMARY);
        n.setTextSize(15);
        n.setMaxLines(2);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-1, -2);
        nlp.setMargins(0, d(8), 0, 0);
        v.addView(n, nlp);

        TextView m = new TextView(this);
        m.setText(MediaFormatter.mmss(it.durationMs) + "  " + it.size);
        m.setTextColor(MUTED);
        m.setTextSize(13);
        v.addView(m, new LinearLayout.LayoutParams(-1, -2));

        v.setOnLongClickListener(x->{covers.menu(it);return true;});
        v.setOnClickListener(x -> {
            togglePick(it);
            // 只刷新这一张卡，不重建列表
            applyCardSelection(v, check, picked.contains(it));
        });
        return v;
    }

    private View videoRow(MediaItem it) {
        boolean selected = picked.contains(it);

        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(d(8), d(8), d(10), d(8));
        card(r);
        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CHIP_ON);
            bg.setCornerRadius(WallUi.CARD_RADIUS * dp);
            bg.setStroke(d(2), ACCENT);
            r.setBackground(FinishUi.styled()?FinishUi.panel(this,CHIP_ON,16,false,true):bg);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, d(4), 0, d(4));
        r.setLayoutParams(lp);

        if (prefs.showThumbnails()) {
            ImageView th = new ImageView(this);
            th.setScaleType(ImageView.ScaleType.CENTER_CROP);
            WallUi.roundImage(th, CHIP);
            th.setLayoutParams(new LinearLayout.LayoutParams(d(88), d(54)));
            r.addView(th);
            loadThumb(it, th);
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(d(10), 0, 0, 0);
        TextView n = new TextView(this);
        n.setText(it.name);
        n.setTextColor(TEXT_PRIMARY);
        n.setTextSize(16);
        n.setMaxLines(1);
        n.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView m = new TextView(this);
        m.setText(MediaFormatter.mmss(it.durationMs) + "   " + it.size);
        m.setTextColor(MUTED);
        m.setTextSize(13);
        col.addView(n);
        col.addView(m);
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView check = new TextView(this);
        check.setText(selected ? "✓" : "");
        check.setTextSize(14);
        check.setTextColor(selected ? ON_ACCENT : Color.WHITE);
        check.setGravity(Gravity.CENTER);
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(selected ? ACCENT : 0x00000000);
        cb.setShape(GradientDrawable.OVAL);
        cb.setStroke(d(1), selected ? ACCENT : STROKE);
        check.setBackground(cb);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(d(26), d(26));
        cLp.setMargins(d(8), 0, 0, 0);
        r.addView(check, cLp);

        r.setOnLongClickListener(v->{covers.menu(it);return true;});
        r.setOnClickListener(v -> {
            togglePick(it);
            // 只刷新这一行，不重建列表
            applyRowSelection(r, check, picked.contains(it));
        });
        return r;
    }

    /**
     * 勾选 / 取消一个视频。
     *
     * 注意这里**不整表重建**：只刷新被点那一项的外观 + 底部槽位。
     * 原来的实现每次勾选都走 refreshPickUi() → removeAllViews() 把整个列表重建，
     * 每个缩略图还要重新 setImageBitmap一遍 —— 视频一多就卡，
     * 表现就是"点选不灵敏"，连点还会丢事件。
     */
    private void togglePick(MediaItem it) {
        if (picked.contains(it)) {
            picked.remove(it);
        } else {
            if (picked.size() >= EXPERIMENT_LIMIT) {
                toast("最多选择 " + EXPERIMENT_LIMIT + " 个视频");
                return;
            }
            picked.add(it);
            slotScroller.post(() -> slotScroller.fullScroll(View.FOCUS_RIGHT));
        }
        savePick();
        renderSlots();
    }

    /** 列表行的选中外观（同步刷新，不重建视图）。 */
    private void applyRowSelection(View row, TextView check, boolean selected) {
        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CHIP_ON);
            bg.setCornerRadius(WallUi.CARD_RADIUS * dp);
            bg.setStroke(d(2), ACCENT);
            row.setBackground(FinishUi.styled()?FinishUi.panel(this,CHIP_ON,16,false,true):bg);
        } else {
            card(row);
        }
        check.setText(selected ? "✓" : "");
        check.setTextColor(selected ? ON_ACCENT : Color.WHITE);
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(selected ? ACCENT : 0x00000000);
        cb.setShape(GradientDrawable.OVAL);
        cb.setStroke(d(1), selected ? ACCENT : STROKE);
        check.setBackground(cb);
    }

    /** 网格卡片的选中外观。 */
    private void applyCardSelection(View cardView, TextView check, boolean selected) {
        if (selected) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(CHIP_ON);
            bg.setCornerRadius(WallUi.CARD_RADIUS * dp);
            bg.setStroke(d(2), ACCENT);
            cardView.setBackground(FinishUi.styled()?FinishUi.panel(this,CHIP_ON,16,false,true):bg);
        } else {
            card(cardView);
        }
        check.setText(selected ? "✓" : "");
        check.setTextColor(selected ? ON_ACCENT : Color.WHITE);
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(selected ? ACCENT : 0x66000000);
        cb.setShape(GradientDrawable.OVAL);
        check.setBackground(cb);
    }

    private void savePick() {
        if (!prefs.rememberPick()) {
            prefs.setPickedIds("");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (MediaItem it : picked) {
            if (sb.length() > 0) sb.append(',');
            sb.append(it.id);
        }
        prefs.setPickedIds(sb.toString());
    }

    // ------------------------------------------------------------ 播放页 UI

    private FrameLayout buildPlayView() {
        FrameLayout f = new FrameLayout(this);
        f.setMotionEventSplittingEnabled(false);
        f.setBackgroundColor(Color.BLACK);

        grid = new FrameLayout(this);
        // 双指跨越窗口边界时，整组触摸交给第一根手指所在的窗口。
        grid.setMotionEventSplittingEnabled(false);
        grid.setOnDragListener(this::handleWindowDrag);
        grid.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (playing && (r-l != or-ol || b-t != ob-ot)) {
                applyLayoutMode(true);
            }
        });
        f.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        dividers = new WallDividers(this, () -> {
            if (!playing) return;
            applyLayoutMode(true, true);
            if (!dividers.dragging()) {
                showControls();
                saveWall();
            }
        });
        f.addView(dividers, new FrameLayout.LayoutParams(-1, -1));

        topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        FinishUi.playerBar(topBar,OVER_VIDEO_SCRIM);

        // 键放在横向滚动容器里。单视频时最多 8 个键
        // （返回/播放暂停/重播/布局/音频/A-B/字幕/语言），每个 152px，
        // 在 1440 宽的屏上已经贴边 —— 再多一个就出去了，用滚动兜住。
        LinearLayout keys = new LinearLayout(this);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        HorizontalScrollView keyScroller = new HorizontalScrollView(this);
        keyScroller.setHorizontalScrollBarEnabled(false);
        keyScroller.addView(keys);
        topBar.addView(keyScroller, new LinearLayout.LayoutParams(-1, -2));

        keys.addView(pillIconFlat(R.drawable.ic_back, v -> exitPlayMode()));

        // 播放/暂停合成一个键：图标显示"点它会做什么"（在播就显示暂停）
        playPauseAllButton = pillIconFlat(R.drawable.ic_pause, v -> {
            finishZoomWork();
            invalidatePlan();
            boolean anyPlaying = false;
            for (int i = 0; i < assignedCount; i++) {
                Cell c = cells[i];
                if (zoomed >= 0 && i != zoomed) continue;
                if (mpIsPlaying(c) || pendingPlayback(c)) anyPlaying = true;
            }
            for (int i = 0; i < assignedCount; i++) {
                Cell c = cells[i];
                if (c == null || c.stale || (zoomed >= 0 && i != zoomed)) continue;
                if (c.mp == null) {
                    c.preservePause = anyPlaying;
                    c.resumeAfterSwipe = !anyPlaying;
                    c.policy.ended = false;
                    if (c.restored != null) c.restored.running = !anyPlaying;
                } else if (anyPlaying) {
                    c.policy.ended = false;
                    if (mpIsPlaying(c)) mpPause(c);
                } else mpStart(c);
            }
            scheduleWallSave();
            showControls();
        });
        playPauseAllButton.setContentDescription("全部暂停");
        keys.addView(playPauseAllButton);
        autoButton = new TextView(this);
        autoButton.setText("自动换片");
        autoButton.setTextSize(16);
        autoButton.setTextColor(Color.WHITE);
        autoButton.setGravity(Gravity.CENTER);
        autoButton.setPadding(d(10),0,d(10),0);
        autoButton.setBackground(WallUi.ripple(this,PlayerUi.CHIP,14,Color.WHITE));
        autoButton.setOnClickListener(v -> autoPanel(null));
        keys.addView(autoButton,new LinearLayout.LayoutParams(-2,d(44)));

        // 全部重播
        keys.addView(pillIconFlat(R.drawable.ic_replay, v -> {
            finishZoomWork();
            for (Cell c : cells) {
                if (c == null || c.mp == null || (zoomed >= 0 && c.slot != zoomed)) continue;
                mpSeekTo(c, 0);
                mpStart(c);
            }
            updateCellChrome();
            showControls();
        }));

        // 布局切换：图标表示"当前是什么排布"
        layoutButton = pillIconFlat(R.drawable.ic_view_grid, v -> {
            // 放大态下排布被那一格占着，先退出放大，否则改了排布看不出任何变化
            if (zoomed >= 0) restoreFromZoom();
            String[] names = {"自适应宫格", "横向一字排开", "顶部＋主屏＋右侧栏", "顶部固定＋等分宫格", "保存当前视频墙", "智能黑边 · 当前窗口"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle("播放布局")
                    .setSingleChoiceItems(names, prefs.layoutMode(), (dialog, which) -> {
                        if(which>=4){
                            dialog.dismiss();
                            if(!playing||assignedCount<1)return;
                            if(which==4)new WallShelf(this).save(captureWall());else scanEdges(cells[focused]);
                            return;
                        }
                        prefs.setLayoutMode(which);
                        applyLayoutMode(true);
                        showControls();
                        dialog.dismiss();
                    })
                    .setNeutralButton("窗口管理", (dialog, which) -> showWindowManager())
                    .setPositiveButton("随机一次", (dialog, which) -> showShuffleOptions())
                    .show();
        });
        layoutButton.setOnLongClickListener(v -> {
            if (zoomed >= 0) restoreFromZoom();
            showWindowManager();
            return true;
        });
        keys.addView(layoutButton);

        // 单击选择模式，长按打开逐路混音，不改变系统媒体音量。
        audioButton = pillIconFlat(R.drawable.ic_volume_up, v -> chooseAudioMode(null));
        audioButton.setOnLongClickListener(v -> {
            showAudioMixer();
            return true;
        });
        keys.addView(audioButton);

        // 单视频专属的三个键。多路时隐藏 —— 四宫格里做 A-B / 字幕 / 选音轨意义不大，
        // 顶栏也只有一路独占时才腾得出位置。
        abButton = pillIconFlat(R.drawable.ic_ab_repeat, v -> cycleAb());
        keys.addView(abButton);

        subtitleButton = pillIconFlat(R.drawable.ic_subtitles, v -> onSubtitleButton());
        keys.addView(subtitleButton);

        languageButton = pillIconFlat(R.drawable.ic_language, v -> onAudioTrackButton());
        keys.addView(languageButton);

        FrameLayout.LayoutParams tbLp = new FrameLayout.LayoutParams(-1, -2);
        tbLp.gravity = Gravity.TOP;
        f.addView(topBar, tbLp);

        // 字幕文字层。放在画面下方偏上一点 —— 太靠下会被逐格控制条压住。
        subLabel = new TextView(this);
        subLabel.setTextSize(16);
        subLabel.setTextColor(Color.WHITE);
        subLabel.setGravity(Gravity.CENTER);
        subLabel.setLineSpacing(0, 1.15f);
        subLabel.setShadowLayer(6f, 0f, 2f, 0xFF000000);
        subLabel.setPadding(d(16), d(6), d(16), d(6));
        subLabel.setVisibility(View.GONE);
        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(-1, -2);
        subLp.gravity = Gravity.BOTTOM;
        // 这是个兜底值，真位置由 layoutSubtitle() 按**视频画面**底边算出来再改
        subLp.bottomMargin = d(20);
        f.addView(subLabel, subLp);

        // 手势提示浮层（亮度/音量）。放正中，滑完自己淡出。
        gestureHud = new TextView(this);
        gestureHud.setTextSize(16);
        gestureHud.setTextColor(Color.WHITE);
        gestureHud.setGravity(Gravity.CENTER);
        gestureHud.setPadding(d(20), d(12), d(20), d(12));
        GradientDrawable hudBg = new GradientDrawable();
        hudBg.setColor(0xD9181C24);
        hudBg.setCornerRadius(16 * dp);
        gestureHud.setBackground(hudBg);
        gestureHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams hudLp = new FrameLayout.LayoutParams(-2, -2);
        hudLp.gravity = Gravity.CENTER;
        f.addView(gestureHud, hudLp);

        // 不再单独做「菜单把手」。
        //
        // 加过两版：先是 30dp 半透明小圆点（太隐形），后改成 40dp 白描边（够明显了，
        // 但用户明确说不要）—— 因为**点画面任意处就能唤出菜单**本身就够了：
        // 格子铺满全屏，点任何一格都会唤出顶栏。少一个浮层，画面更干净。
        // 收起由「控制条自动隐藏」的设置负责，不提供手动收起入口。
        return f;
    }

    private FrameLayout cellView(Cell c, int index) {
        c.slot = index;
        FrameLayout cell = new FrameLayout(this);
        // 视频墙无缝拼接。高亮通过前景画，不改变 VideoView 的尺寸。
        cell.setBackgroundColor(Color.BLACK);

        cell.setClipChildren(true);
        cell.setClipToPadding(true);
        c.vv = new WallVideoView(this);
        c.vv.setGeometryChanged(() -> {
            if (playing && singleMode() && gestureCell() == c.slot
                    && c.slot >= 0 && c.slot < cells.length && cells[c.slot] == c) {
                c.vv.post(() -> {
                    if (playing && singleMode() && gestureCell() == c.slot
                            && c.slot >= 0 && c.slot < cells.length && cells[c.slot] == c)
                        layoutSubtitle();
                });
            }
        });
        c.vv.setLayoutParams(new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        cell.addView(c.vv);

        // 固定尺寸的透明手势层不参与纹理缩放，保证手势坐标和控制条位置稳定。
        cell.setMotionEventSplittingEnabled(false);
        c.tapCatcher = new View(this);
        c.tapCatcher.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        c.tapCatcher.setBackgroundColor(Color.TRANSPARENT);

        c.gestures = createCellGestures(c);
        c.tapCatcher.setOnTouchListener(c.gestures);
        cell.addView(c.tapCatcher);

        c.placeholder = new TextView(this);
        c.placeholder.setText("—");
        c.placeholder.setTextColor(0xFF3A3A40);
        c.placeholder.setTextSize(22);
        c.placeholder.setGravity(Gravity.CENTER);
        c.placeholder.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        cell.addView(c.placeholder);

        c.error = new TextView(this);
        c.error.setTextColor(PlayerUi.ERROR);
        c.error.setBackgroundColor(0xD9151820);
        c.error.setTextSize(14);
        c.error.setPadding(d(8), d(8), d(8), d(8));
        FrameLayout.LayoutParams errLp = new FrameLayout.LayoutParams(-1, -2);
        errLp.gravity = Gravity.CENTER;
        c.error.setLayoutParams(errLp);
        c.error.setVisibility(View.GONE);
        cell.addView(c.error);

        c.stateIcon = new TextView(this);
        c.stateIcon.setText("▶");
        c.stateIcon.setTextColor(0x99FFFFFF);
        c.stateIcon.setTextSize(30);
        c.stateIcon.setVisibility(View.GONE);
        FrameLayout.LayoutParams siLp = new FrameLayout.LayoutParams(-2, -2);
        siLp.gravity = Gravity.CENTER;
        c.stateIcon.setLayoutParams(siLp);
        cell.addView(c.stateIcon);

        // 编号与文件名放在格内**底部**的 metaRow 里，不再贴格子顶部。
        //
        // 原因：顶栏是整宽浮层，贴顶的信息会被它整条盖住 ——
        // 和「底栏压住下排格子的控制条」是同一类冲突。
        // 现在每格的控件全部集中在格内底部，格子顶部保持干净：
        // 顶栏只会盖到上排的**画面**，不会盖到任何控件；
        // 而上排格子的控件在屏幕竖直中线附近，离顶栏很远。
        // 编号与文件名**不再画成胶囊**。
        //
        // 之前它们各是一个深色圆角块，和真正的操作键长得一模一样 ——
        // 一整排看下来像是 6 个按钮，其中两个点了没反应，很乱。
        // 现在只留文字 + 阴影：压在视频上也看得清，而视觉上"像按钮"的只有下面那排操作键。
        c.badge = new TextView(this);
        c.badge.setText(String.valueOf(index + 1));
        c.badge.setTextColor(PlayerUi.FOCUS);
        c.badge.setTextSize(13);
        c.badge.getPaint().setFakeBoldText(true);
        c.badge.setPadding(d(5), 0, d(5), 0);
        c.badge.setGravity(Gravity.CENTER);
        c.badge.setMinWidth(d(40));
        c.badge.setMinHeight(d(32));
        c.badge.setOnClickListener(v -> {
            if (liveOwner(c)) onCellTap(c.slot);
        });
        c.badge.setOnLongClickListener(v -> startWindowDrag(c));
        c.badge.setShadowLayer(5f, 0f, 1f, 0xFF000000);

        c.nameLabel = new TextView(this);
        c.nameLabel.setTextColor(PlayerUi.TEXT);
        c.nameLabel.setTextSize(13);
        c.nameLabel.setSingleLine(true);
        c.nameLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        c.nameLabel.setShadowLayer(5f, 0f, 1f, 0xFF000000);

        LinearLayout metaRow = new LinearLayout(this);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        metaRow.setPadding(d(4), 0, d(4), d(2));
        metaRow.addView(c.badge);
        c.policyTag = new TextView(this);
        c.policyTag.setTextSize(14);
        c.policyTag.setSingleLine(true);
        c.policyTag.setGravity(Gravity.CENTER);
        c.policyTag.setPadding(d(5),0,d(5),0);
        c.policyTag.setBackground(WallUi.ripple(this,PlayerUi.SCRIM,8,Color.WHITE));
        c.policyTag.setOnClickListener(v -> autoPanel(c));
        c.policyTag.setVisibility(View.GONE);
        metaRow.addView(c.policyTag,new LinearLayout.LayoutParams(-2,d(32)));
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0, -2, 1f);
        metaLp.setMargins(d(5), 0, 0, 0);
        metaRow.addView(c.nameLabel, metaLp);

        // 底部叠层：编号/文件名 + 逐格控制条 + 进度条
        LinearLayout bottomOverlay = new LinearLayout(this);
        bottomOverlay.setOrientation(LinearLayout.VERTICAL);
        bottomOverlay.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomOverlay.addView(metaRow);
        FrameLayout.LayoutParams boLp = new FrameLayout.LayoutParams(-1, -2);
        boLp.gravity = Gravity.BOTTOM;
        bottomOverlay.setLayoutParams(boLp);

        c.ctrlStrip = new LinearLayout(this);
        c.ctrlStrip.setOrientation(LinearLayout.HORIZONTAL);
        c.ctrlStrip.setGravity(Gravity.CENTER);
        c.ctrlStrip.setPadding(0, 0, 0, d(2));

        // 顺序固定：后退 ｜ 播放/暂停 ｜ 前进 ｜ 全屏。全用图标。
        c.ctrlStrip.addView(miniIconButton(R.drawable.ic_rewind10,
                v -> seekBy(c.slot, -SEEK_STEP_MS)));
        c.toggleButton = miniIconButton(R.drawable.ic_play, v -> toggleCell(c.slot));
        c.ctrlStrip.addView(c.toggleButton);
        c.ctrlStrip.addView(miniIconButton(R.drawable.ic_forward10,
                v -> seekBy(c.slot, SEEK_STEP_MS)));
        c.zoomButton = miniIconButton(R.drawable.ic_fullscreen, v -> toggleZoom(c.slot));
        c.ctrlStrip.addView(c.zoomButton);
        bottomOverlay.addView(c.ctrlStrip);

        c.sb = new SeekBar(this);
        PlayerUi.styleSeekBar(c.sb, index);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-1, -2);
        sLp.setMargins(d(4), 0, d(4), 0);
        c.sb.setLayoutParams(sLp);
        c.sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    mpSeekTo(c, progress);
                    int second = progress / 1000;
                    if (second != c.lastSeekSecond) {
                        c.lastSeekSecond = second;
                        String prefix = singleMode() ? "" : "第 " + (c.slot + 1) + " 路  ";
                        flashHud(prefix + PlayerUi.time(progress) + " / " + PlayerUi.time(sb.getMax()));
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                if (c.gestures != null) c.gestures.cancel();
                c.userSeeking = true;
                c.lastSeekSecond = -1;
                showControls();
                if (autoHide != null) ui.removeCallbacks(autoHide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                c.userSeeking = false;
                c.lastSeekSecond = -1;
                showControls();
            }
        });
        bottomOverlay.addView(c.sb);
        cell.addView(bottomOverlay);
        c.bottomOverlay = bottomOverlay;

        // 每路独立的手势提示，不占用全局亮度和音量提示。
        c.gestureTip = new TextView(this);
        c.gestureTip.setTextColor(PlayerUi.TEXT);
        c.gestureTip.setTextSize(16);
        c.gestureTip.setGravity(Gravity.CENTER);
        c.gestureTip.setPadding(d(12), d(8), d(12), d(8));
        GradientDrawable tipBg = new GradientDrawable();
        tipBg.setColor(0xD9181C24);
        tipBg.setCornerRadius(d(12));
        c.gestureTip.setBackground(tipBg);
        c.gestureTip.setVisibility(View.GONE);
        cell.addView(c.gestureTip,
                new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        // 仅调整控件排布，不重新挂载纹理视图，避免打断解码。
        cell.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            int width = r - l;
            if (width <= 0) return;
            updateCellControls(c, width);
            if (width != or - ol) applyCellChromeInsets();
        });
        bottomOverlay.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, or, ob) -> {
            if (playing && singleMode() && gestureCell() == c.slot
                    && (b - t != ob - ot)) {
                view.post(MainActivity.this::layoutSubtitle);
            }
        });

        // 手势层之外的空白区域仍保留点选入口。
        c.vv.setOnClickListener(v -> {
            Log.d(TAG, "tap#video cell=" + c.slot);
            onCellTap(c.slot);
        });

        // 视频之外的边角（格子内边距、空态占位、播放图标）也归到同一处理
        cell.setOnClickListener(v -> {
            Log.d(TAG, "tap#cell cell=" + c.slot);
            onCellTap(c.slot);
        });

        c.vv.setOnErrorListener((mp, what, extra) -> {
            if (c.stale || c.slot < 0 || c.slot >= cells.length || cells[c.slot] != c) return true;
            // 关键：先断开引用再报错。
            // MediaPlayer 进入 Error 态后，isPlaying()/getCurrentPosition() 全部抛
            // IllegalStateException；而 ticker 每 400ms 就会遍历 4 格摸一遍，
            // 不断开的话这一格会把另外 3 格也一起炸掉。
            c.channel.detach();
            c.mp = null;
            c.stale = true;
            c.boostOwner = null;
            c.pendingSpeedOwner = null;
            if (c.gestures != null) c.gestures.cancel();
            // WallVideoView 在分发错误前已经释放失败实例，无需再次停止。
            MediaItem src = c.current;
            String res = src == null || src.videoW <= 0
                    ? "" : ("\n" + src.videoW + "×" + src.videoH);
            String why = is4k(src)
                    ? "\n4K 并发解码实例不够"
                    : "\n解码器可能已被其他格占满";
            c.error.setText("解码失败" + res + why + "\nwhat=" + what + " extra=" + extra);
            c.error.setVisibility(View.VISIBLE);
            c.stateIcon.setVisibility(View.GONE);
            Log.e(TAG, "cell " + c.slot + " error what=" + what + " extra=" + extra
                    + " res=" + (src == null ? "?" : src.videoW + "x" + src.videoH)
                    + " file=" + c.name);
            updateCellChrome();
            maybeSuggestDegrade(c.slot);
            return true;
        });
        return cell;
    }

    // ---------------------------------------------------------- 单路控制

    /** 仅在当前视频的真实文件夹内循环，暂停、放大隐藏及准备中的窗口也占用视频。 */
    private MediaItem adjacentVideo(Cell source, int step) {
        MediaItem now = source.current;
        if (now == null || Prefs.parseFolders(prefs.excludedFolders()).containsKey(now.bucketId))
            return null;
        for (MediaFolder folder : folders) {
            if (folder.id != now.bucketId) continue;
            List<MediaItem> list = folder.items;
            int size = list.size();
            int start = 0;
            while (start < size && list.get(start).id != now.id) start++;
            if (start == size) return null;
            java.util.HashSet<Long> busy = new java.util.HashSet<>();
            for (int i = 0; i < assignedCount; i++) busy.add(cells[i].videoId);
            for (int k = 1; k < size; k++) {
                MediaItem item = list.get((start + size + step * k) % size);
                if (!busy.contains(item.id) && java.util.Objects.equals(now.relDir, item.relDir))
                    return item;
            }
        }
        return null;
    }

    // ------------------------------------------------- 独立窗口播放手势

    private PlayerGestureController createCellGestures(Cell c) {
        return new PlayerGestureController(c.tapCatcher, ui,
                new PlayerGestureController.Host() {
            @Override public boolean valid() {
                return playing && c.slot >= 0 && c.slot < assignedCount
                        && c.slot < cells.length && cells[c.slot] == c
                        && !c.userSeeking && (zoomed < 0 || zoomed == c.slot);
            }

            @Override public boolean solo() {
                return singleMode();
            }

            @Override public boolean secondary() {
                return zoomed < 0 && c.secondary;
            }

            @Override public void tap() {
                if (!valid()) return;
                if (singleMode()) toggleCell(c.slot);
                else onCellTap(c.slot);
            }

            @Override public void doubleTap() {
                if (!valid()) return;
                if (assignedCount > 1) {
                    toggleZoom(c.slot);
                } else if (c.mp != null) {
                    seekBy(c.slot, SEEK_STEP_MS);
                    flashHud("快进 10 秒");
                }
            }

            @Override public void edgeStart(float x, int width) {
                gStartXb = x;
                if (audioManager == null)
                    audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
                gStartValue = x < width / 2f ? currentBrightness()
                        : audioManager == null ? 0
                        : audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            }

            @Override public void edgeMove(View view, float dy) {
                if (audioManager != null || gStartXb < view.getWidth() / 2f)
                    onGestureMove(view, dy, view.getWidth());
            }

            @Override public void edgeEnd() {
                ui.removeCallbacks(hideHudTask);
                ui.postDelayed(hideHudTask, 500);
            }

            @Override public void swipe(int step) {
                if (valid()) swipeVideo(c.slot, c, step);
            }

            @Override public int duration() {
                return mpDuration(c);
            }

            @Override public int position() {
                return mpPosition(c);
            }

            @Override public void preview(int target, int duration, int delta) {
                if (!valid() || c.mp == null) return;
                String offset = (delta >= 0 ? "+" : "−")
                        + Math.round(Math.abs((long) delta) / 1000f) + " 秒";
                String text = PlayerUi.time(target) + " / " + PlayerUi.time(duration)
                        + "\n" + offset;
                showCellGestureTip(c, text);
            }

            @Override public void seek(int target) {
                if (!valid() || c.mp == null) return;
                int duration = mpDuration(c);
                if (duration <= 0) return;
                int position = Math.max(0, Math.min(duration, target));
                mpSeekTo(c, position);
                c.sb.setProgress(position);
                showControls();
            }

            @Override public void clearPreview() {
                hideCellGestureTip(c);
            }

            @Override public boolean canTransform() {
                return valid() && dragToken == null && c.mp != null && !c.stale;
            }

            @Override public void transform(float ratio, float oldX, float oldY, float x, float y) {
                if (!canTransform()) return;
                c.vv.gesture(ratio, oldX, oldY, x, y);
                showCellGestureTip(c, String.format(java.util.Locale.ROOT,
                        "%.2f×", c.vv.scaleFactor()));
            }

            @Override public void resetTransform() {
                if (!canTransform()) return;
                c.vv.setMode(WallVideoView.FIT);
                flashHud("第 " + (c.slot + 1) + " 路 · 已恢复默认画面");
            }

            @Override public boolean boost() {
                return valid() && beginTemporarySpeed(c);
            }

            @Override public void restoreSpeed() {
                endTemporarySpeed(c);
            }
        });
    }

    private void showCellGestureTip(Cell c, String text) {
        if (c.gestureTip == null) return;
        boolean small = c.tapCatcher.getWidth() < d(180);
        c.gestureTip.setTextSize(small ? 13 : 16);
        c.gestureTip.setText(text);
        c.gestureTip.setVisibility(View.VISIBLE);
    }

    private void hideCellGestureTip(Cell c) {
        if (c.gestureTip != null) c.gestureTip.setVisibility(View.GONE);
    }

    /** 仅改变正在播放的实例；暂不把长按结果写入永久设置。 */
    private boolean beginTemporarySpeed(Cell c) {
        if (c == null || c.stale || c.mp == null || !mpIsPlaying(c)
                || c.boostOwner != null || c.pendingSpeedOwner != null) return false;
        MediaPlayer player = c.mp;
        try {
            android.media.PlaybackParams params = player.getPlaybackParams();
            float original = params.getSpeed();
            if (!(original > 0f) || Float.isInfinite(original)) return false;
            if (!player.isPlaying()) return false;
            c.previousSpeed = original;
            float boost = Prefs.BOOSTS[prefs.boostIndex()];
            player.setPlaybackParams(params.setSpeed(boost));
            c.boostOwner = player;
            showCellGestureTip(c, "▶▶  " + boost + "×");
            return true;
        } catch (RuntimeException ex) {
            Log.w(TAG, "当前视频不支持临时倍速", ex);
            if (c.boostOwner != null) endTemporarySpeed(c);
            flashHud("当前视频不支持倍速");
            return false;
        }
    }

    /** 必须恢复同一个播放器，避免换片后修改新视频的速度。 */
    private void endTemporarySpeed(Cell c) {
        hideCellGestureTip(c);
        MediaPlayer owner = c.boostOwner;
        c.boostOwner = null;
        if (owner == null || owner != c.mp || c.stale) return;
        // 播放已结束或已暂停时，不能调用非零 setPlaybackParams：
        // Android 可能隐式启动播放器。延迟至用户主动播放时再恢复。
        c.pendingSpeedOwner = owner;
        if (mpIsPlaying(c)) restorePendingSpeed(c);
    }

    private void restorePendingSpeed(Cell c) {
        MediaPlayer owner = c.pendingSpeedOwner;
        if (owner == null || owner != c.mp || c.stale) return;
        try {
            owner.setPlaybackParams(owner.getPlaybackParams().setSpeed(c.previousSpeed));
            c.pendingSpeedOwner = null;
        } catch (RuntimeException ex) {
            Log.w(TAG, "恢复原倍速失败", ex);
            if (playing) flashHud("未能恢复原倍速");
        }
    }

    private final java.util.LinkedHashSet<String> recentWall = new java.util.LinkedHashSet<>();
    private final java.util.Random wallRandom = new java.util.Random();
    private int shuffleMode;
    private boolean shufflePosition;

    private void rememberWall(MediaItem item) {
        String key = item.sourceKey();
        recentWall.remove(key);
        recentWall.add(key);
        while (recentWall.size() > 64) recentWall.remove(recentWall.iterator().next());
    }

    private WallShuffle.Candidate localCandidate(MediaItem item, boolean favorite) {
        return new WallShuffle.Candidate(item.sourceKey(),
                "local:" + item.bucketId + ":" + item.relDir, favorite);
    }

    private android.widget.RadioGroup autoChoices(LinearLayout parent,String heading,
                                                   String[] labels,int selected) {
        TextView title=mixerText(heading,15,MUTED);
        title.setPadding(0,d(10),0,d(2));
        parent.addView(title);
        android.widget.RadioGroup group=new android.widget.RadioGroup(this);
        for (String label:labels) {
            android.widget.RadioButton option=new android.widget.RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(label);
            option.setTextSize(16);
            option.setMinHeight(d(44));
            group.addView(option);
        }
        group.check(group.getChildAt(selected).getId());
        parent.addView(group);
        return group;
    }

    private int autoChoice(android.widget.RadioGroup group) {
        return group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
    }

    private void autoPanel(Cell selected) {
        if (!playing || assignedCount==0 || windowProbePending) {
            if (playing) flashHud("正在选片，请稍后重试");
            return;
        }
        finishZoomWork();
        invalidatePlan();
        Cell owner=selected!=null ? selected : cells[zoomed>=0 ? zoomed : focused];
        Cell[] snapshot=java.util.Arrays.copyOf(cells,assignedCount);
        int slot=owner.slot;
        if (slot<0 || slot>=assignedCount || snapshot[slot]!=owner) return;
        int type=owner.policy.effective(prefs);
        LinearLayout box=new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20),d(6),d(20),d(8));
        boolean mixed=false;
        for (Cell other:snapshot) {
            if (other.shuffleLocked) continue;
            if (other.policy.effective(prefs)!=type
                    || other.policy.period(prefs)!=owner.policy.period(prefs)
                    || other.policy.source(shuffleMode)!=owner.policy.source(shuffleMode)
                    || other.policy.randomPosition(shufflePosition)!=owner.policy.randomPosition(shufflePosition)) {
                mixed=true;
                break;
            }
        }
        String hint=(mixed ? "各路设置不同。 " : "")+"第 "+(slot+1)+" 路："+owner.policy.label(prefs);
        if (owner.policy.exhausted) hint+="。无候选，请换来源后重新应用";
        if (singleMode() && abA>=0 && abB>abA) hint+="。A-B 循环期间不自动换片";
        if (owner.shuffleLocked) hint+="。已锁定，请先在窗口管理解锁";
        box.addView(mixerText(hint+"。面板打开时暂停计时。",15,MUTED));
        android.widget.RadioGroup scope=autoChoices(box,"应用范围",
                new String[]{"全部未锁定窗口","仅第 "+(slot+1)+" 路"},
                selected!=null || mixed || zoomed>=0 || assignedCount==1 ? 1 : 0);
        com.google.android.material.materialswitch.MaterialSwitch enabled =
                new com.google.android.material.materialswitch.MaterialSwitch(this);
        enabled.setText("启用自动换片");
        enabled.setTextSize(17);
        enabled.setMinHeight(d(50));
        enabled.setChecked(type>=WallPolicy.NEXT);
        box.addView(enabled,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout options=new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        box.addView(options);
        android.widget.RadioGroup method=autoChoices(options,"换片方式",
                new String[]{"定时随机","播完随机","播完顺序 · 同文件夹"},
                type==WallPolicy.NEXT ? 2 : type==WallPolicy.RANDOM ? 1 : 0);
        int[] seconds={owner.policy.period(prefs)};
        TextView interval=mixerText("",17,ACCENT);
        interval.setMinHeight(d(48));
        interval.setGravity(Gravity.CENTER);
        interval.setBackground(WallUi.ripple(this,CHIP,12,ACCENT));
        Runnable timeLabel=()->interval.setText("每 "+seconds[0]+" 秒换片   ▾");
        timeLabel.run();
        interval.setOnClickListener(v->WallPolicy.chooseSeconds(this,seconds[0],(t,n)->{
            seconds[0]=n;
            timeLabel.run();
        }));
        options.addView(interval,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout randomBox=new LinearLayout(this);
        randomBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(randomBox);
        android.widget.RadioGroup source=autoChoices(randomBox,"随机来源",
                Prefs.RANDOM_NAMES,owner.policy.source(shuffleMode));
        CheckBox position=new CheckBox(this);
        position.setText("随机起播位置");
        position.setChecked(owner.policy.randomPosition(shufflePosition));
        randomBox.addView(position);
        TextView note=mixerText("",14,MUTED);
        box.addView(note);
        Runnable sync=()->{
            boolean on=enabled.isChecked();
            options.setVisibility(on ? View.VISIBLE : View.GONE);
            interval.setVisibility(autoChoice(method)==0 ? View.VISIBLE : View.GONE);
            randomBox.setVisibility(on && autoChoice(method)==2 ? View.GONE : View.VISIBLE);
            note.setText(on ? "应用后覆盖所选范围的策略。暂停的视频不会自动起播。"
                    : "应用关闭仅停止自动换片，保留单片循环。只换一次不修改策略。");
        };
        sync.run();
        ScrollView scroll=new ScrollView(this);
        scroll.addView(box);
        androidx.appcompat.app.AlertDialog panel=new MaterialAlertDialogBuilder(this)
                .setTitle("自动换片").setView(scroll).setNegativeButton("取消",null)
                .setNeutralButton("随机一次",null).setPositiveButton("应用",null).create();
        panel.show();
        android.widget.Button once=panel.getButton(-3);
        Runnable toggleOnce=()->once.setVisibility(randomBox.getVisibility());
        toggleOnce.run();
        method.setOnCheckedChangeListener((v,id)->{ sync.run(); toggleOnce.run(); });
        enabled.setOnCheckedChangeListener((v,on)->{ sync.run(); toggleOnce.run(); });
        View.OnClickListener submit=v->{
            if (!playing || assignedCount!=snapshot.length || windowProbePending) {
                panel.dismiss(); return;
            }
            for (int i=0;i<assignedCount;i++) if (snapshot[i]!=cells[i]) {
                panel.dismiss(); toast("窗口已变化，请重新选择"); return;
            }
            boolean all=autoChoice(scope)==0;
            int count=0;
            for (Cell c:snapshot) if ((all || c==owner) && !c.shuffleLocked) count++;
            if (count==0) { toast("所选窗口已锁定，请先解锁"); return; }
            invalidatePlan();
            panel.dismiss();
            int src=autoChoice(source);
            if (v==once) {
                if (zoomed>=0) { restoreFromZoom(); finishZoomWork(); }
                shuffleWall(all ? -1 : slot,src,position.isChecked());
                return;
            }
            int next=new int[]{WallPolicy.TIMED,WallPolicy.RANDOM,WallPolicy.NEXT}[autoChoice(method)];
            for (Cell c:snapshot) {
                if ((!all && c!=owner) || c.shuffleLocked) continue;
                if (!enabled.isChecked() && !c.policy.automatic(prefs)) continue;
                boolean retryEnded = c.policy.exhausted && c.policy.waitingAtEnd;
                c.policy.configure(enabled.isChecked() ? next : WallPolicy.STOP,seconds[0]);
                if (enabled.isChecked() && retryEnded) c.policy.ended=true;
                if (enabled.isChecked() && next!=WallPolicy.NEXT)
                    c.policy.setSource(src,position.isChecked() ? 1 : 0);
                mpSetLooping(c,false);
            }
            showControls();
            scheduleWallSave();
            flashHud(enabled.isChecked() ? "已应用到 "+count+" 路 · "+WallPolicy.NAMES[next] : "已关闭所选范围自动换片");
        };
        once.setOnClickListener(submit);
        panel.getButton(-1).setOnClickListener(submit);
    }

    private void showShuffleOptions() {
        if (!canManageWindows()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(4), d(16), 0);
        android.widget.RadioGroup group = new android.widget.RadioGroup(this);
        String[] labels = {"各自所在文件夹", "全部本地视频", "本地收藏夹"};
        for (int i = 0; i < labels.length; i++) {
            android.widget.RadioButton option = new android.widget.RadioButton(this);
            option.setId(View.generateViewId());
            option.setText(labels[i]);
            option.setTextSize(17);
            option.setMinHeight(d(48));
            group.addView(option);
        }
        group.check(group.getChildAt(shuffleMode).getId());
        box.addView(group);
        android.widget.CheckBox position = new android.widget.CheckBox(this);
        position.setText("随机起播位置（本次忽略续播）");
        position.setTextSize(16);
        position.setChecked(shufflePosition);
        box.addView(position);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new MaterialAlertDialogBuilder(this).setTitle("刷新未锁定窗口")
                .setView(scroll).setNegativeButton("取消", null)
                .setPositiveButton("随机一次", (dialog, which) -> {
                    int selected = group.indexOfChild(group.findViewById(group.getCheckedRadioButtonId()));
                    if (selected < 0) return;
                    shuffleMode = selected;
                    shufflePosition = position.isChecked();
                    shuffleWall();
                }).show();
    }

    private static final int AUTO_STEP = 42;

    private void invalidatePlan() {
        ++planEpoch;
        planning = false;
        for (Cell c : cells) if (c != null) c.policy.last = 0;
    }

    private boolean canAdvance(Cell c) {
        return playing && playbackForeground && policyResumed && hasWindowFocus()
                && !windowProbePending && pendingZoomWork == null && dragToken == null
                && !dividers.dragging() && !c.shuffleLocked && !c.userSeeking
                && !c.gestures.busy() && c.boostOwner == null && !c.stale && c.mp != null
                && (zoomed < 0 || zoomed == c.slot)
                && !(singleMode() && abA >= 0 && abB > abA);
    }

    private void tickPolicies() {
        if (!playing || !policyResumed || assignedCount == 0 || planning) return;
        long now = android.os.SystemClock.elapsedRealtime();
        int[] due = new int[assignedCount];
        boolean any = false;
        for (int i=0; i<assignedCount; i++) {
            Cell c = cells[i];
            int type = c.policy.effective(prefs);
            if (type < WallPolicy.NEXT) continue;
            boolean allowed = canAdvance(c);
            if (c.policy.due(type, c.policy.period(prefs), now, allowed,
                    allowed && type == WallPolicy.TIMED && mpIsPlaying(c))) {
                due[i] = type;
                any = true;
            }
        }
        if (!any) return;

        // 先按文件夹顺序预留，再由随机选择器分配余下文件。后台只访问快照。
        Cell[] snapshot = java.util.Arrays.copyOf(cells, assignedCount);
        List<MediaItem> current = new ArrayList<>();
        for (Cell c : snapshot) current.add(c.current);
        List<MediaItem> library = new ArrayList<>(allItems);
        Map<Long,List<MediaItem>> dirs = new HashMap<>();
        for (int i=0; i<due.length; i++) if (due[i] == WallPolicy.NEXT) {
            long id = current.get(i).bucketId;
            if (!dirs.containsKey(id)) for (MediaFolder folder : folders) {
                if (folder.id == id) { dirs.put(id, new ArrayList<>(folder.items)); break; }
            }
        }
        java.util.Set<String> favorites = prefs.favoriteIds();
        java.util.Set<Long> hidden = Prefs.parseFolders(prefs.excludedFolders()).keySet();
        java.util.Set<String> recent = new java.util.HashSet<>(recentWall);
        int request = windowRequest, epoch = ++planEpoch;
        int[] sources = new int[due.length];
        boolean[] randomPositions = new boolean[due.length];
        for (int i=0;i<due.length;i++) {
            sources[i]=snapshot[i].policy.source(shuffleMode);
            randomPositions[i]=snapshot[i].policy.randomPosition(shufflePosition);
        }
        planning = true;
        pool.execute(() -> {
            MediaItem[] next = new MediaItem[due.length];
            java.util.Set<Long> reserved = new java.util.HashSet<>();
            List<WallShuffle.Candidate> occupied = new ArrayList<>();
            for (MediaItem item : current) {
                reserved.add(item.id);
                occupied.add(localCandidate(item,false));
            }
            boolean[] skip = new boolean[due.length];
            boolean needRandom = false;
            for (int i=0; i<due.length; i++) {
                skip[i] = due[i] < WallPolicy.RANDOM;
                needRandom |= !skip[i];
                if (due[i] != WallPolicy.NEXT) continue;
                MediaItem old = current.get(i);
                List<MediaItem> list = dirs.get(old.bucketId);
                if (list == null || hidden.contains(old.bucketId)) continue;
                int start = list.indexOf(old);
                if (start < 0) continue;
                for (int j=1; j<list.size(); j++) {
                    MediaItem it = list.get((start+j)%list.size());
                    if (java.util.Objects.equals(it.relDir,old.relDir) && reserved.add(it.id)) {
                        next[i] = it;
                        break;
                    }
                }
            }
            if (needRandom) {
                // 优先处理限制较多的文件夹和收藏夹，最后分配全库候选。
                for (int source : new int[]{WallShuffle.FOLDER,WallShuffle.FAVORITES,WallShuffle.LIBRARY}) {
                    boolean[] excluded = skip.clone();
                    boolean needed = false;
                    for (int i=0;i<due.length;i++) {
                        excluded[i] |= sources[i]!=source;
                        if (!excluded[i]) needed=true;
                    }
                    if (!needed) continue;
                    List<WallShuffle.Candidate> candidates = new ArrayList<>();
                    Map<String,MediaItem> lookup = new HashMap<>();
                    for (MediaItem it : library) {
                        if (reserved.contains(it.id) || hidden.contains(it.bucketId)) continue;
                        WallShuffle.Candidate candidate = localCandidate(it,
                                favorites.contains(Long.toString(it.id)));
                        candidates.add(candidate);
                        lookup.put(candidate.key,it);
                    }
                    Map<Integer,String> plan = WallShuffle.plan(candidates,occupied,
                            excluded,source,recent,wallRandom);
                    for (Map.Entry<Integer,String> e : plan.entrySet()) {
                        MediaItem chosen=lookup.get(e.getValue());
                        if (chosen!=null && reserved.add(chosen.id)) next[e.getKey()]=chosen;
                    }
                }
            }
            ui.post(() -> {
                if (epoch != planEpoch) return;
                planning = false;
                if (!playing || request != windowRequest || assignedCount != snapshot.length) return;
                for (int i=0; i<assignedCount; i++) if (snapshot[i] != cells[i]) return;
                boolean changed = false;
                for (int i=0; i<due.length; i++) {
                    Cell c = snapshot[i];
                    if (due[i] == 0 || !canAdvance(c) || c.policy.effective(prefs) != due[i]) continue;
                    if (!c.policy.ended && (due[i] != WallPolicy.TIMED || !mpIsPlaying(c)
                            || c.policy.elapsed < c.policy.period(prefs)*1000L)) continue;
                    if (next[i] == null) {
                        c.policy.waitingAtEnd = c.policy.ended;
                        c.policy.exhausted = true;
                        c.policy.ended = false;
                        flashHud("第 " + (i+1) + " 路无候选，点状态标签更换来源");
                        continue;
                    }
                    if (!changed) savePositions();
                    replacePlayingVideo(i,c,next[i],AUTO_STEP,true,
                            due[i] != WallPolicy.NEXT && randomPositions[i]);
                    changed |= cells[i] != c;
                }
                if (changed) {
                    applyCellChromeInsets();
                    syncSingleButtons();
                    updateCellChrome();
                    scheduleWallSave();
                }
            });
        });
    }

    private void shuffleWall() {
        shuffleWall(-1,shuffleMode,shufflePosition);
    }

    private void shuffleWall(int only,int mode,boolean randomPosition) {
        if (!canManageWindows() || windowProbePending) return;
        finishZoomWork();
        final Cell[] snapshot = java.util.Arrays.copyOf(cells, assignedCount);
        final boolean[] skip = new boolean[assignedCount];
        final List<WallShuffle.Candidate> current = new ArrayList<>();
        int eligible = 0;
        for (int i = 0; i < snapshot.length; i++) {
            Cell c = snapshot[i];
            if (c.current == null) return;
            current.add(localCandidate(c.current, false));
            skip[i] = (only>=0 && i!=only) || c.shuffleLocked || c.userSeeking || (c.mp == null && !c.stale);
            if (!skip[i]) eligible++;
        }
        if (eligible == 0) { flashHud("窗口均已锁定或正在加载"); return; }
        final int requested = eligible;
        final int request = ++windowRequest;

        final List<MediaItem> library = new ArrayList<>(allItems);
        final Map<Long,String> hidden = Prefs.parseFolders(prefs.excludedFolders());
        final java.util.Set<String> favorites = prefs.favoriteIds();
        final java.util.Set<String> recent = new java.util.HashSet<>(recentWall);
        windowProbePending = true;
        pool.execute(() -> {
            List<WallShuffle.Candidate> candidates = new ArrayList<>();
            Map<String,MediaItem> items = new HashMap<>();
            for (MediaItem it : library) {
                if (hidden.containsKey(it.bucketId)) continue;
                WallShuffle.Candidate candidate = localCandidate(it,
                        favorites.contains(Long.toString(it.id)));
                candidates.add(candidate);
                items.put(candidate.key, it);
            }
            Map<Integer,String> plan = WallShuffle.plan(candidates, current, skip, mode, recent, wallRandom);
            ui.post(() -> {
                if (request != windowRequest) return;
                windowProbePending = false;
                if (!canManageWindows() || snapshot.length != assignedCount) return;
                for (int i = 0; i < assignedCount; i++) if (cells[i] != snapshot[i]) return;
                if (plan.isEmpty()) { flashHud("没有其他符合条件的视频"); return; }
                savePositions();
                int changed = 0;
                for (Map.Entry<Integer,String> entry : plan.entrySet()) {
                    int i = entry.getKey();
                    Cell old = snapshot[i];
                    if (old.shuffleLocked || old.userSeeking || cells[i] != old) continue;
                    replacePlayingVideo(i, old, items.get(entry.getValue()), 0, true, randomPosition);
                    if (cells[i] != old) changed++;
                }
                applyCellChromeInsets();
                syncSingleButtons();
                updateCellChrome();
                scheduleWallSave();
                flashHud("随机刷新 " + changed + " / " + requested + " 路");
            });
        });
    }

    private void swipeVideo(int index, Cell old, int step) {
        if (!playing || index < 0 || index >= assignedCount || cells[index] != old || old.userSeeking) return;
        finishZoomWork();
        if (old.mp == null && !old.stale) {
            flashHud("视频加载中，请稍后再滑");
            return;
        }
        MediaItem next = adjacentVideo(old, step);
        if (next == null) {
            flashHud("同文件夹没有其他可切换的视频");
            return;
        }
        replacePlayingVideo(index, old, next, step);
    }

    private void replacePlayingVideo(int index, Cell old, MediaItem next, int step) {
        replacePlayingVideo(index, old, next, step, false, false);
    }

    private void replacePlayingVideo(int index, Cell old, MediaItem next, int step,
                                     boolean batch, boolean randomPosition) {
        if (dragToken != null) return;
        if (!playing || index < 0 || index >= assignedCount || cells[index] != old
                || next == null || old.userSeeking || videoOccupied(next.id)
                || Prefs.parseFolders(prefs.excludedFolders()).containsKey(next.bucketId)) return;
        if (grid.indexOfChild(old.root) < 0) return;
        ++windowRequest;
        windowProbePending = false;
        if (!batch) savePositions();
        if (singleMode()) {
            stopAsr();
            abA = abB = -1;
            subOn = false;
            subRaw = null;
            subSourceName = "";
            subCues.clear();
            subTexts.clear();
            subLabel.setVisibility(View.GONE);
        }
        // 新 Cell 隔离旧纹理播放器的迟到回调。
        Cell fresh = new Cell();
        fresh.resumeAfterSwipe = step == AUTO_STEP || mpIsPlaying(old);
        fresh.shuffleLocked = old.shuffleLocked;
        fresh.policy.copyFrom(old.policy);
        fresh.channel.copyLevels(old.channel);
        fresh.randomStart = randomPosition;
        fresh.preservePause = batch && old.mp != null && !fresh.resumeAfterSwipe;
        fresh.root = cellView(fresh, index);
        fresh.secondary = old.secondary;
        fresh.leftEdge = old.leftEdge;
        fresh.rightEdge = old.rightEdge;
        fresh.bottomEdge = old.bottomEdge;
        int position = grid.indexOfChild(old.root);
        if (position < 0) return;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                (FrameLayout.LayoutParams) old.root.getLayoutParams());
        selectedAudioTrack[index] = -1;
        cells[index] = fresh;
        old.reset();
        try { old.vv.suspend(); } catch (RuntimeException ignored) {}
        grid.removeViewAt(position);
        grid.addView(fresh.root, position, lp);
        updateCellControls(fresh, lp.width);
        assign(fresh, next, index);
        if (batch) return;
        scheduleWallSave();
        applyCellChromeInsets();
        syncSingleButtons();
        updateCellChrome();
        flashHud((step == 0 ? "已换源 · " : step > 0 ? "下一条 · " : "上一条 · ") + next.name);
    }

    /**
     * 点格子的语义：**只做"选中"，绝不改变播放状态。**
     *
     * 之前是"控制条收起时唤出控制条、控制条已显示时切播放/暂停"——
     * 于是想选中一格（比如切到「单路音频」后要指定哪格出声）时，
     * 手一抖就把它暂停了，也没法判断到底选中没有。
     * 现在点哪格就选哪格，控制条同时也唤出来；要暂停/播放请用格内那条的 ▶/‖ 键。
     */
    private void onCellTap(int index) {
        if (dragToken != null) return;
        if (!playing || index < 0 || index >= assignedCount) return;
        if (zoomed < 0 && prefs.layoutMode() == Prefs.LAYOUT_COMPOSITE
                && assignedCount >= 3 && cells[index].secondary) {
            for (int pos = 2; pos < assignedCount; pos++) {
                if (displayOrder[pos] == index) {
                    displayOrder[pos] = displayOrder[0];
                    displayOrder[0] = index;
                    applyLayoutMode(true);
                    break;
                }
            }
        }
        boolean changed = focused != index;
        focused = index;
        if (changed) {
            applyAudio(false);
            scheduleWallSave();
        }
        showControls();        // 每次交互都重置自动隐藏计时
        if (changed && prefs.audioMode() == Prefs.AUDIO_FOCUS) {
            toast("第 " + (index + 1) + (cells[index].channel.level == 0 ? " 路已静音" : " 路独听"));
        }
    }

    private void toggleCell(int index) {
        if (!playing || index < 0 || index >= assignedCount || index >= cells.length) return;
        Cell c = cells[index];
        if (c == null || c.mp == null) {
            applyAudio();
            updateCellChrome();
            showControls();
            return;
        }
        if (mpIsPlaying(c)) mpPause(c);
        else mpStart(c);
        applyAudio();
        updateCellChrome();
        showControls();
    }

    private void seekBy(int index, long deltaMs) {
        if (!playing || index < 0 || index >= assignedCount || index >= cells.length) return;
        Cell c = cells[index];
        if (c == null || c.mp == null) return;
        long target = mpPosition(c) + deltaMs;
        if (target < 0) target = 0;
        int duration = mpDuration(c);
        if (duration > 0 && target > duration) target = duration;
        mpSeekTo(c, (int) target);
        c.sb.setProgress((int) target);
        showControls();
    }

    // ---------------------------------------------------------- 放大为全屏

    /**
     * 把某一格放大到占满整个容器，或者从放大态还原。
     *
     * 放大时**其他几格是暂停、不是释放** —— 释放了再还原就得重新 prepare，
     * 那是几秒的黑屏；暂停只花一帧，而且位置都还在。
     * 还原时按放大前的播放状态把该起的起回来，不会把原本暂停的也一起放了。
     */
    private void toggleZoom(int index) {
        if (!playing || index < 0 || index >= assignedCount || index >= cells.length) return;
        if (zoomed >= 0) {
            restoreFromZoom();
            return;
        }
        finishZoomWork();
        Cell z = cells[index];
        if (z == null || z.mp == null) return;

        long started = android.os.SystemClock.uptimeMillis();
        zoomed = index;
        focused = index;
        java.util.Arrays.fill(wasPlayingBeforeZoom, false);
        // 先排目标画面，暂停操作留到布局提交之后。
        applyLayoutMode(true, true);
        scheduleZoomWork(index, started);
    }

    private long zoomGeneration;
    private Runnable pendingZoomWork;

    private void cancelZoomWork() {
        ++zoomGeneration;
        if (pendingZoomWork != null) ui.removeCallbacks(pendingZoomWork);
        pendingZoomWork = null;
    }

    private void finishZoomWork() {
        Runnable work = pendingZoomWork;
        if (work != null) {
            ui.removeCallbacks(work);
            work.run();
        }
    }

    private void scheduleZoomWork(int target, long started) {
        cancelZoomWork();
        final long generation = zoomGeneration;
        final Cell[] session = cells;
        pendingZoomWork = new Runnable() {
            @Override public void run() {
                if (pendingZoomWork != this || generation != zoomGeneration
                        || !playing || cells != session || zoomed != target) return;
                pendingZoomWork = null;
                Log.i(TAG, "zoom geometry target=" + target + " elapsed="
                        + (android.os.SystemClock.uptimeMillis() - started) + "ms");
                if (target >= 0) {
                    for (int i = 0; i < assignedCount; i++) {
                        if (i == target) continue;
                        Cell other = cells[i];
                        boolean running = mpIsPlaying(other);
                        wasPlayingBeforeZoom[i] = running || wasPlayingBeforeZoom[i];
                        if (running) mpPause(other);
                    }
                } else {
                    for (int i = 0; i < assignedCount; i++) {
                        if (wasPlayingBeforeZoom[i] && cells[i].mp != null)
                            mpStart(cells[i]);
                        wasPlayingBeforeZoom[i] = false;
                    }
                }
                syncQuickButtons();
                applyAudio(false);
                showControls();
                Log.i(TAG, "zoom settled target=" + target + " elapsed="
                        + (android.os.SystemClock.uptimeMillis() - started) + "ms");
            }
        };
        // 下一次绘制遍历完成后才执行播放器操作；超时兜底。
        Runnable work = pendingZoomWork;
        grid.postOnAnimation(() -> {
            if (pendingZoomWork == work) ui.post(work);
        });
        ui.postDelayed(work, 100);
    }

    private void restoreFromZoom() {
        if (zoomed < 0) return;
        long started = android.os.SystemClock.uptimeMillis();
        zoomed = -1;
        applyLayoutMode(true, true);
        scheduleZoomWork(-1, started);
    }

    // ------------------------------------------------- 单视频专属：手势 / A-B / 字幕

    /** 屏幕上是不是只有一路视频（只选了一个，或把某一路放大到全屏）。 */
    private boolean singleMode() {
        return assignedCount == 1 || (zoomed >= 0 && zoomed < cells.length);
    }

    /** 单视频手势作用的格子。 */
    private int gestureCell() {
        return (zoomed >= 0) ? zoomed : focused;
    }

    /**
     * 手势：左侧 20% 调亮度、右侧 20% 调音量。
     *
     * 用"滑动起点的那一侧"决定调什么，而不是跟随手指当前所在侧 ——
     * 手指滑到另一边时不应该中途换功能。
     * 行程按屏高的 60% 折算成满量程，太灵敏会一格就到底。
     */
    private void onGestureMove(android.view.View v, float dy, float width) {
        float frac = dy / (v.getHeight() * 0.6f);
        boolean left = gStartXb < width / 2f;
        if (left) {
            float val = clampf(gStartValue + frac, 0.02f, 1f);
            setWindowBrightness(val);
            showGestureHud("亮度", Math.round(val * 100));
            Log.d(TAG, "gesture brightness -> " + Math.round(val * 100) + "%");
        } else {
            if (audioManager == null) audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int want = Math.round(gStartValue + frac * max);
            want = Math.max(0, Math.min(max, want));
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, want, 0);
            showGestureHud("音量", max == 0 ? 0 : Math.round(want * 100f / max));
            Log.d(TAG, "gesture volume -> " + want + "/" + max);
        }
    }

    private static float clampf(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /** 当前这一格的亮度（0..1）。窗口没设过就取系统亮度当起点。 */
    private float currentBrightness() {
        float w = getWindow().getAttributes().screenBrightness;
        if (w >= 0) return w;
        try {
            int sys = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0.02f, sys / 255f);
        } catch (Throwable t) {
            return 0.5f;
        }
    }

    /** 只改本窗口的亮度，不动系统设置 —— 退出播放页时在 exitPlayMode 里还原。 */
    private void setWindowBrightness(float v) {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = v;
        getWindow().setAttributes(lp);
    }

    private void resetWindowBrightness() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        getWindow().setAttributes(lp);
    }

    /** 中间的提示浮层，滑完 700ms 自己消失。 */
    private void showGestureHud(String label, int percent) {
        flashHud(percent < 0 ? label : label + "  " + percent + "%");
    }

    private void flashHud(String text) {
        if (gestureHud == null) return;
        gestureHud.animate().cancel();
        gestureHud.setText(text);
        gestureHud.setVisibility(View.VISIBLE);
        gestureHud.setAlpha(1f);
        ui.removeCallbacks(hideHudTask);
        ui.postDelayed(hideHudTask, 700);
    }

    private final Runnable hideHudTask = () -> {
        if (gestureHud == null) return;
        gestureHud.animate().alpha(0f).setDuration(200)
                .withEndAction(() -> gestureHud.setVisibility(View.GONE)).start();
    };

    // -------------------------------------------------- A-B 循环

    /**
     * A-B 键：按一下从「未设」→「设了点 A」→「设了点 B，开始循环」→「清除」。
     * 状态直接画在键上（点亮/半亮），不另外弹窗。
     */
    private void cycleAb() {
        int idx = gestureCell();
        Cell c = (idx >= 0 && idx < cells.length) ? cells[idx] : null;
        if (c == null || c.mp == null) {
            toast("这一格还没有视频");
            return;
        }
        long pos = mpPosition(c);

        if (abA < 0) {
            abA = pos;
            abB = -1;
            toast("A 点已设：" + MediaFormatter.mmss(abA) + "（再按一次设 B 点）");
        } else if (abB < 0) {
            if (pos - abA < 1000) {
                toast("B 点要离 A 点至少 1 秒");
                return;
            }
            abB = pos;
            toast("循环 " + MediaFormatter.mmss(abA) + " – " + MediaFormatter.mmss(abB) + "（再按一次清除）");
        } else {
            abA = -1;
            abB = -1;
            toast("已清除 A-B 循环");
        }
        Log.i(TAG, "A-B 循环 -> a=" + abA + " b=" + abB);
        syncSingleButtons();
        showControls();
    }

    /** 由 ticker 调：越过 B 点就跳回 A 点。 */
    private void enforceAbLoop() {
        if (abA < 0 || abB <= abA || !playing) return;
        int idx = gestureCell();
        if (idx < 0 || idx >= cells.length) return;
        Cell c = cells[idx];
        if (c == null || c.mp == null || c.userSeeking || !mpIsPlaying(c)) return;
        if (mpPosition(c) >= abB) {
            Log.i(TAG, "A-B 回跳 " + abB + " -> " + abA);
            mpSeekTo(c, (int) abA);
        }
    }

    // -------------------------------------------------- 字幕

    /**
     * 字幕键：没加载过就去找 / 让用户选，加载过就在「显示 ⇄ 隐藏」之间切。
     *
     * **为什么是解析 SRT 而不是用 MediaPlayer 的定时文本轨**：
     * 内嵌字幕轨（mov_text / 3GPP）的字节格式因封装而异，要按格式分别解析；
     * 而实际用得到的场景九成是"视频旁边放一个同名 .srt"。自己解析 SRT 格式简单、
     * 完全可控，渲染也只是一个随播放位置更新的 TextView，不依赖任何播放器 API。
     */
    /**
     * 字幕键：打开字幕设置弹窗（开关 / 字号 / 编码）。
     *
     * 不再做成"点一下循环开关"—— 字号和编码也得能调，循环表达不了。
     */
    private void onSubtitleButton() {
        Log.i(TAG, "字幕键 -> 弹窗（已有 " + subCues.size() + " 条，on=" + subOn + "）");
        showSubtitleDialog();
        showControls();
    }

    /** 在媒体库里找"和这个视频同目录、同主文件名"的 .srt。找不到返回 null。 */
    private Uri findSiblingSrt(Cell c) {
        if (c.displayName == null || c.displayName.isEmpty()) return null;
        String base = c.displayName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        Cursor cur = null;
        try {
            // 这里只能查到 /storage/emulated/0 下、且已进媒体库的文件；
            // Android 13+ 只授了 READ_MEDIA_VIDEO 时基本查不到 —— 那就走手动选文件。
            cur = getContentResolver().query(
                    MediaStore.Files.getContentUri("external"),
                    new String[]{MediaStore.Files.FileColumns._ID,
                            MediaStore.Files.FileColumns.DISPLAY_NAME},
                    MediaStore.Files.FileColumns.DISPLAY_NAME + " LIKE ?",
                    new String[]{base + "%.srt"},
                    null);
            while (cur != null && cur.moveToNext()) {
                long id = cur.getLong(0);
                String name = cur.getString(1);
                if (name != null && name.equalsIgnoreCase(base + ".srt")) {
                    return Uri.withAppendedPath(
                            MediaStore.Files.getContentUri("external"), String.valueOf(id));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "找同名字幕失败", t);
        } finally {
            if (cur != null) cur.close();
        }
        return null;
    }

    private void pickSrtFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_PICK_SRT);
        } catch (Throwable t) {
            toast("这台设备没有可用的文件选择器");
        }
    }

    /**
     * 读入并解析 SRT。成功返回 true。
     *
     * **原始字节会留在内存里**（`subRaw`）—— 这样在弹窗里改字符编码时可以直接重新解码，
     * 不用再读一次文件，也不怕那个 URI 已经失效。
     */
    private boolean loadSrt(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            subRaw = readAll(in);
        } catch (Throwable t) {
            Log.w(TAG, "读字幕失败", t);
            toast("读不到这个字幕文件");
            return false;
        }
        return applySubtitleBytes();
    }

    /** 用当前编码偏好把 `subRaw` 解出来并解析。 */
    private boolean applySubtitleBytes() {
        if (subRaw == null || subRaw.length == 0) return false;
        String text = decodeSrt(subRaw);
        List<long[]> cues = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        try {
            SubtitleParser.parse(new BufferedReader(new java.io.StringReader(text)), cues, texts);
        } catch (Throwable t) {
            Log.w(TAG, "解析字幕失败", t);
            return false;
        }
        if (cues.isEmpty()) {
            toast("这个文件里没解析出字幕（只支持 .srt）");
            return false;
        }
        subCues.clear();
        subCues.addAll(cues);
        subTexts.clear();
        subTexts.addAll(texts);
        subOn = true;
        applySubtitleSize();
        syncSingleButtons();
        return true;
    }

    /**
     * 按偏好解码字幕字节。
     *
     * 自动档的判据是"UTF-8 解出来有没有替换字符" —— 中文 GBK 字节喂给 UTF-8 解码器
     * 几乎必然产生 U+FFFD，反过来正常的 UTF-8 不会。够用的启发式。
     * 另外顺手剥掉 BOM，否则第一条字幕会带个看不见的字符。
     */
    private String decodeSrt(byte[] raw) {
        String cs = prefs.subtitleCharset();
        String out = null;
        if (!cs.isEmpty()) {
            try {
                out = new String(raw, cs);
                Log.i(TAG, "字幕按指定编码 " + cs + " 解码");
            } catch (Throwable t) {
                Log.w(TAG, "按 " + cs + " 解码失败，改用自动", t);
            }
        }
        if (out == null) {
            String utf8 = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            if (utf8.indexOf('\uFFFD') < 0) {
                out = utf8;
            } else {
                try {
                    out = new String(raw, "GB18030");
                    Log.i(TAG, "字幕自动判定为 GB18030");
                } catch (Throwable t) {
                    out = utf8;
                }
            }
        }
        if (!out.isEmpty() && out.charAt(0) == '\uFEFF') out = out.substring(1);
        return out;
    }

    /** 把偏好里的字号应用到字幕层。 */
    private void applySubtitleSize() {
        if (subLabel != null) subLabel.setTextSize(prefs.subtitleSize());
    }

    // -------------------------------------------------- 字幕弹窗

    /** 字幕设置弹窗：开关 / 字号 / 编码。内容建一次，之后靠 chipRow 原地刷新。 */
    private void showSubtitleDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(4), d(20), d(4));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.addView(box, new ScrollView.LayoutParams(-1, -2));
        Dialog dlg = new MaterialAlertDialogBuilder(this)
                .setTitle("字幕")
                .setView(scroll)
                .setPositiveButton("完成", null)
                .create();
        fillSubtitleDialog(box, dlg);
        dlg.show();
    }

    private void fillSubtitleDialog(LinearLayout box, Dialog dlg) {
        int idx = gestureCell();
        Cell c = (idx >= 0 && idx < cells.length) ? cells[idx] : null;
        boolean hasVideo = c != null && c.mp != null;

        // 状态说明。加载完字幕之后文字会变，所以留着引用原地改
        final TextView info = new TextView(this);
        info.setTextColor(MUTED);
        info.setTextSize(14);
        Runnable syncInfo = () -> info.setText(subCues.isEmpty()
                ? (hasVideo ? "还没加载字幕。开启后会先找同名的 .srt，找不到再让你手动选。"
                            : "这一格还没有视频")
                : "已加载 " + subCues.size() + " 条"
                  + (subSourceName.isEmpty() ? "" : "（" + subSourceName + "）"));
        syncInfo.run();
        box.addView(info);

        box.addView(browseSection("开关"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"开启", "关闭"};
            }

            @Override
            public int selected() {
                return subOn ? 0 : 1;
            }
        }, i -> {
            if (i == 0) {
                if (!subCues.isEmpty()) {
                    subOn = true;
                    syncSingleButtons();
                } else {
                    // 还没加载过 —— 关掉弹窗再去加载/选文件，否则系统选择器会被压在下面
                    dlg.dismiss();
                    startSubtitleLoad();
                    return;
                }
            } else {
                subOn = false;
                if (subLabel != null) subLabel.setVisibility(View.GONE);
                syncSingleButtons();
            }
            syncInfo.run();
        }));

        box.addView(browseSection("文本大小"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"小", "标准", "大", "特大"};
            }

            @Override
            public int selected() {
                return subtitleSizeIndex();
            }
        }, i -> {
            prefs.setSubtitleSize(SUB_SIZES[i]);
            applySubtitleSize();
        }));

        box.addView(browseSection("字符编码"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return SUB_CHARSET_NAMES;
            }

            @Override
            public int selected() {
                String cur = prefs.subtitleCharset();
                for (int i = 0; i < SUB_CHARSETS.length; i++) {
                    if (SUB_CHARSETS[i].equalsIgnoreCase(cur)) return i;
                }
                return 0;
            }
        }, i -> {
            prefs.setSubtitleCharset(SUB_CHARSETS[i]);
            // 有原始字节就立刻按新编码重新解析 —— 不用重读文件
            if (subRaw != null && applySubtitleBytes()) {
                toast("按 " + SUB_CHARSET_NAMES[i] + " 重新解码，共 " + subCues.size() + " 条");
                syncInfo.run();
            }
        }));

        // ---------------- 实时字幕（语音识别）
        box.addView(browseSection("实时字幕（语音识别）"));

        final TextView asrInfo = new TextView(this);
        asrInfo.setTextColor(MUTED);
        asrInfo.setTextSize(14);
        final List<AsrModels.Model> asrModels = AsrModels.scan(this);
        Runnable syncAsrInfo = () -> {
            String line;
            if (asrModels.isEmpty()) {
                line = "没找到模型。用文件管理器把 .bin 放到 " + AsrModels.pathForDisplay(this);
            } else if (!prefs.asrEnabled()) {
                line = "已关闭 · 当前模型 " + currentAsrModelName();
            } else {
                String st = asrStatus.isEmpty() ? "已开启" : asrStatus;
                line = st + " · 已出 " + asrCues.size() + " 条";
            }
            asrInfo.setText(line);
        };
        syncAsrInfo.run();
        box.addView(asrInfo);

        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"开启", "关闭"};
            }

            @Override
            public int selected() {
                return prefs.asrEnabled() ? 0 : 1;
            }
        }, i -> {
            prefs.setAsrEnabled(i == 0);
            // 立刻生效 —— 不用退出播放页再进来
            stopAsr();
            if (i == 0) AsrWorker.releaseAll();
            syncAsr();
            syncAsrInfo.run();
            if (i == 0 && asrModels.isEmpty()) {
                toast("还没有识别模型，先去「设置 → 模型与性能」导入或放好 .bin");
            }
        }));

        if (!asrModels.isEmpty()) {
            box.addView(chipRow(new RowState() {
                @Override
                public String[] labels() {
                    List<AsrModels.Model> ms = AsrModels.scan(MainActivity.this);
                    String[] out = new String[ms.size()];
                    for (int i = 0; i < ms.size(); i++) out[i] = shortModelName(ms.get(i).name);
                    return out;
                }

                @Override
                public int selected() {
                    List<AsrModels.Model> ms = AsrModels.scan(MainActivity.this);
                    String cur = currentAsrModelName();
                    for (int i = 0; i < ms.size(); i++) {
                        if (ms.get(i).name.equals(cur)) return i;
                    }
                    return 0;
                }
            }, i -> {
                List<AsrModels.Model> ms = AsrModels.scan(MainActivity.this);
                if (i >= 0 && i < ms.size()) prefs.setAsrModel(ms.get(i).name);
                // 换模型必须放掉旧上下文，否则内存里会压着两套权重
                AsrWorker.releaseAll();
                stopAsr();
                syncAsr();
                syncAsrInfo.run();
            }));
        }

        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return AsrModels.LANG_NAMES;
            }

            @Override
            public int selected() {
                return asrLangIndex();
            }
        }, i -> {
            prefs.setAsrLanguage(AsrModels.LANGS[i]);
            AsrWorker.releaseAll();
            stopAsr();
            syncAsr();
            syncAsrInfo.run();
        }));

        // 翻译档位。Whisper 自带那档只能出英文；中文有两条路：在线接口 / 本地模型。
        box.addView(browseSection("翻译"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"原文", "英文\n(离线)", "中文\n(在线)", "中文\n(本地)"};
            }

            @Override
            public int selected() {
                return prefs.asrTranslateMode();
            }
        }, i -> {
            prefs.setAsrTranslateMode(i);
            if (i == Prefs.TR_API
                    && !new Translator(prefs.trBase(), prefs.trKey(),
                    prefs.trModel(), prefs.trTarget()).isConfigured()) {
                toast("先去「设置 → 字幕翻译 → 翻译接口」填端点和密钥");
            }
            if (i == Prefs.TR_LOCAL && AsrModels.scanMt(MainActivity.this).isEmpty()) {
                toast("先把 .gguf 放进 " + AsrModels.mtPathForDisplay(MainActivity.this));
            }
            // 翻译方式变了必须重跑，已出的字幕作废
            stopAsr();
            syncAsr();
            syncAsrInfo.run();
        }));

        // 批量生成：把当前这套字幕整片翻一遍，存成 .srt，下次直接加载。
        // 本地 7B 翻一句要 2–5 秒，整片得跑挺久 —— 所以做成"单独一次操作"，
        // 不跟实时字幕绑在一起。
        box.addView(browseSection("生成翻译字幕"));
        box.addView(chipRow(new RowState() {
            @Override
            public String[] labels() {
                return new String[]{"把当前字幕翻成中文并存成 .srt"};
            }

            @Override
            public int selected() {
                return 0;
            }
        }, i -> {
            dlg.dismiss();
            generateTranslatedSubtitle();
        }));

        TextView hint = new TextView(this);
        hint.setTextColor(MUTED);
        hint.setTextSize(14);
        hint.setText("中文乱码就换一个编码：简体多为 GB18030，繁体多为 BIG5。");
        hint.setPadding(0, d(8), 0, 0);
        box.addView(hint);
    }

    /** 字幕字号档位（sp）。 */
    private static final int[] SUB_SIZES = {13, 16, 20, 24};
    private static final String[] SUB_CHARSETS = {"", "UTF-8", "GB18030", "BIG5", "UTF-16"};
    private static final String[] SUB_CHARSET_NAMES =
            {"自动", "UTF-8", "GB18030", "BIG5", "UTF-16"};

    private int subtitleSizeIndex() {
        int cur = prefs.subtitleSize();
        for (int i = 0; i < SUB_SIZES.length; i++) {
            if (SUB_SIZES[i] == cur) return i;
        }
        return 1;
    }

    /** 找同名字幕 / 手动选。抽出来是因为弹窗和顶栏键都要用。 */
    private void startSubtitleLoad() {
        int idx = gestureCell();
        Cell c = (idx >= 0 && idx < cells.length) ? cells[idx] : null;
        if (c == null || c.mp == null) {
            toast("这一格还没有视频");
            return;
        }
        String remembered = subUriByVideo.get(c.videoId);
        if (remembered != null && loadSrt(Uri.parse(remembered))) {
            subSourceName = "上次选的字幕";
            return;
        }
        Uri auto = findSiblingSrt(c);
        Log.i(TAG, "找同名字幕(" + c.displayName + ") -> " + auto);
        if (auto != null && loadSrt(auto)) {
            subUriByVideo.put(c.videoId, auto.toString());
            subSourceName = c.displayName.replaceAll("\\.[^.]+$", "") + ".srt";
            return;
        }
        toast("没找到同名字幕，请手动选一个 .srt 文件");
        pickSrtFile();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > 8 * 1024 * 1024) break;   // 字幕不该有这么大，防呆
        }
        return bos.toByteArray();
    }

    /**
     * 解析 SRT 文本。格式：
     * <pre>
     * 1
     * 00:00:01,000 --> 00:00:04,000
     * 第一行
     * 第二行
     * （空行）
     * </pre>
     * 时间戳按"小时:分:秒,毫秒"解析；允许缺小时（少数工具会省）。容错优先：
     * 解析不出来的行直接跳过，不要因为一条脏数据丢掉整个字幕。
     */
    /**
     * 把字幕摆到**视频画面**的底边附近，而不是屏幕底边。
     *
     * 这是实测踩出来的：竖屏看 16:9 横屏片子时，画面只占屏幕中间一条 ——
     * 1432×3160 的格子里塞 3840×2160，缩放按宽度算，画面只有 1432×805，
     * 上下各留 1100 多像素的黑边。字幕如果按"屏幕底边往上 96dp"放，
     * 会落到画面下方 750px 的黑边里，离画面老远。
     *
     * 纹理视图始终铺满窗口，字幕按矩阵变换后可见画面底边定位。
     */
    private void layoutSubtitle() {
        if (subLabel == null || playView == null) return;
        int idx = gestureCell();
        if (idx < 0 || idx >= cells.length) return;
        Cell c = cells[idx];
        if (c == null || c.vv == null || c.vv.getHeight() <= 0) return;

        int[] vvLoc = new int[2];
        c.vv.getLocationInWindow(vvLoc);
        int[] pvLoc = new int[2];
        playView.getLocationInWindow(pvLoc);
        int vvBottom = vvLoc[1] - pvLoc[1] + c.vv.pictureBottom();

        // 贴画面底边往上一点点
        int clearance = playView.getHeight() - vvBottom + d(16);

        // 控制条显示时不能压住它 —— 两个约束取更靠上的那个
        if (controlsVisible && c.bottomOverlay != null && c.bottomOverlay.getHeight() > 0
                && c.bottomOverlay.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams blp =
                    (FrameLayout.LayoutParams) c.bottomOverlay.getLayoutParams();
            clearance = Math.max(clearance,
                    blp.bottomMargin + c.bottomOverlay.getHeight() + d(18));
        }

        if (!(subLabel.getLayoutParams() instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) subLabel.getLayoutParams();
        if (slp.bottomMargin != clearance) {
            slp.bottomMargin = clearance;
            subLabel.setLayoutParams(slp);
        }
    }

    /** 由 ticker 调：按当前播放位置换字幕文字。 */
    private void updateSubtitle() {
        if (!subOn || subLabel == null) return;
        int idx = gestureCell();
        if (idx < 0 || idx >= cells.length) return;
        Cell c = cells[idx];
        if (c == null || c.mp == null) return;
        if (!singleMode()) return;
        long pos = mpPosition(c);

        String want = null;

        // 有外挂/手选字幕就用它 —— 用户提供的永远优先于机器识别
        if (!subCues.isEmpty()) {
            for (int i = 0; i < subCues.size(); i++) {
                long[] r = subCues.get(i);
                if (pos >= r[0] && pos < r[1]) {
                    want = subTexts.get(i);
                    break;
                }
            }
        } else if (!asrCues.isEmpty()) {
            // 语音识别的结果。它是一段一段追加的，按时间找一下。
            for (AsrWorker.Cue cue : asrCues) {
                if (pos >= cue.startMs && pos < cue.endMs) {
                    want = cue.text;
                    break;
                }
            }
        }

        if (want == null) {
            subLabel.setVisibility(View.GONE);
        } else {
            subLabel.setText(want);
            subLabel.setVisibility(View.VISIBLE);
            layoutSubtitle();
        }
    }

    // -------------------------------------------------- 音轨（多语言配音）

    /**
     * 音轨 / 语言选择。只在单视频时给 —— 多路各自选音轨在四宫格里没意义，
     * 「全部出声」模式下几路放不同语言更是一团乱。
     *
     * `MediaPlayer.getTrackInfo()` 返回的是**所有类型**的轨道（视频/音频/字幕混在一个数组里），
     * 下标是全局的，所以选的时候要把原下标交回 `selectTrack()` —— 不能只数音频轨的第几条。
     */
    private void onAudioTrackButton() {
        int idx = gestureCell();
        Cell c = (idx >= 0 && idx < cells.length) ? cells[idx] : null;
        if (c == null || c.mp == null) {
            toast("这一格还没有视频");
            return;
        }
        MediaPlayer.TrackInfo[] infos;
        try {
            infos = c.mp.getTrackInfo();
        } catch (Throwable t) {
            Log.w(TAG, "取轨道信息失败", t);
            toast("这个播放器拿不到轨道信息");
            return;
        }
        if (infos == null || infos.length == 0) {
            toast("拿不到轨道信息");
            return;
        }

        final List<Integer> trackIdx = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        int ordinal = 0;
        for (int i = 0; i < infos.length; i++) {
            MediaPlayer.TrackInfo ti = infos[i];
            if (ti == null) continue;
            if (ti.getTrackType() != MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) continue;
            ordinal++;
            trackIdx.add(i);
            labels.add(describeAudioTrack(ti, ordinal));
        }
        Log.i(TAG, "音轨 " + labels.size() + " 条: " + labels);

        if (labels.isEmpty()) {
            toast("这个视频没有音频轨（或播放器没报出来）");
            return;
        }
        if (labels.size() == 1) {
            toast("只有一条音轨：" + labels.get(0));
            return;
        }

        int cur = selectedAudioTrack[idx];
        if (cur < 0) cur = trackIdx.get(0);      // 没手动选过就当作播放器默认（通常是第一条）

        final String[] items = new String[labels.size()];
        int checked = 0;
        for (int i = 0; i < labels.size(); i++) {
            items[i] = labels.get(i);
            if (trackIdx.get(i) == cur) checked = i;
        }
        final int[] map = new int[trackIdx.size()];
        for (int i = 0; i < trackIdx.size(); i++) map[i] = trackIdx.get(i);

        new MaterialAlertDialogBuilder(this)
                .setTitle("音轨")
                .setSingleChoiceItems(items, checked, (dlg, which) -> {
                    if (!playing || idx >= assignedCount || idx >= cells.length
                            || cells[idx] != c || c.stale || c.mp == null) {
                        dlg.dismiss();
                        return;
                    }
                    int track = map[which];
                    try {
                        c.mp.selectTrack(track);
                        selectedAudioTrack[idx] = track;
                        Log.i(TAG, "切到音轨 " + track + "（" + items[which] + "）");
                        toast("已切到：" + items[which]);
                    } catch (Throwable t) {
                        Log.w(TAG, "切音轨失败", t);
                        toast("切换失败：" + t.getClass().getSimpleName());
                    }
                    dlg.dismiss();
                    showControls();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 把一条音频轨描述成「音轨 1 · 日语 · flac · 2 声道」。 */
    private String describeAudioTrack(MediaPlayer.TrackInfo ti, int ordinal) {
        StringBuilder sb = new StringBuilder("音轨 ").append(ordinal);
        String lang = "";
        try {
            lang = ti.getLanguage();
        } catch (Throwable ignored) {
        }
        String name = langName(lang);
        if (!name.isEmpty()) sb.append(" · ").append(name);
        else if (lang != null && !lang.isEmpty() && !"und".equalsIgnoreCase(lang)) {
            sb.append(" · ").append(lang);
        }
        try {
            MediaFormat fmt = ti.getFormat();
            if (fmt != null) {
                String mime = fmt.getString(MediaFormat.KEY_MIME);
                if (mime != null) {
                    int slash = mime.indexOf('/');
                    sb.append(" · ").append(slash >= 0 ? mime.substring(slash + 1) : mime);
                }
                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    sb.append(" · ").append(fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                            .append(" 声道");
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /** ISO 639-2 三字母 → 中文。只列常见的，其余原样显示。 */
    private static String langName(String code) {
        if (code == null) return "";
        switch (code.toLowerCase(java.util.Locale.ROOT)) {
            case "jpn": return "日语";
            case "eng": return "英语";
            case "chi": case "zho": case "cmn": return "中文";
            case "yue": return "粤语";
            case "kor": return "韩语";
            case "fra": case "fre": return "法语";
            case "deu": case "ger": return "德语";
            case "spa": return "西班牙语";
            case "ita": return "意大利语";
            case "rus": return "俄语";
            case "por": return "葡萄牙语";
            case "tha": return "泰语";
            case "ara": return "阿拉伯语";
            case "hin": return "印地语";
            default: return "";
        }
    }

    // -------------------------------------------------- 语音识别（实时字幕）

    /**
     * 按当前状态决定识别线程该起还是该停。
     *
     * <p>只有"单视频 + 开了开关 + 找到了模型"才起。多路时一律停 ——
     * 四路同时跑 ASR 在手机上不现实（Whisper 一轮就吃满 4 个大核）。
     */
    private void syncAsr() {
        int idx = gestureCell();
        Cell c = (idx >= 0 && idx < cells.length) ? cells[idx] : null;
        boolean want = singleMode() && prefs.asrEnabled() && c != null && c.mp != null;
        Log.i(TAG, "syncAsr: single=" + singleMode() + " enabled=" + prefs.asrEnabled()
                + " cell=" + (c != null) + " mp=" + (c != null && c.mp != null)
                + " running=" + (asrWorker != null));

        if (!want) {
            stopAsr();
            return;
        }
        // 已经在为同一个视频跑了，别动（否则每次切排布都重新加载模型）
        if (asrWorker != null && asrForVideoId == c.videoId) return;

        AsrModels.Model model = prefs.asrModel().isEmpty()
                ? AsrModels.first(this)
                : AsrModels.find(this, prefs.asrModel());
        Log.i(TAG, "syncAsr: 模型=" + (model == null ? "无" : model.name));
        if (model == null) {
            stopAsr();
            asrStatus = "没找到识别模型";
            return;
        }

        stopAsr();
        asrCues.clear();
        subOn = true;                       // 识别出的字幕也走同一个字幕层
        asrForVideoId = c.videoId;
        asrStatus = "准备中…";
        long from = mpPosition(c);
        Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.videoId);
        asrWorker = new AsrWorker(this, uri, model.file,
                prefs.asrLanguage(),
                prefs.asrTranslateMode() == Prefs.TR_WHISPER_EN,
                buildTranslator(),
                prefs.asrThreads(), newAsrListener(++asrGeneration));
        asrWorker.start(from);
        Log.i(TAG, "ASR 启动: " + model.name + " @ " + from + "ms");
        applySubtitleSize();
    }

    private void stopAsr() {
        ++asrGeneration;
        if (asrWorker != null) {
            asrWorker.stop();
            asrWorker = null;
        }
        asrForVideoId = -1;
        restoreAsrLabel();
        if (!asrCues.isEmpty()) {
            asrCues.clear();
            if (subLabel != null && subCues.isEmpty()) subLabel.setVisibility(View.GONE);
        }
        asrStatus = "";
    }

    private int asrLangIndex() {
        return AsrModels.langIndex(prefs.asrLanguage());
    }

    /**
     * 按当前设置造翻译引擎。
     *
     * @return null 表示不翻译（原文 / Whisper 只出英文那档由 translate 布尔值管）
     */
    private TrEngine buildTranslator() {
        int mode = prefs.asrTranslateMode();

        if (mode == Prefs.TR_API) {
            if(!getSharedPreferences("network_opt_in",0).getBoolean("translation",false)){
                toast("请先在设置 → 字幕翻译中允许发送字幕文本");return null;
            }
            Translator t = new Translator(prefs.trBase(), prefs.trKey(),
                    prefs.trModel(), prefs.trTarget());
            if (!t.isConfigured()) {
                toast("翻译接口还没配好（设置 → 实时字幕 → 翻译接口）");
                return null;
            }
            return t;
        }

        if (mode == Prefs.TR_LOCAL) {
            AsrModels.Model m = prefs.mtModel().isEmpty()
                    ? AsrModels.firstMt(this)
                    : AsrModels.findMt(this, prefs.mtModel());
            if (m == null) {
                toast("还没有本地翻译模型。把 .gguf 放进 " + AsrModels.mtPathForDisplay(this));
                return null;
            }
            LocalMt lm = new LocalMt(m.file, prefs.mtThreads(), prefs.trTarget());
            if (!lm.isReady()) {
                toast("本地翻译模型加载失败：" + m.name);
                return null;
            }
            return lm;
        }
        return null;
    }

    /** 当前实际会用的模型名（没显式选过就是扫到的第一个）。 */
    private String currentAsrModelName() {
        List<AsrModels.Model> ms = AsrModels.scan(this);
        if (ms.isEmpty()) return "";
        String want = prefs.asrModel();
        if (!want.isEmpty()) {
            for (AsrModels.Model m : ms) {
                if (m.name.equals(want)) return m.name;
            }
        }
        return ms.get(0).name;
    }

    private static String shortModelName(String n) {
        return AsrModels.shortName(n);
    }

    /** 识别线程的回调。一律转回 UI 线程再动状态。 */
    private long asrGeneration;

    private AsrWorker.Listener newAsrListener(long generation) {
        return new AsrWorker.Listener() {
            @Override
            public void onCues(List<AsrWorker.Cue> cues) {
                ui.post(() -> {
                    if (generation != asrGeneration || asrWorker == null) return;
                    asrCues.addAll(cues);
                    updateSubtitle();
                });
            }

            @Override
            public void onStatus(String status) {
                ui.post(() -> {
                    if (generation != asrGeneration || asrWorker == null) return;
                    asrStatus = status;
                    showAsrStatusOnLabel();
                });
            }

            @Override
            public void onError(String message) {
                ui.post(() -> {
                    if (generation != asrGeneration || asrWorker == null) return;
                    asrStatus = "识别出错：" + message;
                    toast(asrStatus);
                    showAsrStatusOnLabel();
                });
            }
        };
    }

    /**
     * 把识别进度挂到格子已有的信息行上，不新加控件。
     * 第一次改写前先把原文存在 {@link #asrSavedLabel}，停掉时还原。
     */
    private void showAsrStatusOnLabel() {
        setChromeStatus("ASR " + asrStatus);
    }

    /** 往格子的信息行上挂一句状态（不新加控件）。 */
    private void setChromeStatus(String s) {
        int idx = gestureCell();
        if (idx < 0 || idx >= cells.length) return;
        Cell c = cells[idx];
        if (c == null) return;
        if (asrSavedLabel == null) asrSavedLabel = c.nameLabel.getText().toString();
        c.nameLabel.setText(asrSavedLabel + "  ·  " + s);
    }

    // -------------------------------------------------- 批量生成翻译字幕

    private volatile boolean subTrRunning;
    private volatile boolean subTrCancel;

    /**
     * 把当前字幕整片翻成中文，写成 .srt 后直接加载。
     *
     * <p>源字幕优先取**外挂 SRT**，没有就用**实时识别的结果**。
     *
     * <p>为什么单独做成一次批处理、而不是只做实时翻译：本地 7B 翻一句要 2–5 秒，
     * 整片几百句要跑很久 —— 当成"一次性任务，跑完存下来下次直接用"更诚实。
     * 反过来，正因为有了这个，实时翻译不开也不影响正常看片。
     */
    private boolean isSubtitleOwner(int index, Cell owner) {
        return playing && singleMode() && gestureCell() == index
                && index >= 0 && index < assignedCount && index < cells.length
                && cells[index] == owner && !owner.stale;
    }

    private void generateTranslatedSubtitle() {
        if (subTrRunning) {
            subTrCancel = true;
            toast("正在取消…");
            return;
        }

        final int ownerIndex = gestureCell();
        if (!playing || ownerIndex < 0 || ownerIndex >= assignedCount) return;
        final Cell owner = cells[ownerIndex];
        final String ownerName = owner.name;
        final List<long[]> times = new ArrayList<>();
        final List<String> texts = new ArrayList<>();
        if (!subCues.isEmpty()) {
            times.addAll(subCues);
            texts.addAll(subTexts);
        } else if (!asrCues.isEmpty()) {
            int i = 0;
            for (AsrWorker.Cue c : asrCues) {
                if (i++ >= 2000) break;         // 防呆：正常一部长片也就一两千条
                times.add(new long[]{c.startMs, c.endMs});
                texts.add(c.text);
            }
        }
        if (texts.isEmpty()) {
            toast("还没有字幕可翻：先加载字幕，或开着实时字幕看一段");
            return;
        }

        final TrEngine engine = buildTranslator();
        if (engine == null) {
            toast("先选一种翻译方式（英文 / 在线 / 本地）");
            return;
        }

        subTrRunning = true;
        subTrCancel = false;
        final int total = texts.size();
        toast("开始翻译 " + total + " 条字幕 —— 本地模型会比较慢，可以先去干别的");
        new Thread(() -> {
            List<String> out = new ArrayList<>(total);
            int changed = 0;
            try {
                for (int i = 0; i < total; i++) {
                    if (subTrCancel) break;
                    String src = texts.get(i);
                    String tr = engine.translate(src);
                    if (!tr.equals(src)) changed++;
                    out.add(tr);
                    if ((i + 1) % 10 == 0 || i + 1 == total) {
                        final int done = i + 1;
                        ui.post(() -> {
                            if (isSubtitleOwner(ownerIndex, owner))
                                setChromeStatus("翻译字幕 " + done + "/" + total);
                        });
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "批量翻译异常", t);
            } finally {
                engine.close();
                subTrRunning = false;
            }

            if (out.isEmpty()) {
                ui.post(() -> {
                    if (isSubtitleOwner(ownerIndex, owner)) restoreAsrLabel();
                    toast("一条都没翻出来");
                });
                return;
            }
            final boolean cancelled = subTrCancel;
            final int okCount = changed;
            try {
                java.io.File f = writeSrt(times.subList(0, out.size()), out, ownerName);
                ui.post(() -> {
                    if (isSubtitleOwner(ownerIndex, owner)) restoreAsrLabel();
                    toast(cancelled
                            ? "已取消，已翻的 " + okCount + " 条存成了 " + f.getName()
                            : "翻译完成 " + okCount + "/" + total + " 条 → " + f.getName());
                    if (isSubtitleOwner(ownerIndex, owner)) loadSrt(Uri.fromFile(f));
                });
            } catch (Throwable t) {
                Log.w(TAG, "写翻译字幕失败", t);
                ui.post(() -> {
                    if (isSubtitleOwner(ownerIndex, owner)) restoreAsrLabel();
                    toast("写文件失败：" + t.getMessage());
                });
            }
        }, "sub-translate").start();
    }

    /** 写成 srt，放在应用自己的目录里（不需要任何存储权限）。 */
    private java.io.File writeSrt(List<long[]> times, List<String> texts, String ownerName)
            throws java.io.IOException {
        java.io.File dir = new java.io.File(getFilesDir(), "subtitles");
        if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("建不出字幕目录");

        String base = ownerName == null || ownerName.isEmpty() ? "subtitle" : ownerName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        java.io.File f = new java.io.File(dir, base + ".zh.srt");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            long[] r = times.get(i);
            sb.append(i + 1).append('\n')
                    .append(SubtitleParser.formatTime(r[0])).append(" --> ").append(SubtitleParser.formatTime(r[1])).append('\n')
                    .append(texts.get(i)).append("\n\n");
        }
        try (java.io.FileWriter w = new java.io.FileWriter(f, false)) {
            w.write(sb.toString());
        }
        Log.i(TAG, "翻译字幕已写入 " + f.getAbsolutePath() + "（" + texts.size() + " 条）");
        return f;
    }

    private void restoreAsrLabel() {
        if (asrSavedLabel == null) return;
        int idx = gestureCell();
        if (idx >= 0 && idx < cells.length && cells[idx] != null) {
            cells[idx].nameLabel.setText(asrSavedLabel);
        }
        asrSavedLabel = null;
    }

    /** A-B / 字幕 / 音轨三个键只在单视频时出现，图标随状态变。 */
    private void syncSingleButtons() {
        if (abButton == null || subtitleButton == null || languageButton == null) return;
        boolean single = singleMode();
        abButton.setVisibility(single ? View.VISIBLE : View.GONE);
        subtitleButton.setVisibility(single ? View.VISIBLE : View.GONE);
        languageButton.setVisibility(single ? View.VISIBLE : View.GONE);
        if (!single) return;
        // A-B 三态：未设（暗）/ 只设了 A（半亮）/ 循环中（强调色）
        float alpha = (abA < 0) ? 0.5f : (abB < 0 ? 0.8f : 1f);
        abButton.setAlpha(alpha);
        abButton.setBackground(tintCircleBg(abB > abA ? PlayerUi.ACTIVE : OVER_VIDEO_CHIP));
        subtitleButton.setAlpha(subOn ? 1f : 0.5f);
        subtitleButton.setBackground(tintCircleBg(subOn ? PlayerUi.ACTIVE : OVER_VIDEO_CHIP));
        // 音轨键：默认（没手动选过）半亮，选过就点亮
        int gidx = gestureCell();
        boolean picked = gidx >= 0 && gidx < cells.length && selectedAudioTrack[gidx] >= 0;
        languageButton.setAlpha(picked ? 1f : 0.5f);
        languageButton.setBackground(tintCircleBg(picked ? PlayerUi.ACTIVE : OVER_VIDEO_CHIP));
    }

    private android.graphics.drawable.Drawable tintCircleBg(int color) {
        if(FinishUi.styled())return FinishUi.panel(this,color,16,true,false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(50 * dp);
        return bg;
    }

    // ------------------------------------------------------------ 排布模式

    private boolean usesTopOrder(int mode) {
        return assignedCount >= 3 && (mode == Prefs.LAYOUT_COMPOSITE
                || WallLayoutEngine.hasTopGrid(assignedCount, mode, prefs.fillScreen()));
    }

    private static boolean swapOrder(int[] order, int a, int b) {
        if (a == b) return false;
        int x = -1, y = -1;
        for (int i = 0; i < order.length; i++) {
            if (order[i] == a) x = i;
            if (order[i] == b) y = i;
        }
        if (x < 0 || y < 0) return false;
        order[x] = b;
        order[y] = a;
        return true;
    }

    private int[] retainOrder(int[] oldOrder, Cell[] previous, int oldCount,
                              List<Cell> keep, int capacity) {
        int[] result = new int[capacity];
        int pos = 0;
        for (int i = 0; i < oldCount; i++) {
            int next = keep.indexOf(previous[oldOrder[i]]);
            if (next >= 0) result[pos++] = next;
        }
        for (; pos < capacity; pos++) result[pos] = pos;
        return result;
    }

    private boolean startWindowDrag(Cell source) {
        if (dragToken != null || assignedCount < 2 || !liveOwner(source)
                || windowProbePending || source.userSeeking) return false;
        finishZoomWork();
        cancelPlayerGestures();
        showControls();
        if (autoHide != null) ui.removeCallbacks(autoHide);
        dragSource = source;
        dragToken = new Object();
        boolean started;
        try {
            started = source.badge.startDragAndDrop(
                    android.content.ClipData.newPlainText("VideoWall", ""),
                    new View.DragShadowBuilder(source.badge), dragToken, 0);
        } catch (RuntimeException ex) {
            started = false;
        }
        if (!started) {
            clearWindowDrag();
            showControls();
            return false;
        }
        source.root.setForeground(PlayerUi.frame(this, true));
        flashHud("第 " + (source.slot + 1) + " 路 · 拖到目标窗口交换");
        return true;
    }

    private Cell windowAt(float x, float y) {
        if (x < 0 || y < 0 || x >= grid.getWidth() || y >= grid.getHeight()) return null;
        for (int i = 0; i < assignedCount; i++) {
            Cell c = cells[i];
            if (c == dragSource || c.userSeeking || c.root.getVisibility() != View.VISIBLE) continue;
            if (x >= c.root.getLeft() && x < c.root.getRight()
                    && y >= c.root.getTop() && y < c.root.getBottom()) return c;
        }
        return null;
    }

    private void restoreWindowFrame(Cell c) {
        if (c != null && c.root != null)
            c.root.setForeground(c.highlighted ? PlayerUi.frame(this, true) : null);
    }

    private void markWindowTarget(Cell target) {
        if (target == dragTarget) return;
        restoreWindowFrame(dragTarget);
        dragTarget = target;
        if (target != null) {
            GradientDrawable frame = new GradientDrawable();
            frame.setColor(0x30285CB9);
            frame.setStroke(d(3), 0xFF8EDFCC);
            target.root.setForeground(frame);
            flashHud("第 " + (dragSource.slot + 1) + " 路 ↔ 第 " + (target.slot + 1) + " 路");
        }
    }

    private void clearWindowDrag() {
        if (dragToken == null) return;
        restoreWindowFrame(dragSource);
        restoreWindowFrame(dragTarget);
        dragTarget = dragSource = null;
        dragToken = null;
        if (autoHide != null && playing && prefs.hideTimeout() > 0) {
            ui.removeCallbacks(autoHide);
            ui.postDelayed(autoHide, prefs.hideTimeout());
        }
    }

    private boolean handleWindowDrag(View view, android.view.DragEvent event) {
        if (dragToken == null || event.getLocalState() != dragToken) return false;
        switch (event.getAction()) {
            case android.view.DragEvent.ACTION_DRAG_STARTED:
                return liveOwner(dragSource);
            case android.view.DragEvent.ACTION_DRAG_LOCATION:
                markWindowTarget(windowAt(event.getX(), event.getY()));
                return true;
            case android.view.DragEvent.ACTION_DRAG_EXITED:
                markWindowTarget(null);
                return true;
            case android.view.DragEvent.ACTION_DROP:
                Cell source = dragSource;
                Cell target = windowAt(event.getX(), event.getY());
                boolean valid = liveOwner(source) && liveOwner(target)
                        && source != target && !source.userSeeking;
                clearWindowDrag();
                if (!valid) return false;
                boolean top = usesTopOrder(prefs.layoutMode());
                if (!swapOrder(top ? displayOrder : flatOrder, source.slot, target.slot)) return false;
                if (top) manualTopOrder = true;
                grid.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
                applyLayoutMode(true);
                showControls();
                scheduleWallSave();
                flashHud("已交换第 " + (source.slot + 1) + "、" + (target.slot + 1) + " 路");
                return true;
            case android.view.DragEvent.ACTION_DRAG_ENDED:
                clearWindowDrag();
                return true;
            default:
                return true;
        }
    }

    /** 在每次进入播放时创建当前会话需要的窗口，不预建全部实验容量。 */
    private void createPlaybackCells(int active, List<MediaItem> sources) {
        grid.removeAllViews();
        int count = Math.max(4, active);
        cells = new Cell[count];
        wasPlayingBeforeZoom = new boolean[count];
        selectedAudioTrack = new int[count];
        java.util.Arrays.fill(selectedAudioTrack, -1);
        displayOrder = new int[count];
        flatOrder = new int[count];
        manualTopOrder = false;
        for (int i = 0; i < count; i++) flatOrder[i] = i;
        for (int i = 0; i < count; i++) {
            displayOrder[i] = i;
            Cell cell = new Cell();
            cells[i] = cell;
            cell.root = cellView(cell, i);
            cell.root.setVisibility(View.GONE);
            grid.addView(cell.root, new FrameLayout.LayoutParams(1, 1));
        }
        // 复合布局顺序为主屏、顶部、侧栏。固定顶部后，交换只涉及主屏和侧栏。
        if (active >= 3) {
            int top = 0;
            double best = Double.POSITIVE_INFINITY;
            for (int i = 0; i < active; i++) {
                MediaItem item = sources.get(i);
                if (item.videoH <= 0 || item.videoW <= item.videoH) continue;
                double score = Math.abs(Math.log((double) item.videoW / item.videoH * 9 / 16));
                if (score < best) {
                    best = score;
                    top = i;
                }
            }
            displayOrder[1] = top;
            int pos = 0;
            for (int i = 0; i < active; i++) {
                if (i == top) continue;
                if (pos == 1) pos++;
                displayOrder[pos++] = i;
            }
        }
        appliedLayoutSig = "";
    }

    /** 用整数矩形定位。交换主副屏时不移除正在播放的 VideoView。 */
    private void applyLayoutMode(boolean force) {
        applyLayoutMode(force, false);
    }

    private void applyLayoutMode(boolean force, boolean geometryOnly) {
        if (grid == null || cells.length == 0 || assignedCount == 0) return;
        int width = grid.getWidth();
        int height = grid.getHeight();
        if (width <= 0 || height <= 0) return;
        int mode = prefs.layoutMode();
        String sig = mode + "/" + assignedCount + "/" + width + "/" + height
                + "/" + prefs.fillScreen() + "/" + zoomed
                + "/" + java.util.Arrays.toString(displayOrder)
                + "/" + java.util.Arrays.toString(flatOrder);
        if (!force && sig.equals(appliedLayoutSig)) {
            syncQuickButtons();
            return;
        }
        if (!sig.equals(appliedLayoutSig)) cancelPlayerGestures();
        appliedLayoutSig = sig;
        int[] order = usesTopOrder(mode) ? displayOrder : flatOrder;
        if (WallLayoutEngine.hasTopGrid(assignedCount, mode, prefs.fillScreen())) {
            order = displayOrder.clone();
            order[0] = displayOrder[1];
            order[1] = displayOrder[0];
        }
        WallLayoutEngine.Plan plan = WallLayoutEngine.calculate(
                width, height, cells.length, assignedCount, mode,
                prefs.fillScreen(), zoomed, order);
        dividers.adjust(plan, width, height, assignedCount, mode, prefs.fillScreen(), zoomed);
        appliedCols = plan.columns;
        appliedRows = plan.rows;
        for (int i = 0; i < cells.length; i++) {
            Cell c = cells[i];
            WallLayoutEngine.Box box = plan.boxes[i];
            if (box == null) {
                if (zoomed >= 0 && i < assignedCount) {
                    // 保持 Surface 所在窗口可见，仅把非目标画面移到容器外。
                    // 避免 GONE 导致 VideoView 的 Surface 被销毁并重新 prepare。
                    c.root.setTranslationX(-(float) (width + Math.max(width, c.root.getWidth()) + 1));
                    c.root.setImportantForAccessibility(
                            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                } else {
                    c.root.setVisibility(View.GONE);
                }
                c.secondary = false;
                continue;
            }
            c.root.setTranslationX(0f);
            c.root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            c.secondary = box.secondary;
            c.leftEdge = box.x == 0;
            c.rightEdge = box.x + box.width == width;
            c.bottomEdge = box.y + box.height == height;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Math.max(1, box.width), Math.max(1, box.height), Gravity.TOP | Gravity.LEFT);
            lp.leftMargin = box.x;
            lp.topMargin = box.y;
            c.root.setLayoutParams(lp);
            c.root.setVisibility(View.VISIBLE);
            updateCellControls(c, box.width);
        }
        applyCellChromeInsets();
        if (!geometryOnly) {
            syncQuickButtons();
            updateCellChrome();
        }
    }

    /** 依据实际网格切换尺寸；不替换播放器、进度条或事件监听器。 */
    private void updateCellControls(Cell c, int width) {
        if (width <= 0 || c.ctrlStrip == null || c.sb == null) return;
        boolean compact = width < d(164);
        boolean large = appliedCols == 1 && appliedRows == 1 && width >= d(272);
        int mode = large ? 2 : compact ? 1 : 0;
        if (mode == c.controlSizeMode) return;
        c.controlSizeMode = mode;
        c.ctrlStrip.setOrientation(compact ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        c.ctrlStrip.setPadding(0, large ? d(6) : 0, 0, d(large ? 6 : 2));
        c.badge.setTextSize(large ? 16 : 13);
        c.nameLabel.setTextSize(large ? 16 : 13);
        for (int k = 0; k < c.ctrlStrip.getChildCount(); k++) {
            View child = c.ctrlStrip.getChildAt(k);
            boolean primary = child == c.toggleButton;
            int size = d(large ? (primary ? 60 : 52) : 36);
            int pad = d(large ? (primary ? 15 : 13) : 8);
            int gap = d(large ? 6 : 2);
            child.setPadding(pad, pad, pad, pad);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) child.getLayoutParams();
            lp.width = lp.height = size;
            lp.setMargins(compact ? 0 : gap, compact ? gap : 0,
                    compact ? 0 : gap, compact ? gap : 0);
            child.setLayoutParams(lp);
        }
        ViewGroup.LayoutParams bar = c.sb.getLayoutParams();
        bar.height = d(large ? 44 : 28);
        c.sb.setLayoutParams(bar);
    }

    /** 屏幕是否偏宽 —— 只用来决定「铺满时 2 路是左右还是上下」。 */
    private boolean wideScreen() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.widthPixels >= dm.heightPixels;
    }

    private void syncQuickButtons() {
        if (audioButton != null) {
            int mode = prefs.audioMode();
            audioButton.setContentDescription(Prefs.AUDIO_NAMES[mode] + "，点击切换，长按混音");
            audioButton.setImageResource(mode == Prefs.AUDIO_FOCUS || mode == Prefs.AUDIO_DUCK
                    ? R.drawable.ic_headset : R.drawable.ic_volume_up);
            audioButton.setAlpha(mode == Prefs.AUDIO_MUTE ? .45f : 1f);
            audioButton.setColorFilter(mode == Prefs.AUDIO_MUTE ? PlayerUi.ERROR
                    : mode == Prefs.AUDIO_MIX || mode == Prefs.AUDIO_DUCK ? PlayerUi.FOCUS : Color.WHITE);
        }
        if (layoutButton != null) {
            layoutButton.setImageResource(prefs.layoutMode() == Prefs.LAYOUT_ROW
                    ? R.drawable.ic_view_list : R.drawable.ic_view_grid);
        }
        // A-B / 字幕 / 音轨三个键的显隐也随排布变（只有单视频时出现）
        syncSingleButtons();
        // 排布 / 放大变了 —— 识别线程该起还是该停也跟着变
        syncAsr();
    }

    // ------------------------------------------------------------ 播放流程

    private void startPlayMode() {
        if (picked.isEmpty()) {
            toast("先选至少 1 个视频");
            return;
        }
        final List<MediaItem> want = new ArrayList<>(picked);
        final int request = ++prepareRequest;
        if (want.size() > EXPERIMENT_LIMIT) {
            toast("视频数量超出安全范围");
            return;
        }

        final boolean check = prefs.preflightCheck();
        if (!check && want.size() < 3) {
            enterPlayMode(want.size());
            return;
        }

        // 起播前先探一遍分辨率。4K 的并发解码实例是硬件硬限制
        // （Android CDD 最高一档也只保证 3 路 1080p + 3 路 4K），
        // 4 路里混了 4K 很可能有格子起不来 —— 与其让它默默失败，不如先讲清楚。
        pool.execute(() -> {
            for (MediaItem it : want) {
                if (!check) {
                    if (it.videoW <= 0 || it.videoH <= 0) probeDimensions(it);
                    continue;
                }
                probeMedia(it);
                // 探测结果只记日志，不再往弹窗里堆 —— 弹窗只留结论性提醒。
                // 要查细节看格子的信息标签，或设置里的诊断页。
                Log.i(TAG, "探测 " + it.name + "  " + it.videoW + "x" + it.videoH
                        + "  " + decodeLine(it));
            }
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (request != prepareRequest || playing || !want.equals(picked)) return;
                if (check && isRisky(want)) {
                    confirmRiskyPlayback(want);
                } else {
                    enterPlayMode(want.size());
                }
            });
        });
    }

    private void enterPlayMode(int n) {
        if (playing || n < 1 || n > picked.size() || n > EXPERIMENT_LIMIT) return;
        openWall(new ArrayList<>(picked.subList(0,n)), null, null);
    }

    private void openWall(List<MediaItem> sources, WallSession saved, List<Integer> kept) {
        int n=sources.size();
        if (playing || n<1 || n>EXPERIMENT_LIMIT) return;
        ++prepareRequest;
        for (Cell c : cells) c.reset();
        recentWall.clear();
        dividers.clearLayout();
        createPlaybackCells(n,sources);
        if (saved == null) {
            shuffleMode = prefs.randomSource();
            shufflePosition = prefs.randomPosition();
        }
        zoomed = -1;                      // 新的一轮播放从正常排布开始
        // 单视频专属状态也清一遍，免得上一轮的 A-B 点/字幕串到这一轮
        abA = -1;
        abB = -1;
        subCues.clear();
        subTexts.clear();
        subOn = false;
        for (int i = 0; i < cells.length; i++) selectedAudioTrack[i] = -1;
        resetWindowBrightness();

        assignedCount = n;
        focused = 0;
        if (saved!=null) {
            prefs.setLayoutMode(saved.layout);
            // 用户在设置页主动选择的全局静音不被旧会话解除。
            if (prefs.audioMode() != Prefs.AUDIO_MUTE) prefs.setAudioMode(saved.audio);
            prefs.setFillScreen(saved.fill);
            shuffleMode=saved.shuffle;
            shufflePosition=saved.random;
            focused=Math.max(0,kept.indexOf(saved.focus));
            flatOrder=saved.remap(saved.flat,kept);
            displayOrder=saved.remap(saved.top,kept);
            manualTopOrder=saved.manual && n>=3;
            if (n>=3 && kept.contains(saved.top[1]))
                swapOrder(displayOrder, displayOrder[1], kept.indexOf(saved.top[1]));
        }
        for (int i=0;i<n;i++) {
            Cell c=cells[i];
            if (saved!=null) {
                c.restored=saved.rows.get(kept.get(i));
                c.shuffleLocked=c.restored.locked;
                c.policy.configure(c.restored.policy,c.restored.interval);
                c.policy.setSource(c.restored.sourceOverride,c.restored.positionOverride);
                c.channel.level=c.restored.level;
                c.channel.audible=c.restored.audible;
                c.preservePause=!c.restored.running;
                c.resumeAfterSwipe=c.restored.running;
            }
            assign(c,sources.get(i),i);
        }
        lastWallSave=android.os.SystemClock.elapsedRealtime();
        degradeSuggested = false;
        playing = true;
        pickView.setVisibility(View.GONE);
        playView.setVisibility(View.VISIBLE);
        applyImmersive(true);
        applyKeepScreenOn();

        applyLayoutMode(true);
        applyAudio();
        updateCellChrome();
        showControls();
        startTicker();
        scheduleWallSave();
        if (!hintShown) {
            hintShown = true;
            toast("双指缩放或平移，双指轻点复位；长按编号交换窗口");
        }
        Log.i(TAG, "开始播放 " + n + " 路，排布="
                + prefs.layoutMode());
    }

    // ------------------------------------------------------- 分辨率预检

    /**
     * 读一格的显示分辨率（已按旋转角修正）以及平台会给它派哪个解码器。
     * 失败就把字段留成默认值，不影响起播。
     */
    private void probeDimensions(MediaItem it) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, it.uri());
            int w = intOf(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int h = intOf(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            int rot = intOf(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            if (rot == 90 || rot == 270) {
                int t = w;
                w = h;
                h = t;
            }
            it.videoW = w;
            it.videoH = h;
        } catch (Throwable ignored) {
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }

    }

    private void probeMedia(MediaItem it) {
        probeDimensions(it);
        // 编码格式 + 平台会选哪个解码器。
        // findDecoderForFormat() 走的是和 MediaPlayer 内部挑选同一套逻辑，
        // 所以这里拿到的名字有参考价值 —— 但注意：MediaPlayer 最终用哪个并不对外开放，
        // 只能说"按平台规则它应该选这个"，没法强制。
        //
        // MediaExtractor 没有 setDataSource(Context, Uri) 这个重载
        // （那个是 MediaMetadataRetriever 的），只能自己开 fd 喂进去。
        MediaExtractor ex = new MediaExtractor();
        ParcelFileDescriptor pfd = null;
        try {
            pfd = getContentResolver().openFileDescriptor(it.uri(), "r");
            if (pfd != null) {
                ex.setDataSource(pfd.getFileDescriptor());
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime == null || !mime.startsWith("video/")) continue;
                    it.videoMime = mime;
                    try {
                        MediaCodecList list = new MediaCodecList(MediaCodecList.REGULAR_CODECS);
                        String name = list.findDecoderForFormat(f);
                        it.videoDecoder = name == null ? "" : name;
                        if (name != null) {
                            for (MediaCodecInfo info : list.getCodecInfos()) {
                                if (!info.getName().equals(name)) continue;
                                it.videoDecoderMax =
                                        info.getCapabilitiesForType(mime).getMaxSupportedInstances();
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    break;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
            try {
                if (pfd != null) pfd.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 解码器是不是硬解（按命名惯例判断：OMX.google.* / c2.android.* 是软解）。 */
    private static boolean isHardwareDecoder(String name) {
        if (name == null || name.isEmpty()) return false;
        return !(name.startsWith("OMX.google") || name.startsWith("c2.android"));
    }

    /** 给界面用的短编码名。 */
    private static String shortCodec(String mime) {
        if (mime == null) return "";
        switch (mime) {
            case "video/avc":
                return "H.264";
            case "video/hevc":
                return "HEVC";
            case "video/vp9":
                return "VP9";
            case "video/av01":
                return "AV1";
            case "video/mp4v-es":
                return "MPEG-4";
            case "video/x-vnd.on2.vp8":
                return "VP8";
            default:
                return mime.startsWith("video/") ? mime.substring(6) : mime;
        }
    }

    /** 一行式的解码器描述，供预检弹窗与日志用。 */
    private static String decodeLine(MediaItem it) {
        if (it.videoDecoder.isEmpty()) return "解码器未知";
        return shortCodec(it.videoMime)
                + (isHardwareDecoder(it.videoDecoder) ? " 硬解" : " 软解")
                + "  " + it.videoDecoder
                + (it.videoDecoderMax > 0 ? "  max=" + it.videoDecoderMax : "");
    }

    /** 格子上的信息标签：文件名 + 分辨率 + 编码 + 硬解/软解。 */
    private static String labelOf(MediaItem it) {
        StringBuilder sb = new StringBuilder(it.name);
        if (it.videoW <= 0) return sb.toString();
        sb.append("   ").append(it.videoW).append('×').append(it.videoH);
        String codec = shortCodec(it.videoMime);
        if (!codec.isEmpty()) {
            sb.append("  ").append(codec);
            if (!it.videoDecoder.isEmpty()) {
                sb.append(isHardwareDecoder(it.videoDecoder) ? "·硬" : "·软");
            }
        }
        return sb.toString();
    }

    private static int intOf(String s) {
        if (s == null) return 0;
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static boolean is4k(MediaItem it) {
        if (it == null || it.videoW <= 0 || it.videoH <= 0) return false;
        return Math.min(it.videoW, it.videoH) >= 2000;
    }

    private static boolean is2k(MediaItem it) {
        if (it == null || it.videoW <= 0 || it.videoH <= 0) return false;
        return !is4k(it) && Math.min(it.videoW, it.videoH) >= 1300;
    }

    /** 有 4K 就必须先说明；4 路里有 2 路以上 2K 也值得提醒。 */
    private static boolean isRisky(List<MediaItem> items) {
        int n4k = 0;
        int n2k = 0;
        for (MediaItem it : items) {
            if (is4k(it)) n4k++;
            else if (is2k(it)) n2k++;
        }
        if (n4k > 0) return true;
        return n2k >= 2 && items.size() >= 4;
    }

    private void confirmRiskyPlayback(List<MediaItem> items) {
        // 不再逐个列出视频信息 —— 起播前看那一长串文件名/分辨率/解码器没什么用，
        // 只留结论性的文字提醒。要查细节可以看格子上的信息标签或诊断页。
        int n4k = 0;
        for (MediaItem it : items) {
            if (is4k(it)) n4k++;
        }

        StringBuilder sb = new StringBuilder();
        sb.append(n4k > 0
                ? "选中的视频里有 " + n4k + " 个 4K。手机的 4K 解码器通常只能同时开 1～2 个；\n"
                + "Android 兼容性定义里最高一档设备也只保证 3 路 1080p + 3 路 4K，\n"
                + "所以多路里混了 4K 时很可能有格子起不来。"
                : "选中的视频里有多个 2K 以上分辨率，并发解码压力较大，\n"
                + "可能有格子起不来。");
        sb.append("\n\n起不来的那一格会显示分辨率与错误码，");
        sb.append("届时可以一键降到 2 路，或者单独放大某一路来播。");

        // 「不再提醒」放在弹窗里，而不是只藏在设置页深处 ——
        // 用户第一次看到这个提醒时正是最想关掉它的时候。
        // 勾了就等于把设置里的「起播前检查分辨率」关掉，两处共用同一个偏好。
        CheckBox neverAsk = new CheckBox(this);
        neverAsk.setText("不再提醒（可在设置里重新打开）");
        neverAsk.setTextSize(13);
        neverAsk.setTextColor(MUTED);
        neverAsk.setPadding(d(4), d(6), d(4), 0);

        TextView body = new TextView(this);
        body.setText(sb.toString());
        body.setTextSize(13);
        body.setLineSpacing(0, 1.2f);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(20), d(8), d(20), 0);
        box.addView(body);
        box.addView(neverAsk);

        ScrollView sc = new ScrollView(this);
        sc.addView(box);

        new MaterialAlertDialogBuilder(this)
                .setTitle("性能提醒")
                .setView(sc)
                // 只留一个键。这是个说明性弹窗 —— 用户已经点了「开始播放」，
                // 这里问的只是"知道可能有格子起不来吗"，给三个选项反而是负担。
                // 想反悔直接返回键关掉即可。
                .setPositiveButton("继续播放", (d, w) -> {
                    rememberNoRemind(neverAsk.isChecked());
                    if (items.equals(picked)) enterPlayMode(items.size());
                })
                .show();
    }

    private void rememberNoRemind(boolean checked) {
        if (!checked) return;
        prefs.setPreflightCheck(false);
        toast("已关闭起播前检查，可在「设置 → 布局与画面」里重新打开");
    }

    /** 起不来之后的降级建议：留 2 路，把后两格让出来（解码器耗尽通常先打到后起播的格）。 */
    private void maybeSuggestDegrade(int cellIndex) {
        if (degradeSuggested || !playing || assignedCount < 3) return;
        int alive = 0;
        for (Cell c : cells) {
            if (c != null && c.mp != null) alive++;
        }
        if (alive < 2) return;
        degradeSuggested = true;

        MediaItem bad = cells[cellIndex].current;
        String res = bad == null || bad.videoW <= 0
                ? "" : "（" + bad.videoW + "×" + bad.videoH + "）";

        new MaterialAlertDialogBuilder(this)
                .setTitle("有一路解码失败")
                .setMessage("第 " + (cellIndex + 1) + " 格起不来" + res + "。\n"
                        + "现在还有 " + alive + " 路在播 —— 减少并发数量可能改善稳定性。\n\n"
                        + "要只保留前 2 路吗？")
                .setPositiveButton("保留 2 路", (d, w) -> degradeTo(2))
                .setNegativeButton("保留当前布局", null)
                .show();
    }

    // ------------------------------------------------- 动态窗口管理

    private boolean videoOccupied(long id) {
        for (int i = 0; i < assignedCount; i++) {
            if (cells[i].videoId == id) return true;
        }
        return false;
    }

    private boolean canManageWindows() {
        return playing && !isFinishing() && !isDestroyed()
                && assignedCount > 0 && zoomed < 0;
    }

    private Cell activeOwner(MediaItem item) {
        if (!canManageWindows() || item == null) return null;
        for (int i = 0; i < assignedCount; i++) {
            if (cells[i].current == item) return cells[i];
        }
        return null;
    }

    private boolean liveOwner(Cell owner) {
        return canManageWindows() && owner != null && owner.slot >= 0
                && owner.slot < assignedCount && cells[owner.slot] == owner;
    }

    private List<MediaItem> favoriteVideos(boolean excludePlaying) {
        java.util.Set<String> ids = prefs.favoriteIds();
        Map<Long, String> hidden = Prefs.parseFolders(prefs.excludedFolders());
        List<MediaItem> result = new ArrayList<>();
        for (MediaItem item : allItems) {
            if (ids.contains(Long.toString(item.id)) && !hidden.containsKey(item.bucketId)
                    && (!excludePlaying || !videoOccupied(item.id))) result.add(item);
        }
        return result;
    }

    private void showLibraryFavorites() {
        if (playing || loading) {
            toast("正在读取媒体库，请稍候");
            return;
        }
        List<MediaItem> items = favoriteVideos(false);
        if (items.isEmpty()) {
            toast("暂无收藏，可在窗口管理中右滑收藏视频");
            return;
        }
        new PreviewPanel(false, true, items, null, "我的收藏").show();
    }

    private void showWindowManager() {
        if (!canManageWindows()) return;
        finishZoomWork();
        cancelPlayerGestures();
        if (windowProbePending) {
            toast("正在读取视频信息，请稍候");
            return;
        }
        new PreviewPanel(true, false, null, null, "窗口管理").show();
    }

    /** 图文列表共用入口。列表行只携带视频身份，不持有易变化的槽位索引。 */
    private final class PreviewPanel implements VideoPreviewAdapter.Host {
        final boolean active, library;
        final List<MediaItem> source;
        final Cell replace;
        final String title;
        final VideoPreviewAdapter adapter;
        android.widget.ListView list;
        androidx.appcompat.app.AlertDialog dialog;
        boolean pickChanged;
        Cell pendingClose;
        TextView undo;
        final Runnable closeTimer = () -> {
            if (dialog != null && dialog.isShowing()) {
                commitClose();
                refresh();
            }
        };

        void commitClose() {
            ui.removeCallbacks(closeTimer);
            Cell owner = pendingClose;
            pendingClose = null;
            if (undo != null) undo.setVisibility(View.GONE);
            if (liveOwner(owner) && assignedCount > 1) removePlayingWindow(owner);
        }

        PreviewPanel(boolean active, boolean library, List<MediaItem> source,
                     Cell replace, String title) {
            this.active = active;
            this.library = library;
            this.source = source;
            this.replace = replace;
            this.title = title;
            adapter = new VideoPreviewAdapter(MainActivity.this, this, active,
                    TEXT_PRIMARY, MUTED, ACCENT, CARD, CHIP_ON);
        }

        void show() {
            LinearLayout box = new LinearLayout(MainActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(d(8), d(4), d(8), 0);
            TextView hint = new TextView(MainActivity.this);
            hint.setText(active ? "点预览换源 · 左滑关闭 · 右滑收藏"
                    : library ? "点击选择视频 · 右滑取消收藏" : "点击选择视频 · 右滑收藏");
            hint.setTextSize(14);
            hint.setTextColor(MUTED);
            hint.setPadding(d(12), d(6), d(12), d(10));
            box.addView(hint);
            if (active) {
                TextView shuffle = new TextView(MainActivity.this);
                shuffle.setText("随机换一批（仅一次）");
                shuffle.setGravity(Gravity.CENTER);
                shuffle.setTextColor(ACCENT);
                shuffle.setTextSize(16);
                shuffle.setMinHeight(d(48));
                shuffle.setBackground(WallUi.ripple(MainActivity.this, CHIP, 12, ACCENT));
                shuffle.setOnClickListener(v -> {
                    commitClose();
                    dialog.dismiss();
                    showShuffleOptions();
                });
                box.addView(shuffle);
            }
            undo = new TextView(MainActivity.this);
            undo.setTextSize(16);
            undo.setTextColor(ACCENT);
            undo.setMinHeight(d(48));
            undo.setGravity(Gravity.CENTER);
            undo.setVisibility(View.GONE);
            undo.setOnClickListener(v -> {
                ui.removeCallbacks(closeTimer);
                pendingClose = null;
                undo.setVisibility(View.GONE);
                refresh();
            });
            box.addView(undo);
            list = new android.widget.ListView(MainActivity.this);
            list.setDivider(null);
            list.setAdapter(adapter);
            int height = Math.min(d(480),
                    (int) (getResources().getDisplayMetrics().heightPixels * .52f));
            box.addView(list, new LinearLayout.LayoutParams(-1, height));
            MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(MainActivity.this)
                    .setTitle(title)
                    .setView(box)
                    .setNegativeButton(active || library ? "完成" : "返回", (d, w) -> {
                        if (active) commitClose();
                        if (!active && !library && canManageWindows()) chooseWindowFolder(replace);
                    });
            if (active) {
                builder.setPositiveButton("＋ 添加视频", (d, w) -> { commitClose(); chooseWindowFolder(null); });
                builder.setNeutralButton("收藏夹", (d, w) -> { commitClose(); showPlayingFavorites(null); });
            }
            dialog = builder.create();
            dialog.setOnCancelListener(d -> {
                if (active) commitClose();
            });
            dialog.setOnDismissListener(d -> {
                ui.removeCallbacks(closeTimer);
                pendingClose = null;
                if (library && pickChanged && !playing && !isDestroyed()) refreshPickUi();
            });
            dialog.show();
            refresh();
        }

        void refresh() {
            if (dialog == null || !dialog.isShowing()) return;
            List<VideoPreviewAdapter.Entry> rows = new ArrayList<>();
            java.util.Set<String> ids = prefs.favoriteIds();
            if (active) {
                if (!canManageWindows()) { dialog.dismiss(); return; }
                int visibleCount = assignedCount - (pendingClose == null ? 0 : 1);
                dialog.setTitle("窗口管理 · " + visibleCount + " 路");
                dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                        .setEnabled(visibleCount < EXPERIMENT_LIMIT);
                for (int i = 0; i < assignedCount; i++) {
                    Cell c = cells[i];
                    if (c.current == null || c == pendingClose) continue;
                    String status = c.stale ? "解码失败" : c.mp == null ? "加载中"
                            : mpIsPlaying(c) ? "播放中" : "已暂停";
                    String info = PlayerUi.time(mpPosition(c)) + " / "
                            + PlayerUi.time(c.mp == null ? c.current.durationMs : mpDuration(c))
                            + "\n" + status + (i == focused ? " · 当前" : "");
                    if (c.policy.exhausted) info += " · 无候选";
                    VideoPreviewAdapter.Entry row = new VideoPreviewAdapter.Entry(c.current,
                            (i + 1) + "  " + c.name, info, i == focused);
                    row.policy = c.policy.label(prefs);
                    if (c.policy.effective(prefs)>=WallPolicy.RANDOM)
                        row.policy += " · "+new String[]{"目录","全库","收藏"}[c.policy.source(shuffleMode)];
                    row.locked = c.shuffleLocked;
                    rows.add(row);
                }
            } else {
                for (MediaItem item : source) {
                    if (library && !ids.contains(Long.toString(item.id))) continue;
                    boolean chosen = library && picked.contains(item);
                    rows.add(new VideoPreviewAdapter.Entry(item, item.name,
                            PlayerUi.time(item.durationMs) + " · " + item.size
                            + (chosen ? " · 已选" : ""), chosen));
                }
            }
            if (rows.isEmpty()) {
                dialog.dismiss();
                toast("列表中已没有视频");
                return;
            }
            adapter.submit(rows, ids);
        }

        @Override public void thumbnail(MediaItem item, ImageView target) {
            if (prefs.showThumbnails()) loadThumb(item, target);
        }

        @Override public void open(MediaItem item) {
            if (!dialog.isShowing()) return;
            if (library) {
                if (playing || !allItems.contains(item)) return;
                togglePick(item);
                pickChanged = true;
                refresh();
                return;
            }
            if (!canManageWindows()) return;
            if (active) commitClose();
            dialog.dismiss();
            if (active) {
                Cell owner = activeOwner(item);
                if (owner != null) showWindowActions(owner);
            } else {
                prepareWindowVideo(item, replace);
            }
        }

        @Override public void quick(MediaItem item, int action) {
            if (!active || !dialog.isShowing()) return;
            Cell owner=activeOwner(item);
            if (owner==null) return;
            if (action==1) {
                owner.shuffleLocked=!owner.shuffleLocked;
                owner.policy.last=0;
                owner.policy.exhausted=owner.policy.ended=false;
                scheduleWallSave();
                refresh();
                return;
            }
            commitClose();
            dialog.dismiss();
            if (!liveOwner(owner)) return;
            if (action==0) autoPanel(owner);
            else if (action==2) chooseWindowFolder(owner);
            else showWindowActions(owner);
        }

        @Override public void favorite(MediaItem item) {
            if (!dialog.isShowing()) return;
            boolean added = prefs.toggleFavorite(item.id);
            toast(added ? "已收藏" : "已取消收藏");
            refresh();
        }

        @Override public void close(MediaItem item) {
            if (!active || !dialog.isShowing()) return;
            commitClose();
            Cell owner = activeOwner(item);
            if (owner == null) return;
            if (assignedCount <= 1) {
                refresh();
                toast("最后一路不能关闭，请使用返回键退出播放");
                return;
            }
            pendingClose = owner;
            undo.setText("第 " + (owner.slot + 1) + " 路将在 4 秒后关闭 · 撤销");
            undo.setVisibility(View.VISIBLE);
            ui.postDelayed(closeTimer, 4000);
            refresh();
        }
    }

    private void showPlayingFavorites(Cell replace) {
        if (!canManageWindows() || (replace != null && !liveOwner(replace))) return;
        if (replace == null && assignedCount >= EXPERIMENT_LIMIT) {
            toast("窗口已满，请选择某一路更换视频源");
            return;
        }
        List<MediaItem> list = favoriteVideos(true);
        if (list.isEmpty()) {
            toast("没有可用的收藏视频");
            return;
        }
        new PreviewPanel(false, false, list, replace,
                replace == null ? "收藏夹 · 添加视频" : "收藏夹 · 更换视频源").show();
    }

    private final ExecutorService borderWorker=Executors.newSingleThreadExecutor();
    private java.util.concurrent.Future<?> scanJob;
    private int scanEpoch;
    private void cancelScan(){
        scanEpoch++;if(scanJob!=null)scanJob.cancel(true);scanJob=null;
    }
    private void scanEdges(Cell cell){
        if(!playing||cell==null||cell.stale||cell.current==null||cell.mp==null){toast("请等待视频准备完成");return;}
        cancelScan();WallVideoView view=cell.vv;
        if(view.trimX()>0||view.trimY()>0){
            view.setMode(WallVideoView.FIT);scheduleWallSave();flashHud("已还原完整画面");return;
        }
        final MediaItem source=cell.current;int epoch=scanEpoch,revision=view.pictureRevision();
        flashHud("正在检测第 "+(cell.slot+1)+" 路黑边…");
        scanJob=borderWorker.submit(()->{
            float[] r=BarSampler.sample(getApplicationContext(),source);
            ui.post(()->{
                if(epoch!=scanEpoch||!playing||!playbackForeground||isDestroyed()||isFinishing()||cell.stale||cell.current!=source
                    ||view.pictureRevision()!=revision||cell.slot<0||cell.slot>=assignedCount||cells[cell.slot]!=cell)return;
                if(r==null||r[0]+r[1]==0){flashHud("未发现稳定黑边，保留原画面");return;}
                view.setMode(WallVideoView.FIT);view.trim(r[0],r[1]);scheduleWallSave();
                flashHud("已裁剪第 "+(cell.slot+1)+" 路 · 双指轻点还原");
            });
        });
    }
    private void showPictureMode(Cell owner) {
        if (!liveOwner(owner)) return;
        String[] names = {"适应窗口 · 保持原比例", "裁剪铺满 · 保持原比例",
                "拉伸铺满 · 允许变形", "恢复默认画面", owner.vv.trimX()+owner.vv.trimY()>0?"还原黑边":"智能检测黑边"};
        new MaterialAlertDialogBuilder(this)
                .setTitle("第 " + (owner.slot + 1) + " 路 · 画面比例")
                .setSingleChoiceItems(names, owner.vv.mode(), (dialog, which) -> {
                    dialog.dismiss();
                    if (!liveOwner(owner)) return;
                    if(which==4){scanEdges(owner);return;}
                    owner.vv.setMode(which == 3 ? WallVideoView.FIT : which);
                    if (singleMode()) layoutSubtitle();
                    showControls();
                    flashHud(names[which]);
                })
                .setNegativeButton("返回", (d, w) -> showWindowActions(owner))
                .show();
    }

    private void showWindowActions(Cell owner) {
        if (!liveOwner(owner)) return;
        boolean starred = prefs.favoriteIds().contains(Long.toString(owner.videoId));
        List<String> actions = new ArrayList<>();
        actions.add("选中窗口");
        actions.add("更换视频源");
        actions.add("从收藏夹换源");
        actions.add(starred ? "取消收藏" : "收藏视频");
        actions.add(owner.shuffleLocked ? "解除换片锁定" : "锁定窗口（暂停自动换片）");
        actions.add("画面比例与缩放");
        actions.add("播放策略 · " + owner.policy.label(prefs));
        if (assignedCount > 1) actions.add("关闭窗口（不删除文件）");
        new MaterialAlertDialogBuilder(this)
                .setTitle("第 " + (owner.slot + 1) + " 路 · " + owner.name)
                .setItems(actions.toArray(new String[0]), (dialog, which) -> {
                    if (!liveOwner(owner)) return;
                    switch (which) {
                        case 0:
                            focused = owner.slot;
                            applyAudio(false);
                            showControls();
                            break;
                        case 1: chooseWindowFolder(owner); break;
                        case 2: showPlayingFavorites(owner); break;
                        case 3:
                            prefs.toggleFavorite(owner.videoId);
                            showWindowManager();
                            break;
                        case 4:
                            scheduleWallSave();
                            owner.shuffleLocked = !owner.shuffleLocked;
                            owner.policy.last = 0;
                            owner.policy.ended = false;
                            owner.policy.exhausted = false;
                            showWindowManager();
                            break;
                        case 5:
                            showPictureMode(owner);
                            break;
                        case 6:
                            WallPolicy.choose(this, "第 " + (owner.slot + 1) + " 路 · 播放策略",
                                    owner.policy.mode, owner.policy.period(prefs), false, (type, seconds) -> {
                                if (!liveOwner(owner)) return;
                                owner.policy.configure(type, seconds);
                                if (type == WallPolicy.INHERIT) owner.policy.setSource(-1,-1);
                                mpSetLooping(owner, owner.policy.effective(prefs) == WallPolicy.LOOP);
                                scheduleWallSave();
                                showWindowManager();
                            });
                            break;
                        case 7:
                            removePlayingWindow(owner);
                            showWindowManager();
                            break;
                    }
                })
                .setNegativeButton("返回", (d, w) -> showWindowManager())
                .show();
    }

    private void chooseWindowFolder(Cell replace) {
        if (!canManageWindows() || (replace != null && !liveOwner(replace))) return;
        if (replace == null && assignedCount >= EXPERIMENT_LIMIT) {
            toast("最多同时选择 " + EXPERIMENT_LIMIT + " 路");
            return;
        }
        Map<Long, String> hidden = Prefs.parseFolders(prefs.excludedFolders());
        java.util.HashSet<Long> busy = new java.util.HashSet<>();
        for (int i = 0; i < assignedCount; i++) busy.add(cells[i].videoId);
        LinkedHashMap<String, List<MediaItem>> groups = new LinkedHashMap<>();
        for (MediaFolder folder : folders) {
            if (hidden.containsKey(folder.id)) continue;
            for (MediaItem item : folder.items) {
                if (busy.contains(item.id) || hidden.containsKey(item.bucketId)) continue;
                String dir = item.relDir == null || item.relDir.isEmpty()
                        ? folder.name : item.relDir;
                if (dir == null || dir.isEmpty()) dir = "未分类";
                List<MediaItem> list = groups.get(dir);
                if (list == null) {
                    list = new ArrayList<>();
                    groups.put(dir, list);
                }
                list.add(item);
            }
        }
        if (groups.isEmpty()) {
            toast("媒体库中没有其他可添加的视频");
            return;
        }
        List<String> dirs = new ArrayList<>(groups.keySet());
        String[] names = new String[dirs.size()];
        for (int i = 0; i < dirs.size(); i++) {
            String dir = dirs.get(i);
            names[i] = dir + "  ·  " + groups.get(dir).size() + " 个视频";
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(replace == null ? "添加视频 · 选择文件夹" : "换源 · 选择文件夹")
                .setItems(names, (dialog, which) -> {
                    if (!canManageWindows() || (replace != null && !liveOwner(replace))) return;
                    String name = dirs.get(which);
                    chooseWindowVideo(name, groups.get(name), replace);
                })
                .setNeutralButton("收藏夹", (d, w) -> showPlayingFavorites(replace))
                .setNegativeButton("返回", (dialog, which) -> showWindowManager())
                .show();
    }

    private void chooseWindowVideo(String folder, List<MediaItem> list, Cell replace) {
        if (!canManageWindows() || list == null || list.isEmpty()) return;
        new PreviewPanel(false, false, list, replace, folder).show();
    }

    private void prepareWindowVideo(MediaItem item, Cell replace) {
        if (!canManageWindows() || item == null || windowProbePending) return;
        if ((replace == null && assignedCount >= EXPERIMENT_LIMIT) || videoOccupied(item.id)) {
            toast("视频已在播放或窗口数量已达上限");
            return;
        }
        if (replace != null && !liveOwner(replace)) return;
        final int request = ++windowRequest;
        final Cell[] session = cells;
        final boolean check = prefs.preflightCheck();
        final List<MediaItem> candidates = new ArrayList<>();
        for (int i = 0; i < assignedCount; i++) if (cells[i] != replace) candidates.add(cells[i].current);
        candidates.add(item);
        windowProbePending = true;
        flashHud("正在读取视频信息");
        pool.execute(() -> {
            try {
                for (MediaItem media : candidates) {
                    if (media == null) continue;
                    if (check && media == item) probeMedia(media);
                    else if (media.videoW <= 0 || media.videoH <= 0) probeDimensions(media);
                }
            } catch (RuntimeException ex) {
                Log.w(TAG, "新增视频尺寸探测失败", ex);
            }
            ui.post(() -> {
                if (request != windowRequest) return;
                windowProbePending = false;
                if (!canManageWindows() || session != cells || videoOccupied(item.id)) return;
                if (check && isRisky(candidates)) {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("性能提醒")
                            .setMessage("本次选择可能超出设备的并发解码能力，是否继续？")
                            .setPositiveButton("继续", (d, w) -> {
                                if (request == windowRequest && session == cells)
                                    commitWindowSource(item, replace);
                            })
                            .setNegativeButton("取消", null)
                            .show();
                } else {
                    commitWindowSource(item, replace);
                }
            });
        });
    }

    private void commitWindowSource(MediaItem item, Cell replace) {
        if (!canManageWindows() || item == null || videoOccupied(item.id)) return;
        if (replace == null) {
            addPlayingWindow(item);
        } else if (liveOwner(replace)) {
            finishZoomWork();
            replacePlayingVideo(replace.slot, replace, item, 0);
        }
    }

    private void addPlayingWindow(MediaItem item) {
        if (!canManageWindows() || item == null || assignedCount >= EXPERIMENT_LIMIT
                || videoOccupied(item.id)
                || Prefs.parseFolders(prefs.excludedFolders()).containsKey(item.bucketId)) return;
        List<Cell> keep = new ArrayList<>();
        for (int i = 0; i < assignedCount; i++) keep.add(cells[i]);
        updatePlayingWindows(keep, item);
    }

    private void removePlayingWindow(Cell owner) {
        if (!canManageWindows() || owner == null || assignedCount <= 1
                || owner.slot < 0 || owner.slot >= assignedCount
                || cells[owner.slot] != owner) return;
        List<Cell> keep = new ArrayList<>();
        for (int i = 0; i < assignedCount; i++) {
            if (cells[i] != owner) keep.add(cells[i]);
        }
        updatePlayingWindows(keep, null);
    }

    /**
     * 主线程执行增减窗口：存活 Cell 不重新挂载，不重新 setVideoURI。
     * 原始 picked 列表只属于媒体库，播放中的会话按实际 Cell 独立维护。
     */
    private void updatePlayingWindows(List<Cell> keep, MediaItem addition) {
        int count = keep.size() + (addition == null ? 0 : 1);
        if (!canManageWindows() || count < 1 || count > EXPERIMENT_LIMIT) return;
        finishZoomWork();
        cancelZoomWork();
        cancelPlayerGestures();
        ++windowRequest;
        windowProbePending = false;
        savePositions();

        Cell[] previous = cells;
        int[] previousFlatOrder = flatOrder;
        int[] previousTopOrder = displayOrder;
        int previousCount = assignedCount;
        int[] previousTracks = selectedAudioTrack;
        Cell previousFocus = focused >= 0 && focused < assignedCount
                ? previous[focused] : null;
        Cell previousMain = assignedCount >= 3 ? previous[displayOrder[0]] : null;
        Cell previousTop = assignedCount >= 3 ? previous[displayOrder[1]] : null;

        // 防止单路字幕、识别任务和 A-B 区间串到其他视频。
        stopAsr();
        abA = abB = -1;
        subOn = false;
        subRaw = null;
        subSourceName = "";
        subCues.clear();
        subTexts.clear();
        subLabel.setVisibility(View.GONE);

        int capacity = Math.max(4, count);
        Cell[] next = new Cell[capacity];
        int[] tracks = new int[capacity];
        java.util.Arrays.fill(tracks, -1);
        for (int i = 0; i < keep.size(); i++) {
            Cell c = keep.get(i);
            next[i] = c;
            tracks[i] = previousTracks[c.slot];
        }

        for (Cell old : previous) {
            if (old == null || keep.contains(old)) continue;
            old.reset();
            try { old.vv.suspend(); } catch (RuntimeException ignored) {}
            grid.removeView(old.root);
            old.slot = -1;
        }

        cells = next;
        selectedAudioTrack = tracks;
        wasPlayingBeforeZoom = new boolean[capacity];
        assignedCount = count;
        zoomed = -1;
        focused = Math.max(0, keep.indexOf(previousFocus));
        displayOrder = new int[capacity];

        for (int i = 0; i < capacity; i++) {
            displayOrder[i] = i;
            Cell c = cells[i];
            if (c == null) {
                c = new Cell();
                cells[i] = c;
                c.root = cellView(c, i);
                c.root.setVisibility(View.GONE);
                grid.addView(c.root, new FrameLayout.LayoutParams(1, 1));
            }
            c.slot = i;
            c.badge.setText(String.valueOf(i + 1));
            c.sb.setContentDescription("第 " + (i + 1) + " 路播放进度");
        }

        if (addition != null) {
            Cell fresh = cells[count - 1];
            assign(fresh, addition, count - 1);
        }

        flatOrder = retainOrder(previousFlatOrder, previous, previousCount, keep, capacity);
        if (manualTopOrder && count >= 3 && previousCount >= 3) {
            displayOrder = retainOrder(previousTopOrder, previous, previousCount, keep, capacity);
            // 移除主屏时，尽量不让原顶部视频掉到主屏位置。
            if (previousTop != null && keep.contains(previousTop))
                swapOrder(displayOrder, displayOrder[1], previousTop.slot);
        } else {
            manualTopOrder = false;
            rebuildPlayingOrder(previousMain, previousTop);
        }
        appliedLayoutSig = "";
        degradeSuggested = false;
        applyLayoutMode(true);
        applyAudio(false);
        showControls();
        scheduleWallSave();
        flashHud((addition == null ? "已移除窗口" : "已添加视频")
                + " · 当前 " + count + " 路");
    }

    /** 优先保留手动选择的主屏，顶部优先选择最接近 16:9 的横屏视频。 */
    private void rebuildPlayingOrder(Cell previousMain, Cell previousTop) {
        if (assignedCount < 3) return;
        int top = previousTop != null && previousTop.slot >= 0
                && previousTop.slot < assignedCount
                && cells[previousTop.slot] == previousTop ? previousTop.slot : 0;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < assignedCount; i++) {
            MediaItem item = cells[i].current;
            if (item == null || item.videoH <= 0 || item.videoW <= item.videoH) continue;
            double score = Math.abs(Math.log((double) item.videoW / item.videoH * 9 / 16));
            if (score < best || (score == best && cells[i] == previousTop)) {
                best = score;
                top = i;
            }
        }
        int main = previousMain == null ? -1 : previousMain.slot;
        if (main < 0 || main >= assignedCount || cells[main] != previousMain || main == top)
            main = top == 0 ? 1 : 0;
        displayOrder[0] = main;
        displayOrder[1] = top;
        int pos = 2;
        for (int i = 0; i < assignedCount; i++) {
            if (i != main && i != top) displayOrder[pos++] = i;
        }
    }

    private void degradeTo(int n) {
        if (!playing || n < 1 || n >= assignedCount) return;
        if (zoomed >= 0) restoreFromZoom();
        finishZoomWork();
        List<Cell> keep = new ArrayList<>();
        for (int i = 0; i < n; i++) keep.add(cells[i]);
        updatePlayingWindows(keep, null);
    }

    private void exitPlayMode() {
        cancelScan();
        invalidatePlan();
        saveWall();
        dividers.clearLayout();
        ++windowRequest;
        windowProbePending = false;
        cancelZoomWork();
        cancelPlayerGestures();
        ++prepareRequest;
        playing = false;
        zoomed = -1;
        stopAsr();
        abA = -1;
        abB = -1;
        subCues.clear();
        subTexts.clear();
        subOn = false;
        if (subLabel != null) subLabel.setVisibility(View.GONE);
        ui.removeCallbacks(hideHudTask);
        if (gestureHud != null) {
            gestureHud.animate().cancel();
            gestureHud.setVisibility(View.GONE);
        }
        // 播放时改的是**本窗口**的亮度，退回选择页要还原，
        // 否则那个"调暗"会一直留在选择页上
        resetWindowBrightness();
        savePositions();                 // 必须在 reset() 之前 —— reset 会把 c.mp 置空
        for (Cell c : cells) c.reset();
        grid.removeAllViews();
        cells = new Cell[0];
        displayOrder = new int[0];
        flatOrder = new int[0];
        manualTopOrder = false;
        selectedAudioTrack = new int[0];
        wasPlayingBeforeZoom = new boolean[0];
        assignedCount = 0;
        appliedLayoutSig = "";
        applyKeepScreenOn();
        applyImmersive(false);
        playView.setVisibility(View.GONE);
        pickView.setVisibility(View.VISIBLE);
        if (ticker != null) ui.removeCallbacks(ticker);
        if (autoHide != null) ui.removeCallbacks(autoHide);
        updateResumeWall();
        // 选片页只是隐藏，保留当前目录、展开节点和滚动位置。
    }

    private void assign(Cell c, MediaItem it, int index) {
        c.slot = index;
        c.current = it;
        rememberWall(it);
        c.name = it.name;
        c.videoId = it.id;
        c.displayName = it.name;
        c.badge.setText(String.valueOf(index + 1));
        c.nameLabel.setText(labelOf(it));
        c.error.setVisibility(View.GONE);
        c.placeholder.setVisibility(View.GONE);
        c.sb.setProgress(0);

        c.stale = false;                      // 这一格重新启用
        c.vv.setOnPreparedListener(mp -> {
            if (c.stale || c.slot < 0 || c.slot >= cells.length || cells[c.slot] != c) {
                // 迟到的就绪回调：这一格在 prepare 期间已经被 reset 过了
                // （用户退出了播放，或者换了别的视频）。
                // 绝不能走下面的 start() —— 否则就是一个"看不见、也停不掉"的播放器。
                // 交给 VideoView 自己收尾即可。
                Log.i(TAG, "cell " + c.slot + " 迟到的就绪回调，丢弃");
                ui.post(() -> {
                    try {
                        c.vv.stopPlayback();
                    } catch (Throwable ignored) {
                    }
                });
                return;
            }
            if (c.gestures != null) c.gestures.cancel();
            if (c.pendingSpeedOwner != mp) c.pendingSpeedOwner = null;
            c.mp = mp;
            c.sb.setMax(Math.max(1, mpDuration(c)));
            mpSetLooping(c, c.policy.effective(prefs) == WallPolicy.LOOP);

            // 「继续播放」：把这一路拉回上次看到的位置。
            // 判据和写入端一致 —— 太靠近结尾就当作已看完，从头开始。
            if (c.restored!=null) {
                int duration=mpDuration(c);
                int pos=c.restored.position;
                if (duration>0) pos=Math.min(pos,duration-1);
                if (pos>0) mpSeekTo(c,pos);
                c.sb.setProgress(pos);
                c.restored=null;
            } else if (c.randomStart) {
                c.randomStart = false;
                int offset = WallShuffle.startMs(mpDuration(c), wallRandom);
                if (offset > 0) mpSeekTo(c, offset);
            } else if (prefs.startMode() == Prefs.START_RESUME) {
                Long saved = Prefs.parseNumbers(prefs.resumePositions()).get(it.id);
                int dur = mpDuration(c);
                if (saved != null && saved > 2000 && (dur <= 0 || saved < dur - 3000)) {
                    mpSeekTo(c, saved.intValue());
                    c.sb.setProgress(saved.intValue());
                    Log.i(TAG, "cell " + c.slot + " 续播 @" + saved);
                }
            }

            applyAudio();
            if (playing && playbackForeground && !c.preservePause && (c.resumeAfterSwipe || prefs.autoPlay())) {
                if (zoomed < 0 || zoomed == c.slot) mpStart(c);
                else wasPlayingBeforeZoom[c.slot] = true;
            }
            c.resumeAfterSwipe = false;
            c.preservePause = false;
            scheduleWallSave();
            updateCellChrome();
            Log.i(TAG, "cell " + c.slot + " 就绪: " + c.name + " dur=" + mpDuration(c));
            // 播放器到这一刻才算真的有了 —— 识别线程要等到这里才能起。
            // （applyLayoutMode 里那次 syncAsr 跑得太早，c.mp 还是 null）
            syncAsr();
        });
        c.vv.setOnCompletionListener(completed -> {
            if (!playing || c.stale || c.mp != completed || c.slot < 0
                    || c.slot >= assignedCount || cells[c.slot] != c) return;
            if (c.boostOwner == completed) {
                c.pendingSpeedOwner = completed;
                c.boostOwner = null;
                c.gestures.cancel();
                hideCellGestureTip(c);
            }
            c.policy.last = 0;
            c.policy.ended = policyResumed && playbackForeground && !c.shuffleLocked
                    && !c.policy.exhausted && c.policy.effective(prefs) >= WallPolicy.NEXT
                    && !(singleMode() && abA >= 0 && abB > abA);
            scheduleWallSave();
        });
        c.vv.setVideoURI(it.uri());
        if (c.restored == null) c.vv.setMode(prefs.pictureMode());
        if (c.restored!=null){
            c.vv.restorePicture(c.restored.mode,c.restored.scale,c.restored.x,c.restored.y);
            c.vv.trim(c.restored.trimX,c.restored.trimY);
        }
    }

    // ------------------------------------------------- 安全访问 MediaPlayer
    //
    // MediaPlayer.isPlaying() 在实例处于 **Error 状态**或已 release 时会抛：
    //   java.lang.IllegalStateException
    //     at android.media.MediaPlayer.isPlaying(Native Method)
    //
    // 而下面几条路径都会遍历全部 4 格 —— ticker(onTick) / onStop / 顶栏按钮 /
    // onPrepared 回调（新的一格刚就绪，却去问另外三格"在播吗"）。
    // 只要其中任意一格解码失败进了 Error 态，整轮遍历就会炸，
    // 连带把另外 3 个正在正常播的一起带走。
    //
    // 所以凡是从 Cell 上摸 MediaPlayer 的地方，一律走这组带兜底的方法。

    private boolean mpIsPlaying(Cell c) {
        if (c == null || c.mp == null) return false;
        try {
            return c.mp.isPlaying();
        } catch (Throwable t) {
            return false;
        }
    }

    private int mpPosition(Cell c) {
        if (c == null || c.mp == null) return 0;
        try {
            return c.mp.getCurrentPosition();
        } catch (Throwable t) {
            return 0;
        }
    }

    private int mpDuration(Cell c) {
        if (c == null || c.mp == null) return 0;
        try {
            return c.mp.getDuration();
        } catch (Throwable t) {
            return 0;
        }
    }

    private boolean pendingPlayback(Cell c) {
        return c != null && !c.stale && c.current != null && c.mp == null
                && !c.preservePause && (c.resumeAfterSwipe || prefs.autoPlay());
    }

    private void mpPause(Cell c) {
        if (c == null || c.mp == null) return;
        if (c.boostOwner != null && c.gestures != null) c.gestures.cancel();
        try {
            c.policy.last = 0;
            c.policy.ended = false;
            c.mp.pause();
        } catch (Throwable ignored) {
        }
    }

    private void mpStart(Cell c) {
        if (!playing || !playbackForeground || c == null || c.mp == null || c.stale) return;
        try {
            if (c.policy.ended || c.policy.exhausted) c.policy.restart();
            c.policy.last = 0;
            c.mp.start();
            if (c.pendingSpeedOwner == c.mp) restorePendingSpeed(c);
        } catch (Throwable ignored) {
        }
    }

    private void mpSeekTo(Cell c, int ms) {
        if (c == null || c.mp == null) return;
        try {
            if (c.policy.ended || c.policy.waitingAtEnd) c.policy.restart();
            c.policy.last = 0;
            c.mp.seekTo(ms);
        } catch (Throwable ignored) {
        }
    }

    private void mpSetLooping(Cell c, boolean loop) {
        if (c == null || c.mp == null) return;
        try {
            c.mp.setLooping(loop);
        } catch (Throwable ignored) {
        }
    }

    private void applyAudio() {
        applyAudio(true);
    }

    private void applyAudio(boolean refresh) {
        updateChannelGains(prefs.fadeMs());
        if (refresh) updateCellChrome();
    }

    private void updateChannelGains(int fadeMs) {
        int mode = prefs.audioMode();
        int background = prefs.backgroundLevel();
        for (int i = 0; i < assignedCount && i < cells.length; i++) {
            Cell c = cells[i];
            if (c == null) continue;
            boolean hidden = zoomed >= 0 && zoomed != i;
            float gain = WallAudioController.gain(mode, c.channel.level,
                    focused == i, hidden, background);
            boolean immediate = hidden || c.channel.level == 0 || mode == Prefs.AUDIO_MUTE;
            c.channel.apply(c.mp, gain, immediate ? 0 : fadeMs);
        }
    }

    private void setWallAudioMode(int mode) {
        if (!playing) return;
        prefs.setAudioMode(mode);
        applyAudio(false);
        syncQuickButtons();
        showControls();
        scheduleWallSave();
    }

    private void chooseAudioMode(Runnable changed) {
        if (!playing) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle("音频模式")
                .setSingleChoiceItems(Prefs.AUDIO_NAMES, prefs.audioMode(), (dialog, which) -> {
                    dialog.dismiss();
                    if (!playing) return;
                    setWallAudioMode(which);
                    if (changed != null) changed.run();
                    else flashHud(Prefs.AUDIO_NAMES[which]);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private TextView mixerText(String label, int size, int color) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private void showAudioMixer() {
        if (!playing || assignedCount == 0) return;
        finishZoomWork();
        cancelPlayerGestures();
        final Cell[] session = cells;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(d(18), d(8), d(18), d(8));
        TextView modeButton = mixerText("", 17, ACCENT);
        modeButton.setGravity(Gravity.CENTER);
        modeButton.setMinHeight(d(50));
        modeButton.setBackground(WallUi.ripple(this, CHIP, 12, ACCENT));
        box.addView(modeButton, new LinearLayout.LayoutParams(-1, -2));
        TextView hint = mixerText("选择自定义混音后调节各路音量。全部静音时可预调，切换模式才会出声。", 14, MUTED);
        hint.setPadding(0, d(10), 0, d(8));
        box.addView(hint);
        List<SeekBar> sliders = new ArrayList<>();
        Runnable updateMode = () -> {
            int mode = prefs.audioMode();
            modeButton.setText("音频模式：" + Prefs.AUDIO_NAMES[mode] + "  ▾");
            for (SeekBar bar : sliders) {
                boolean editable = mode == Prefs.AUDIO_MIX || mode == Prefs.AUDIO_MUTE;
                bar.setEnabled(editable);
                bar.setAlpha(editable ? 1f : .4f);
            }
        };
        updateMode.run();
        modeButton.setOnClickListener(v -> chooseAudioMode(updateMode));
        List<Runnable> refreshRows = new ArrayList<>();
        for (int i = 0; i < assignedCount; i++) {
            final Cell c = cells[i];
            if (c == null || c.current == null) continue;
            final int index = i;
            TextView label = mixerText((i + 1) + "  " + (i == focused ? "当前 · " : "") + c.name,
                    16, i == focused ? ACCENT : TEXT_PRIMARY);
            label.setMaxLines(2);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            label.setPadding(0, d(12), 0, d(2));
            box.addView(label);
            LinearLayout line = new LinearLayout(this);
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView mute = mixerText("", 15, ACCENT);
            mute.setGravity(Gravity.CENTER);
            mute.setBackground(WallUi.ripple(this, CHIP, 10, ACCENT));
            line.addView(mute, new LinearLayout.LayoutParams(d(58), d(48)));
            SeekBar slider = new SeekBar(this);
            slider.setMax(100);
            sliders.add(slider);
            slider.setContentDescription("第 " + (i + 1) + " 路混音音量");
            slider.setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            slider.setThumbTintList(android.content.res.ColorStateList.valueOf(ACCENT));
            line.addView(slider, new LinearLayout.LayoutParams(0, d(52), 1f));
            TextView value = mixerText("", 16, TEXT_PRIMARY);
            value.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            line.addView(value, new LinearLayout.LayoutParams(d(55), -2));
            box.addView(line);
            Runnable refreshRow = () -> {
                int level = c.channel.level;
                if (slider.getProgress() != level) slider.setProgress(level);
                value.setText(level + "%");
                mute.setText(level == 0 ? "恢复" : "静音");
                mute.setTextColor(level == 0 ? WARN : ACCENT);
                mute.setContentDescription("第 " + (index + 1) + " 路"
                        + (level == 0 ? "恢复音量" : "静音"));
            };
            refreshRows.add(refreshRow);
            refreshRow.run();
            Runnable apply = () -> {
                if (!playing || cells != session || cells[index] != c) return;
                updateChannelGains(0);
                updateMode.run();
                refreshRow.run();
                scheduleWallSave();
            };
            mute.setOnClickListener(v -> {
                if (!playing || cells != session || cells[index] != c) return;
                c.channel.level(c.channel.level == 0 ? c.channel.audible : 0);
                apply.run();
            });
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
                    if (!user || !playing || cells != session || cells[index] != c) return;
                    if (prefs.audioMode() != Prefs.AUDIO_MUTE && prefs.audioMode() != Prefs.AUDIO_MIX)
                        return;
                    c.channel.level(progress);
                    apply.run();
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) { scheduleWallSave(); }
            });
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle("多路音频 · " + assignedCount + " 路")
                .setView(scroll)
                .setNeutralButton("全部静音", null)
                .setNegativeButton("重置非静音", null)
                .setPositiveButton("完成", null)
                .create();
        updateMode.run();
        dialog.setOnDismissListener(d -> {
            if (playing && !isDestroyed()) {
                showControls();
                scheduleWallSave();
            }
        });
        dialog.show();
        dialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            if (!playing || cells != session) return;
            setWallAudioMode(Prefs.AUDIO_MUTE);
            updateMode.run();
        });
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).setOnClickListener(v -> {
            if (!playing || cells != session) return;
            for (int i = 0; i < assignedCount; i++) {
                WallAudioController channel = cells[i].channel;
                if (channel.level != 0) channel.level(100);
            }
            for (Runnable refresh : refreshRows) refresh.run();
            applyAudio(false);
            scheduleWallSave();
        });
    }

    /**
     * 统一刷新每格显隐。
     *
     * 需求「播放时隐藏进度条等信息」：默认只在唤出控制条时出现，
     * 设置里勾了「一直显示」才常驻。逐格控制条只在选中格 + 控制条可见时出现。
     */
    private void updateCellChrome() {
        if (autoButton != null && controlsVisible) {
            int count=0;
            for (int j=0;j<assignedCount;j++) {
                Cell item=cells[j];
                if (item!=null && !item.shuffleLocked && !item.stale
                        && !item.policy.exhausted && item.policy.automatic(prefs)) count++;
            }
            String label=count==0 ? "自动换片" : "自动换片 "+count+"/"+assignedCount;
            if (!label.contentEquals(autoButton.getText())) autoButton.setText(label);
            autoButton.setTextColor(count==0 ? Color.WHITE : PlayerUi.FOCUS);
        }
        boolean alwaysSeek = prefs.showSeekBar();
        boolean alwaysName = prefs.showName();
        boolean alwaysBadge = prefs.showBadge();


        // 2 列以内每格够宽，四格都露出逐格控制条；1×4 / 1×3 时每格太窄，只给选中格。
        boolean wideEnough = appliedCols <= 2;
        boolean anyPlaying = false;

        for (int i = 0; i < cells.length; i++) {
            Cell c = cells[i];
            if (c == null) continue;
            boolean hasVideo = c.mp != null;
            if (zoomed >= 0 && zoomed != i) continue;
            boolean paused = hasVideo && !mpIsPlaying(c);
            if ((hasVideo && !paused) || pendingPlayback(c)) anyPlaying = true;

            c.sb.setVisibility(!c.secondary && (controlsVisible || alwaysSeek)
                    && hasVideo ? View.VISIBLE : View.GONE);
            c.badge.setVisibility(controlsVisible || alwaysBadge ? View.VISIBLE : View.GONE);
            boolean tag = controlsVisible && i < assignedCount;
            c.policyTag.setVisibility(tag ? View.VISIBLE : View.GONE);
            if (tag) {
                int width = c.root.getWidth();
                c.policyTag.setMaxWidth(width > 0 ? Math.max(d(24),width-d(52)) : d(100));
                c.policyTag.setEllipsize(android.text.TextUtils.TruncateAt.END);
                String state = c.stale ? "失败" : !hasVideo ? "加载中" :
                        c.policy.status(prefs,c.shuffleLocked,!paused,canAdvance(c));
                if (!state.contentEquals(c.policyTag.getText())) c.policyTag.setText(state);
                c.policyTag.setTextColor(c.policy.exhausted || c.stale ? PlayerUi.ERROR :
                        c.policy.automatic(prefs) && !c.shuffleLocked ? PlayerUi.FOCUS : Color.WHITE);
                c.policyTag.setContentDescription("第 "+(i+1)+" 路，"+state+"，设置自动换片");
            }
            boolean draggable = assignedCount > 1 && zoomed < 0 && i < assignedCount;
            c.badge.setClickable(draggable);
            c.badge.setLongClickable(draggable);
            String badgeLabel = "第 " + (i + 1) + " 路" + (draggable ? "，长按拖动交换位置" : "");
            if (!badgeLabel.contentEquals(c.badge.getContentDescription() == null
                    ? "" : c.badge.getContentDescription()))
                c.badge.setContentDescription(badgeLabel);
            c.nameLabel.setVisibility(!c.secondary && (controlsVisible || alwaysName) && !c.name.isEmpty()
                    ? View.VISIBLE : View.GONE);
            c.ctrlStrip.setVisibility(!c.secondary && controlsVisible && hasVideo && (wideEnough || i == focused)
                    ? View.VISIBLE : View.GONE);
            // 「全屏/还原」跟着控制条显隐走（它是个操作，不是信息，不受"信息常显"设置影响）
            c.zoomButton.setVisibility(controlsVisible && hasVideo ? View.VISIBLE : View.GONE);
            boolean zoomIcon = zoomed == i;
            if (zoomIcon != c.zoomIconActive) {
                c.zoomIconActive = zoomIcon;
                c.zoomButton.setImageResource(zoomIcon
                        ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
                c.zoomButton.setContentDescription(zoomIcon ? "还原视频墙" : "放大全屏");
            }
            // 图标表示"点它会做什么"：在播就显示暂停
            boolean showPause = hasVideo && !paused;
            if (showPause != c.toggleShowsPause) {
                c.toggleShowsPause = showPause;
                c.toggleButton.setContentDescription(showPause ? "暂停" : "播放");
                c.toggleButton.setImageResource(showPause
                        ? R.drawable.ic_pause : R.drawable.ic_play);
            }
            c.stateIcon.setVisibility(paused && !controlsVisible ? View.VISIBLE : View.GONE);

            // 选中格的高亮：描边 + 编号底色变强调色。
            // 只在状态真的变了才重建背景 —— 这方法被 ticker 每 400ms 调一次，
            // 无脑 new GradientDrawable 会白白产生垃圾。
            //
            // 注意这里**只看 controlsVisible**，不再 `|| audioFocusMode`。
            // 之前带上 audioFocusMode 是想"单路音频时始终标出谁在出声"，
            // 结果控件自动隐藏后框还留着 —— 看起来就是个没擦干净的残留。
            // 想看是哪一格出声，点一下唤出控件即可。
            boolean highlight = playing && hasVideo && i == focused
                    && controlsVisible && !singleMode();
            if (highlight != c.highlighted) {
                c.highlighted = highlight;
                if (c != dragSource && c != dragTarget)
                    c.root.setForeground(highlight ? PlayerUi.frame(this, true) : null);
                c.badge.setTextColor(highlight ? Color.WHITE : PlayerUi.FOCUS);
            }
        }

        // 顶栏「播放/暂停」的图标跟着在播状态变。
        // 这里被 ticker 每 400ms 调一次，只在状态真变了才换图，免得白刷。
        if (playPauseAllButton != null) {
            if (anyPlaying != lastAnyPlaying) {
                lastAnyPlaying = anyPlaying;
                playPauseAllButton.setContentDescription(anyPlaying ? "全部暂停" : "全部播放");
                playPauseAllButton.setImageResource(anyPlaying
                        ? R.drawable.ic_pause : R.drawable.ic_play);
            }
        }
    }

    private void startTicker() {
        if (ticker == null) {
            ticker = new Runnable() {
                @Override
                public void run() {
                    onTick();
                    ui.postDelayed(this, 400);
                }
            };
        }
        ui.removeCallbacks(ticker);
        ui.postDelayed(ticker, 400);
    }

    private void onTick() {
        tickPolicies();
        if (android.os.SystemClock.elapsedRealtime()-lastWallSave >= 10000) saveWall();
        for (Cell c : cells) {
            if (c == null || c.mp == null || (zoomed >= 0 && c.slot != zoomed)) continue;
            if (!c.userSeeking) c.sb.setProgress(mpPosition(c));
        }
        // 把播放头喂给识别线程 —— 它靠这个决定"领先多少"以及是否该 seek 重来
        if (asrWorker != null) {
            int ai = gestureCell();
            if (ai >= 0 && ai < cells.length && cells[ai] != null && cells[ai].mp != null) {
                asrWorker.onPlayhead(mpPosition(cells[ai]));
            }
        }
        enforceAbLoop();
        updateSubtitle();
        updateCellChrome();
    }

    private void showControls() {
        dividers.setVisibility(prefs.showHandles() ? View.VISIBLE : View.GONE);
        controlsVisible = true;
        topBar.animate().cancel();
        topBar.setVisibility(View.VISIBLE);
        topBar.animate().alpha(1f).setDuration(150).start();
        updateCellChrome();
        layoutSubtitle();          // 控制条出来了，字幕要往上让

        int timeout = prefs.hideTimeout();
        ui.removeCallbacks(autoHide);
        if (timeout > 0) {
            if (autoHide == null) autoHide = this::hideControlsNow;
            ui.postDelayed(autoHide, timeout);
        }
    }

    private void hideControlsNow() {
        if (dividers.dragging()) return;
        if (dragToken != null) return;
        for (Cell cell : cells) {
            if (cell != null && cell.userSeeking) return;
        }
        controlsVisible = false;
        dividers.setVisibility(View.GONE);
        if (autoHide != null) ui.removeCallbacks(autoHide);
        topBar.animate().cancel();
        topBar.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> {
                    if (!controlsVisible) topBar.setVisibility(View.GONE);
                }).start();
        updateCellChrome();
        layoutSubtitle();          // 控制条收了，字幕可以贴回画面底边
    }

    // --------------------------------------------------------------- 媒体库

    private void loadLibrary() {
        if (libraryLoadStarted) return;
        libraryLoadStarted = true;
        pool.execute(() -> {
            final List<MediaItem> found = new ArrayList<>();
            // 树形目录要用到路径。API 29+ 取 RELATIVE_PATH（形如 "DCIM/Camera/"），
            // 更老的版本没有这一列，退回已被弃用的 DATA（绝对路径）。
            final boolean hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
            String[] proj = {
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATE_ADDED,
                    MediaStore.Video.Media.WIDTH,MediaStore.Video.Media.HEIGHT,
                    hasRelativePath?MediaStore.Video.Media.ORIENTATION:MediaStore.Video.Media.MIME_TYPE,
                    MediaStore.Video.Media.BUCKET_ID,
                    MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                    hasRelativePath ? MediaStore.Video.Media.RELATIVE_PATH
                            : MediaStore.Video.Media.DATA,
            };
            Cursor c = null;
            try {
                try{
                    c=getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,proj,null,null,MediaStore.Video.Media.DATE_ADDED+" DESC");
                }catch(IllegalArgumentException missingColumns){
                    List<String> fallback=new ArrayList<>(java.util.Arrays.asList(proj));
                    fallback.remove(MediaStore.Video.Media.ORIENTATION);
                    fallback.remove(MediaStore.Video.Media.WIDTH);fallback.remove(MediaStore.Video.Media.HEIGHT);
                    c=getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,fallback.toArray(new String[0]),null,null,MediaStore.Video.Media.DATE_ADDED+" DESC");
                }
                if (c != null) {
                    int iId = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID);
                    int iName = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME);
                    int iSize = c.getColumnIndex(MediaStore.Video.Media.SIZE);
                    int iDur = c.getColumnIndex(MediaStore.Video.Media.DURATION);
                    int iDate = c.getColumnIndex(MediaStore.Video.Media.DATE_ADDED);
                    int iBucket = c.getColumnIndex(MediaStore.Video.Media.BUCKET_ID);
                    int iBucketName = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
                    int iPath = hasRelativePath ? c.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
                            : c.getColumnIndex(MediaStore.Video.Media.DATA);
                    int iW=c.getColumnIndex(MediaStore.Video.Media.WIDTH),iH=c.getColumnIndex(MediaStore.Video.Media.HEIGHT);
                    int iRot=hasRelativePath?c.getColumnIndex(MediaStore.Video.Media.ORIENTATION):-1;
                    while (c.moveToNext()) {
                        long id = c.getLong(iId);
                        String name = c.getString(iName);
                        long size = iSize >= 0 ? c.getLong(iSize) : 0L;
                        long dur = iDur >= 0 && !c.isNull(iDur) ? c.getLong(iDur) : 0L;
                        long date = iDate >= 0 ? c.getLong(iDate) : 0L;
                        long bucket = iBucket >= 0 ? c.getLong(iBucket) : 0L;
                        String bname = iBucketName >= 0 ? c.getString(iBucketName) : null;
                        String raw = (iPath >= 0 && !c.isNull(iPath)) ? c.getString(iPath) : null;
                        MediaItem item = new MediaItem(
                                id,
                                name == null ? "?" : name,
                                MediaFormatter.human(size),
                                dur,
                                date,
                                bucket,
                                bname == null || bname.isEmpty() ? "未分类" : bname).withSize(size);
                        int w=iW<0?0:c.getInt(iW),h=iH<0?0:c.getInt(iH);
                        int rot=iRot<0?0:c.getInt(iRot);
                        boolean swap=rot==90||rot==270;
                        item.videoW=swap?h:w;item.videoH=swap?w:h;
                        item.relDir = toRelDir(raw);
                        found.add(item);
                    }
                }
            } catch (Throwable t) {
                Log.e(TAG, "query failed", t);
            } finally {
                if (c != null) c.close();
            }

            Map<Long, MediaFolder> byId = new LinkedHashMap<>();
            for (MediaItem it : found) {
                MediaFolder f = byId.get(it.bucketId);
                if (f == null) {
                    f = new MediaFolder(it.bucketId, it.bucketName);
                    byId.put(it.bucketId, f);
                }
                f.items.add(it);
            }
            final List<MediaFolder> fs = new ArrayList<>(byId.values());

            ui.post(() -> {
                loading = false;
                invalidateArtwork();
                openedFolder=null;
                breadcrumb.setVisibility(View.GONE);
                allItems.clear();
                allItems.addAll(found);
                folders.clear();
                folders.addAll(fs);
                restorePick();
                sortFolders();
                sortVideosInFolders();
                refreshPickUi();
                if (pickRefresh != null) pickRefresh.setRefreshing(false);
                if (found.isEmpty()) toast("媒体库里没有视频");
            });
        });
    }

    /**
     * 下拉刷新：重新查询媒体库。
     *
     * loadLibrary 有防重入（libraryLoadStarted），刷新时要先放开这个闸门，
     * 否则第二次下拉什么都不会发生。
     */
    private void reloadLibrary() {
        ++prepareRequest;
        if (loading) {
            if (pickRefresh != null) pickRefresh.setRefreshing(false);
            return;
        }
        loading = true;
        libraryLoadStarted = false;
        listContainer.removeAllViews();listContainer.addView(hint("正在读取媒体库…"));
        loadLibrary();
    }

    /**
     * 文件夹排序。顺序开关的含义随排序依据变（和 NextPlayer 一致）：
     * 名称 → A-Z / Z-A；数量 → 最少优先 / 最多优先。
     */
    private void sortFolders() {
        Comparator<MediaFolder> cmp;
        if (prefs.folderSort() == Prefs.FOLDER_BY_NAME) {
            cmp = (a, b) -> a.name.compareToIgnoreCase(b.name);
        } else {
            cmp = (a, b) -> Integer.compare(a.items.size(), b.items.size());
        }
        if (!prefs.folderSortAsc()) cmp = cmp.reversed();
        Collections.sort(folders, cmp);
    }

    /** 一个文件夹里的视频排序。顺序开关的含义同样随依据变。 */
    private Comparator<MediaItem> itemComparator() {
        int mode = prefs.videoSort();
        Comparator<MediaItem> cmp;
        if (mode == Prefs.VIDEO_BY_NAME) {
            cmp = (a, b) -> a.name.compareToIgnoreCase(b.name);
        } else if (mode == Prefs.VIDEO_BY_DURATION) {
            cmp = (a, b) -> Long.compare(a.durationMs, b.durationMs);
        } else if (mode == Prefs.VIDEO_BY_SIZE) {
            cmp = (a, b) -> Long.compare(a.sizeBytes, b.sizeBytes);
        } else {
            cmp = (a, b) -> Long.compare(a.dateAdded, b.dateAdded);
        }
        return prefs.videoSortAsc() ? cmp : cmp.reversed();
    }

    private void sortVideosInFolders() {
        Comparator<MediaItem> cmp = itemComparator();
        for (MediaFolder f : folders) {
            Collections.sort(f.items, cmp);
        }
    }

    /** 回填上次选中的视频（按媒体 id 匹配），并定位到它所在的文件夹。 */
    private void restorePick() {
        if (!prefs.rememberPick()) return;
        String raw = prefs.pickedIds();
        if (raw == null || raw.isEmpty()) return;

        picked.clear();
        java.util.Set<Long> excluded=Prefs.parseFolders(prefs.excludedFolders()).keySet();
        for (String part : raw.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            long id;
            try {
                id = Long.parseLong(s);
            } catch (NumberFormatException e) {
                continue;
            }
            for (MediaItem it : allItems) {
                if (it.id == id && !excluded.contains(it.bucketId) && !picked.contains(it)) {
                    picked.add(it);
                    break;
                }
            }
            if (picked.size() >= EXPERIMENT_LIMIT) break;
        }

        if (!picked.isEmpty()) {
            // 被排除的文件夹不自动定位到，否则会出现"首页看不见却进去了"的怪状态
            LinkedHashMap<Long, String> hidden = Prefs.parseFolders(prefs.excludedFolders());
            long bucket = picked.get(0).bucketId;
            for (MediaFolder f : folders) {
                if (hidden.containsKey(f.id)) continue;
                if (f.id == bucket) {
                    openedFolder = f;
                    breadcrumb.setText("‹  " + f.name);
                    breadcrumb.setVisibility(View.VISIBLE);
                    break;
                }
            }
        }
    }

    private void showArt(ImageView target,Bitmap image){
        target.setScaleType(image!=null&&image.getHeight()>image.getWidth()?ImageView.ScaleType.FIT_CENTER:ImageView.ScaleType.CENTER_CROP);
        target.setImageBitmap(image);
    }
    private void loadThumb(MediaItem it, ImageView target) {
        final int epoch=imageEpoch;
        // 回收列表行时使用独立请求标记，避免旧图片覆盖新绑定。
        Object request = new Object();
        target.setTag(request);
        Bitmap cached = thumbCache.get(it.id);
        showArt(target,cached);
        if (cached != null || pool.isShutdown()) return;
        pool.execute(() -> {
            if(epoch!=imageEpoch||Thread.currentThread().isInterrupted())return;
            Bitmap bmp = thumbCache.get(it.id);
            if(bmp==null)bmp=CoverArt.read(this,it);
            if (bmp == null) {
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        bmp = getContentResolver().loadThumbnail(it.uri(), new Size(234, 144), null);
                    } else {
                        bmp = android.provider.MediaStore.Video.Thumbnails.getThumbnail(
                                getContentResolver(), it.id,
                                android.provider.MediaStore.Video.Thumbnails.MINI_KIND, null);
                    }
                } catch (java.io.IOException | RuntimeException ignored) {}
            }
            final Bitmap result = bmp;
            if (result == null) return;
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if(epoch!=imageEpoch)return;
                thumbCache.put(it.id, result);
                if (target.getTag() == request) showArt(target,result);
            });
        });
    }

    // --------------------------------------------------------------- 小件

    private void card(View v) {
        v.setBackground(WallUi.surface(this, CARD, WallUi.CARD_RADIUS));
    }

    /** 播放页顶栏与逐格按钮统一由 PlayerUi 管理。 */
    private ImageView pillIconFlat(int drawableRes, View.OnClickListener listener) {
        return PlayerUi.button(this, drawableRes,
                PlayerUi.actionLabel(drawableRes), false, listener);
    }

    private ImageView miniIconButton(int drawableRes, View.OnClickListener listener) {
        return PlayerUi.button(this, drawableRes,
                PlayerUi.actionLabel(drawableRes), true, listener);
    }

    private TextView hint(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(MUTED);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(d(20), d(40), d(20), d(40));
        return t;
    }

    private int d(float v) {
        return (int) (v * dp);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

}
