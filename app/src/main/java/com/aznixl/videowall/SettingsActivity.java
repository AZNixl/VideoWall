package com.aznixl.videowall;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.app.AppCompatActivity;

import com.aznixl.videowall.asr.AsrModels;
import com.aznixl.videowall.asr.AsrWorker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 设置页。
 *
 * 条目词汇沿用 NextPlayer 的做法：只分三类 ——
 * 开关项（Switch）、可选项（点击弹单选）、跳转项（点击执行动作），
 * 再用分组标题把条目切成几块，避免一长条平铺。
 */
public class SettingsActivity extends AppCompatActivity {

    // 界面用色：改成实例字段，在 onCreate 里从主题解析（与 MainActivity 同一套做法）
    private int BG;
    private int CARD;
    private int STROKE;
    private int MUTED;
    private int SECTION;
    private int VALUE;
    private int TEXT_PRIMARY;

    /** 作者与项目地址 —— 关于页与「项目主页」共用。 */
    private static final String AUTHOR = "AZNixl";
    private static final String PROJECT_URL = "https://github.com/AZNixl/VideoWall";
    private static final String PROJECT_URL_SHORT = "github.com/AZNixl/VideoWall";

    private float dp;
    private Prefs prefs;
    private int page;
    private boolean opened;
    private static final String[] PAGES = {"设置", "布局与画面", "音频与混音", "播放与手势",
            "媒体库与随机播放", "字幕与语音识别", "字幕翻译", "外观与主题", "关于与诊断"};
    private static final String[] LAYOUTS = {"自适应宫格", "横向单排", "顶部＋主屏＋侧栏", "顶部固定＋等分宫格"};
    private LinearLayout container;
    private LinearLayout currentGroup;
    private int insetTop;
    private int insetBottom;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    /** onCreate 时用的主题档位；onResume 发现变了就重建自己。 */
    private int themeModeAtCreate,finishAtCreate;

    private interface OnBool {
        void apply(boolean v);
    }

    private interface OnInt {
        void apply(int v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        FinishUi.applyTheme(this);
        dp = getResources().getDisplayMetrics().density;
        prefs = new Prefs(this);
        page = getIntent().getIntExtra("settingsPage", 0);
        if (page < 0 || page >= PAGES.length) page = 0;
        applyPalette();
        setContentView(buildUi());
    }

    /** 从当前主题取一套颜色。主题变了要重建 Activity —— 已画好的 View 不会自己变色。 */
    private void applyPalette() {
        Palette p = Palette.of(this);
        BG = p.bg;
        CARD = p.card;
        STROKE = p.stroke;
        MUTED = p.textSecondary;
        SECTION = p.section;
        VALUE = p.accent;
        TEXT_PRIMARY = p.textPrimary;
        themeModeAtCreate = prefs.themeMode();
        finishAtCreate=prefs.materialStyle();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 主题是在这一页改的；manifest 里声明了 uiMode，系统不会自动重建，所以自己来
        if (prefs.themeMode() != themeModeAtCreate || prefs.materialStyle()!=finishAtCreate) {
            recreate();
            return;
        }
        if (opened && page == 0) rebuildItems();
        opened = true;
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        super.onDestroy();
    }

    private View buildUi() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        FinishUi.backdrop(col,BG);

        col.setOnApplyWindowInsetsListener((v, insets) -> {
            int t;
            int b;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                t = bars.top;
                b = bars.bottom;
            } else {
                t = legacyTop(insets);
                b = legacyBottom(insets);
            }
            if (t != insetTop || b != insetBottom) {
                insetTop = t;
                insetBottom = b;
                v.setPadding(0, insetTop, 0, 0);
                if (container != null) {
                    container.setPadding(d(16), 0, d(16), insetBottom + d(24));
                }
            }
            return insets;
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(d(4), d(8), d(16), d(8));

        top.addView(WallUi.icon(this, R.drawable.ic_back,
                TEXT_PRIMARY, "返回", v -> finish()));
        TextView title = WallUi.title(this, PAGES[page], TEXT_PRIMARY);
        title.setTextSize(22);
        title.setMaxLines(2);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        FinishUi.toolbar(top,CARD);
        if(FinishUi.styled())title.setPadding(d(10),0,0,0);
        col.addView(top);

        ScrollView sv = new ScrollView(this);
        container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(d(16), 0, d(16), d(24));
        sv.addView(container);
        col.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        buildItems();
        col.requestApplyInsets();
        return col;
    }

    @SuppressWarnings("deprecation")
    private int legacyTop(WindowInsets insets) {
        return insets.getSystemWindowInsetTop();
    }

    @SuppressWarnings("deprecation")
    private int legacyBottom(WindowInsets insets) {
        return insets.getSystemWindowInsetBottom();
    }

    // ------------------------------------------------------------- 条目清单

    private void category(int index, String summary) {
        action(PAGES[index], summary, () -> startActivity(
                new Intent(this, SettingsActivity.class).putExtra("settingsPage", index)));
    }

    private void settingsHome() {
        section("常用设置");
        category(7,FinishUi.NAMES[prefs.materialStyle()]+(FinishUi.styled()?"":" · "+new String[]{"跟随系统","亮色","暗色"}[Math.max(0,Math.min(2,prefs.themeMode()))]));
        switchItem("视频加载后自动播放", "仅控制是否自动起播，不会定时换片",
                prefs.autoPlay(), prefs::setAutoPlay);

        policyItem();

        switchItem("播放中保持屏幕常亮", null,
                prefs.keepScreenOn(), prefs::setKeepScreenOn);

        switchItem("记住选片和上次视频墙", "保存选片、各路进度、画面与排列；关闭后清除上次视频墙记录",
                prefs.rememberPick(), enabled -> {
                    prefs.setRememberPick(enabled);
                    if (!enabled) { WallSession.clear(this); prefs.setPickedIds(""); }
                });

        section("播放与控制");
        category(1, LAYOUTS[prefs.layoutMode()] + " · " + Prefs.PICTURE_NAMES[prefs.pictureMode()]);
        category(2, Prefs.AUDIO_NAMES[prefs.audioMode()] + " · 背景 " + prefs.backgroundLevel()
                + "% · 渐变 " + prefs.fadeMs() + " ms");
        category(3, (prefs.startMode() == Prefs.START_RESUME ? "继续播放" : "从头播放")
                + " · 长按 " + Prefs.BOOSTS[prefs.boostIndex()] + "×");
        category(4, "随机来源：" + Prefs.RANDOM_NAMES[prefs.randomSource()]);
        section("字幕与智能功能");
        category(5, (prefs.asrEnabled() ? "实时字幕已开启" : "实时字幕已关闭") + " · 模型管理");
        category(6, prefs.asrTranslateMode() == Prefs.TR_LOCAL ? "本地模型"
                : prefs.asrTranslateMode() == Prefs.TR_API ? "在线接口"
                : prefs.asrTranslateMode() == 0 ? "显示原文" : "离线英文翻译");
        section("系统与帮助");

        category(8, "VideoWall " + versionLine() + " · 使用指引与解码能力");
    }

    private void slider(String label, int maximum, int step, int initial, String unit, OnInt save) {
        LinearLayout line = row(label, null);
        TextView value = new TextView(this);
        value.setTextSize(17);
        value.setTextColor(VALUE);
        value.setText(initial + unit);
        line.addView(value);
        android.widget.SeekBar bar = new android.widget.SeekBar(this);
        bar.setMax(maximum / step);
        bar.setProgress(initial / step);
        bar.setContentDescription(label);
        bar.setPadding(d(22), 0, d(22), d(8));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(VALUE));
        bar.setThumbTintList(android.content.res.ColorStateList.valueOf(VALUE));
        bar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar v, int n, boolean user) {
                value.setText((n * step) + unit);
                if (user) save.apply(n * step);
            }
            public void onStartTrackingTouch(android.widget.SeekBar v) {}
            public void onStopTrackingTouch(android.widget.SeekBar v) {}
        });
        currentGroup.addView(bar, new LinearLayout.LayoutParams(-1, d(48)));
    }

    private void audioSettings() {
        section("声音分配");
        choice("音频模式", "播放时轻点扬声器切换模式，长按调节每一路", Prefs.AUDIO_NAMES,
                prefs.audioMode(), prefs::setAudioMode);
        slider("焦点增强 · 背景音量", 100, 1, prefs.backgroundLevel(), "%", prefs::setBackgroundLevel);
        slider("音量渐变时长", 1000, 50, prefs.fadeMs(), " ms", prefs::setFadeMs);
        section("使用说明");
        row("焦点增强", "轻点画面切换主声音，其他窗口按背景音量播放。渐变设为 0 可立即切换。");
        row("自定义混音", "每路独立调节。单路静音在各模式下均有效；全部静音时调节滑条不会解除静音。");
        row("视频墙恢复", "恢复上次视频墙会读取当时的混音和模式，但不会解除当前的全部静音。");
    }

    private void buildItems() {
        switch (page) {
            case 1: layoutSettings(); break;
            case 2: audioSettings(); break;
            case 3: playbackSettings(); break;
            case 4: librarySettings(); break;
            case 5: recognitionSettings(); break;
            case 6: translationSettings(); break;
            case 7: appearanceSettings(); break;
            case 8: aboutSettings(); break;
            default: settingsHome();
        }
    }

    private void layoutSettings() {
        section("窗口与画面");
        switchItem("智能黑边裁剪", "自动检测所有播放窗口，包括换片、时间切片与多区域。仅裁剪稳定黑边，不修改原片。",
                AutoBorders.enabled(this), on->AutoBorders.set(this,on));
        choice("默认画面比例", "新视频使用此比例，恢复视频墙时保留原画面",
                Prefs.PICTURE_NAMES, prefs.pictureMode(), prefs::setPictureMode);
        switchItem("显示分隔把手", "随播放控件显示，双击把手重置对应方向",
                prefs.showHandles(), prefs::setShowHandles);

        choice("排布模式", "顶部优先放横屏视频；下方可选等分宫格或主屏加侧栏",
                new String[]{"自适应宫格", "横向一字排开", "顶部＋主屏＋右侧栏", "顶部固定＋等分宫格"},
                prefs.layoutMode(),
                prefs::setLayoutMode);

        switchItem("不足 4 个时自动铺满", "只选了 1～3 个时按数量撑满屏幕，不留黑格",
                prefs.fillScreen(), prefs::setFillScreen);

        switchItem("起播前检查分辨率", "播放 4K 或多路 2K 视频前提示解码性能风险",
                prefs.preflightCheck(), prefs::setPreflightCheck);

        section("播放控件");
        switchItem("播放时一直显示进度条", "关掉则只在唤出控制条时显示",
                prefs.showSeekBar(), prefs::setShowSeekBar);

        switchItem("播放时一直显示文件名", "关掉则只在唤出控制条时显示",
                prefs.showName(), prefs::setShowName);

        switchItem("播放时一直显示格子编号", "关掉则只在唤出控制条时显示",
                prefs.showBadge(), prefs::setShowBadge);

        choice("控制条自动隐藏", "静置多久后收起顶栏、底栏与逐格控制",
                new String[]{"从不", "2 秒", "4 秒", "8 秒"},
                indexOfTimeout(prefs.hideTimeout()),
                v -> prefs.setHideTimeout(Prefs.HIDE_TIMEOUTS[v]));
    }

    private void playbackSettings() {
        section("播放行为");

        choice("开始播放时", "可为每个视频单独记忆播放位置",
                new String[]{"从头播放", "继续播放"},
                prefs.startMode(),
                prefs::setStartMode);

        action("清除已记住的播放进度", "仅清除单片续播位置，不影响上次视频墙",
                () -> {
                    prefs.setResumePositions("");
                    toast("已清除记下的播放进度");
                    rebuildItems();
                });

        section("手势");
        choice("长按临时倍速", "松手后恢复原速", new String[]{"1.5×","2×","2.5×","3×"},
                prefs.boostIndex(), prefs::setBoostIndex);
        row("画面操作", "上下换片，左右调进度。双指缩放、平移，双指轻点复位。");
        row("窗口操作", "多路双击放大或还原；长按编号拖动交换。长按布局按钮管理窗口。");
        section("上次视频墙");
        action("清除视频墙记录", "保留收藏、原始选片与单片续播记录", () ->
                new MaterialAlertDialogBuilder(this).setTitle("清除上次视频墙？")
                        .setPositiveButton("清除", (dialog, which) -> {
                            WallSession.clear(this);
                            toast("已清除上次视频墙");
                        }).setNegativeButton("取消", null).show());
    }

    private void policyItem() {
        int type=prefs.defaultPolicy();
        String detail=WallPolicy.NAMES[type]+(type==WallPolicy.TIMED ? " · "+prefs.rotationSeconds()+" 秒" : "");
        action("自动换片与默认播放策略",detail,()->WallPolicy.choose(this,"默认播放策略",type,
                prefs.rotationSeconds(),true,(mode,seconds)->{
                    prefs.setDefaultPolicy(mode,seconds);
                    rebuildItems();
                }));
    }

    private void librarySettings() {
        section("自动换片");
        policyItem();
        action("默认轮换间隔",prefs.rotationSeconds()+" 秒",()->
                WallPolicy.chooseSeconds(this,prefs.rotationSeconds(),(mode,seconds)->{
                    prefs.setDefaultPolicy(prefs.defaultPolicy(),seconds);
                    rebuildItems();
                }));
        row("播放中快速设置","点击播放器顶部「自动换片」，可立即设置当前窗口或全部未锁定窗口。锁定后不会自动换源。");
        section("媒体库");

        switchItem("列表显示缩略图", "关掉可加快大媒体库的打开速度",
                prefs.showThumbnails(), prefs::setShowThumbnails);

        foldersExclusionItem();
        row("封面刮削", "长按视频选帧、提取内嵌封面或用自己的 TMDB 只读令牌搜索海报。长按文件夹可批量离线刮削。请开启缩略图显示。");
        action("清除自定义封面","仅清除 VideoWall 保存的图片，不会修改视频",()->
            new MaterialAlertDialogBuilder(this).setTitle("恢复所有系统缩略图？")
                .setMessage("包含手动选帧和联网海报，清除后需重新刮削。")
                .setNegativeButton("取消",null).setPositiveButton("清除",(dlg,which)->pool.execute(()->{
                    int count=CoverArt.clear(this);ui.post(()->{if(!isDestroyed()&&!isFinishing())toast("已清除 "+count+" 张封面");});
                })).show());

        choice("文件夹排序", null,
                new String[]{"按视频数量", "按名称"},
                prefs.folderSort(),
                prefs::setFolderSort);

        choice("视频排序", null,
                new String[]{"按修改时间", "按名称", "按时长", "按大小"},
                prefs.videoSort(),
                prefs::setVideoSort);
        section("新视频墙的随机设置");
        choice("默认随机来源", "不改变已保存的会话", Prefs.RANDOM_NAMES,
                prefs.randomSource(), prefs::setRandomSource);
        switchItem("随机起播位置", "仅对随机刷新生效，短于 10 秒从头播放",
                prefs.randomPosition(), prefs::setRandomPosition);
    }

    private void recognitionSettings() {
        section("语音识别");

        switchItem("启用实时字幕",
                "使用 Whisper 在设备上离线识别音频，仅单视频模式可用",
                prefs.asrEnabled(), v -> {
                    prefs.setAsrEnabled(v);
                    toast(v ? "已启用 —— 单独播一个视频时会自动出字幕" : "已关闭实时字幕");
                });

        List<AsrModels.Model> models = AsrModels.scan(this);
        if (models.isEmpty()) {
            row("还没有识别模型",
                    "请导入 .bin 模型，或放入 " + AsrModels.pathForDisplay(this));
        } else {
            final String[] names = new String[models.size()];
            int sel = 0;
            for (int i = 0; i < models.size(); i++) {
                AsrModels.Model m = models.get(i);
                names[i] = m.name + "（" + m.sizeText() + "）";
                if (m.name.equals(prefs.asrModel())) sel = i;
            }
            final List<AsrModels.Model> list = models;
            choice("识别模型", "实时识别推荐 Tiny 或 Base，较大模型需要更多计算资源",
                    names, sel, i -> {
                        prefs.setAsrModel(list.get(i).name);
                        // 换模型要把缓存的上下文放掉，否则内存里会压着两套权重
                        AsrWorker.releaseAll();
                    });
        }

        choice("识别语言", "自动检测音频语言，也可以手动指定",
                AsrModels.LANG_NAMES, asrLangIndex(), i -> {
                    prefs.setAsrLanguage(AsrModels.LANGS[i]);
                    AsrWorker.releaseAll();
                });

        section("模型与性能");
        choice("推理线程数", "适当减少线程可降低处理器负载",
                ASR_THREADS, asrThreadIndex(), i -> prefs.setAsrThreads(Integer.parseInt(ASR_THREADS[i])));

        action("导入模型文件", "支持导入 .bin 识别模型及 .gguf 翻译模型",
                this::pickModelFiles);

        action("复制模型目录路径", AsrModels.rootDir(this).getAbsolutePath(),
                () -> copyToClipboard(AsrModels.rootDir(this).getAbsolutePath()));

        section("推荐识别模型");
        for (AsrModels.Rec rec : AsrModels.RECOMMENDED) {
            LinearLayout r = row(rec.label, rec.size + " · " + rec.note);
            TextView arrow = new TextView(this);
            arrow.setText("  ›");
            arrow.setTextColor(MUTED);
            arrow.setTextSize(15);
            r.addView(arrow);
            r.setOnClickListener(v -> openUrl(rec.url));
        }
    }

    private void translationSettings() {
        section("字幕翻译");
        choice("翻译方式",
                "英文使用离线识别引擎，中文支持在线接口或本地模型",
                new String[]{"不翻译（原文）", "英文（离线，Whisper 内置）",
                        "中文（在线接口）", "中文（本地模型）"},
                prefs.asrTranslateMode(),
                i -> {
                    prefs.setAsrTranslateMode(i);
                    rebuildItems();
                });

        int translation = prefs.asrTranslateMode();
        if (translation == Prefs.TR_API) {
            switchItem("允许发送字幕文本", "仅在开启后向你配置的在线翻译服务发送字幕。与海报搜索相互独立。",
                getSharedPreferences("network_opt_in",0).getBoolean("translation",false),
                enabled->getSharedPreferences("network_opt_in",0).edit().putBoolean("translation",enabled).apply());
            // ---- 在线接口
            textInput("翻译接口地址", "OpenAI 兼容的 base URL，例如 https://api.deepseek.com/v1",
                    prefs.trBase(), v -> {
                        prefs.setTrBase(v);
                        rebuildItems();
                    });

            textInput("翻译接口密钥", "保存在应用私有偏好中，用于调用翻译接口",
                    prefs.trKey(), v -> {
                        prefs.setTrKey(v);
                        rebuildItems();
                    });

            textInput("翻译接口模型名", "填端点要求的模型标识，例如 deepseek-chat / qwen-plus",
                    prefs.trModel(), v -> {
                        prefs.setTrModel(v.trim());
                        rebuildItems();
                    });

        } else if (translation == Prefs.TR_LOCAL) {
            // ---- 本地模型
            List<AsrModels.Model> mtModels = AsrModels.scanMt(this);
            if (mtModels.isEmpty()) {
                row("还没有本地翻译模型",
                        "把 .gguf 放进 " + AsrModels.mtPathForDisplay(this) + "（文件管理器能直接进）");
            } else {
                final String[] names = new String[mtModels.size()];
                int sel = 0;
                for (int i = 0; i < mtModels.size(); i++) {
                    AsrModels.Model m = mtModels.get(i);
                    names[i] = m.name + "（" + m.sizeText() + "）";
                    if (m.name.equals(prefs.mtModel())) sel = i;
                }
                final List<AsrModels.Model> list = mtModels;
                choice("本地翻译模型", "较大模型需要更多内存和计算时间",
                        names, sel, i -> {
                            prefs.setMtModel(list.get(i).name);
                            rebuildItems();
                        });
            }

            choice("本地翻译线程数", "增加线程可能影响视频播放流畅度",
                    ASR_THREADS, asrThreadIndex2(), i -> prefs.setMtThreads(Integer.parseInt(ASR_THREADS[i])));

            action("复制翻译模型目录路径", AsrModels.mtPathForDisplay(this),
                    () -> copyToClipboard(AsrModels.mtPathForDisplay(this)));

        }

        if (translation == Prefs.TR_API || translation == Prefs.TR_LOCAL) {
            switchItem("实时字幕也做翻译",
                    "关闭时仅在生成翻译字幕时使用，开启后可能增加延迟",
                    prefs.mtRealtime(), prefs::setMtRealtime);

        }

        if (translation == Prefs.TR_LOCAL) {
            section("推荐翻译模型");
            for (AsrModels.RecMt rec : AsrModels.RECOMMENDED_MT) {
                LinearLayout r = row(rec.label, rec.size + " · " + rec.note);
                TextView arrow = new TextView(this);
                arrow.setText("  ›");
                arrow.setTextColor(MUTED);
                arrow.setTextSize(15);
                r.addView(arrow);
                r.setOnClickListener(v -> openUrl(rec.url));
            }

        }
    }

    private void appearanceSettings() {
        section("界面风格 · 点击预览卡立即应用");
        for(int i:new int[]{FinishUi.GLASS,FinishUi.DECK,FinishUi.CLASSIC}){
            final int id=i;
            View preview=FinishUi.sample(this,i,i==prefs.materialStyle(),()->{
                if(prefs.materialStyle()==id)return;
                prefs.setMaterialStyle(id);
                AppCompatDelegate.setDefaultNightMode(App.nightModeOf(prefs.themeMode()));
                ui.post(()->{if(!isFinishing()&&!isDestroyed())recreate();});
            });
            currentGroup.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        }
        section("明暗模式");
        if(FinishUi.styled()){
            row("当前使用浅色界面","视频控件保持深色。选择经典原版，可恢复之前的明暗设置。");
            return;
        }

        choice("主题", "选择应用的外观，播放控制层始终使用深色",
                new String[]{"跟随系统", "亮色", "暗色"},
                prefs.themeMode(),
                v -> {
                    prefs.setThemeMode(v);
                    AppCompatDelegate.setDefaultNightMode(App.nightModeOf(v));
                    // 延到下一轮再重建：此刻单选框还没 dismiss，直接重建会让对话框挂在已销毁的 Activity 上。
                    // 之所以要手动重建，是因为 manifest 里为了不打断播放而声明了 uiMode，
                    // AppCompat 就不会自己重建了。
                    ui.post(this::recreate);
                });
    }

    private void aboutSettings() {
        section("关于");

        action("关于本应用", "作者、版本、包名与说明", this::showAbout);

        info("作者", AUTHOR);

        info("版本", versionLine());

        action("项目主页", PROJECT_URL_SHORT, this::openProjectPage);

        action("开源许可", "第三方依赖与致谢", this::showLicenses);

        action("查看使用指引", "重新看一遍启动页的用法与权限说明", () -> {
            prefs.setIntroRequested(true);
            finish();
        });

        action("设备并发解码能力", "看 MPC / 各 codec 的并发实例上限",
                () -> DeviceDiagnostics.showDiagnosticsOn(this));
    }

    private void openProjectPage() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL)));
        } catch (Throwable t) {
            toast("没有可打开链接的应用：" + PROJECT_URL);
        }
    }

    private void showAbout() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("关于视频墙")
                .setMessage(
                        "支持多路视频并发播放与动态布局的本地播放器。\n\n"
                                + "作者　　" + AUTHOR + "\n"
                                + "项目　　" + PROJECT_URL_SHORT + "\n"
                                + "包名　　" + getPackageName() + "\n"
                                + "版本　　" + versionLine() + "\n"
                                + "构建　　Java 17 · Material 3\n"
                                + "平台　　minSdk 24 / targetSdk 36\n\n"
                                + "本地视频播放和离线语音识别在设备上完成。\n"
                                + "开启在线翻译后，字幕文本会发送至你配置的服务。\n\n"
                                + "之所以做成「多路同屏」而不是普通播放器，是因为手机的并发解码能力"
                                + "有硬件上限 —— 设置里那个「设备并发解码能力」就是给我们看这个上限的。")
                .setPositiveButton("关闭", null)
                .show();
    }

    private void showLicenses() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("开源许可与致谢")
                .setMessage(
                        "【第三方依赖】\n"
                                + "应用使用的主要组件：\n\n"
                                + "· Material Components for Android\n"
                                + "　com.google.android.material:material 1.14.0\n"
                                + "　Apache License 2.0 —— 提供 Material 3 主题、组件样式、\n"
                                + "　点击涟漪反馈，以及明暗两套配色（DayNight）的切换能力。\n\n"
                                + "· AndroidX SwipeRefreshLayout 1.1.0（Apache 2.0）\n· whisper.cpp（本地语音识别）\n· llama.cpp（本地翻译）\n\n平台组件：\n"
                                + "· 视频解码与渲染　android.media.MediaPlayer / android.view.TextureView\n"
                                + "· 媒体库读取　　　android.provider.MediaStore\n"
                                + "· 偏好存储　　　　android.content.SharedPreferences\n"
                                + "· 图标　　　　　　自行绘制（矢量 + tools/make_icon.py 生成的位图）\n\n"
                                + "【参考与致谢】\n"
                                + "· 最初的交互骨架来自一份 Tasker「Java 代码」脚本\n"
                                + "　（悬浮球 + 目录列表 + 信息流 + 内联 VideoView 播放），\n"
                                + "　本应用在此基础上重写为正规 Activity 并逐步重构。\n"
                                + "· 设置页的条目分类方式（开关项 / 可选项 / 分组标题）\n"
                                + "　参考了 NextPlayer（github.com/anilbeesetti/NextPlayer，GPL-3.0）\n"
                                + "　的信息架构；未复制其任何代码，本应用与该项目无衍生关系。\n"
                                + "· 并发硬解会话数的规范依据：Android 兼容性定义（CDD）\n"
                                + "　第 2.2.7.1 节与 MEDIA_PERFORMANCE_CLASS 补充文档。")
                .setPositiveButton("关闭", null)
                .show();
    }

    private static int indexOfTimeout(int ms) {
        for (int i = 0; i < Prefs.HIDE_TIMEOUTS.length; i++) {
            if (Prefs.HIDE_TIMEOUTS[i] == ms) return i;
        }
        return 2;
    }

    // ------------------------------------------------- 不显示的文件夹

    private static class Bucket {
        final long id;
        final String name;

        Bucket(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** 只显示个数，点了才去查文件夹列表 —— 避免每次进设置页都扫一遍媒体库。 */
    private void foldersExclusionItem() {
        int n = Prefs.parseFolders(prefs.excludedFolders()).size();
        LinearLayout r = row("隐藏文件夹",
                n > 0 ? ("已隐藏 " + n + " 个，取消勾选后保存即可恢复") : "长按文件夹可隐藏，也可以在这里批量管理");

        TextView value = new TextView(this);
        value.setText(n > 0 ? String.valueOf(n) : "");
        value.setTextColor(VALUE);
        value.setTextSize(14);
        r.addView(value);

        TextView arrow = new TextView(this);
        arrow.setText("  ›");
        arrow.setTextColor(MUTED);
        arrow.setTextSize(15);
        r.addView(arrow);

        r.setOnClickListener(v -> loadBucketsThen());
    }

    private void loadBucketsThen() {
        pool.execute(() -> {
            final List<Bucket> buckets = queryBuckets();
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (buckets.isEmpty() && Prefs.parseFolders(prefs.excludedFolders()).isEmpty()) {
                    toast("媒体库里没有文件夹");
                    return;
                }
                showFolderPicker(buckets);
            });
        });
    }

    private List<Bucket> queryBuckets() {
        LinkedHashMap<Long, String> map = new LinkedHashMap<>();
        Cursor c = null;
        try {
            c = getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[]{
                            MediaStore.Video.Media.BUCKET_ID,
                            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
                            Build.VERSION.SDK_INT>=29?MediaStore.Video.Media.RELATIVE_PATH:MediaStore.Video.Media.DATA},
                    null, null, null);
            if (c != null) {
                int iId = c.getColumnIndex(MediaStore.Video.Media.BUCKET_ID);
                int iName = c.getColumnIndex(MediaStore.Video.Media.BUCKET_DISPLAY_NAME);
                while (c.moveToNext()) {
                    long id = iId >= 0 ? c.getLong(iId) : 0L;
                    if (map.containsKey(id)) continue;
                    String name = iName >= 0 ? c.getString(iName) : null;
                    String path=c.getString(2);
                    if(path!=null&&Build.VERSION.SDK_INT<29)path=new java.io.File(path).getParent();
                    if(path!=null&&!path.isEmpty())name=path;
                    map.put(id, name == null || name.isEmpty() ? "未分类" : name);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        List<Bucket> out = new ArrayList<>();
        for (Map.Entry<Long, String> e : map.entrySet()) {
            out.add(new Bucket(e.getKey(), e.getValue()));
        }
        return out;
    }

    private void showFolderPicker(List<Bucket> buckets) {
        // 已被排除、但当前媒体库里已经找不到的文件夹也要进候选，
        // 否则用户没有地方取消它。
        LinkedHashMap<Long, String> current = Prefs.parseFolders(prefs.excludedFolders());
        LinkedHashMap<Long, String> all = new LinkedHashMap<>();
        for (Bucket b : buckets) all.put(b.id, b.name);
        for (Map.Entry<Long, String> e : current.entrySet()) {
            if (!all.containsKey(e.getKey())) {
                all.put(e.getKey(), e.getValue() + "（已不在媒体库）");
            }
        }

        final List<Long> ids = new ArrayList<>(all.keySet());
        final List<String> names = new ArrayList<>(all.values());
        final boolean[] checked = new boolean[ids.size()];
        for (int i = 0; i < ids.size(); i++) checked[i] = current.containsKey(ids.get(i));

        new MaterialAlertDialogBuilder(this)
                .setTitle("勾选隐藏，取消勾选恢复")
                .setNeutralButton("全部恢复",(dialog,which)->new MaterialAlertDialogBuilder(this)
                    .setMessage("在媒体库中重新显示所有已隐藏的文件夹？").setNegativeButton("取消",null)
                    .setPositiveButton("全部显示",(d,i)->{prefs.setExcludedFolders("");rebuildItems();toast("已全部显示");}).show())
                .setMultiChoiceItems(names.toArray(new String[0]), checked,
                        (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("保存", (dialog, which) -> {
                    LinkedHashMap<Long, String> picked = new LinkedHashMap<>();
                    for (int i = 0; i < ids.size(); i++) {
                        if (checked[i]) picked.put(ids.get(i), current.containsKey(ids.get(i))?current.get(ids.get(i)):names.get(i));
                    }
                    prefs.setExcludedFolders(Prefs.formatFolders(picked));
                    toast(picked.isEmpty() ? "已全部显示" : ("已隐藏 " + picked.size() + " 个文件夹"));
                    rebuildItems();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 保存后重建整个列表，让条目的摘要（已隐藏 N 个）立刻同步。 */
    private void rebuildItems() {
        container.removeAllViews();
        currentGroup = null;
        buildItems();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private String versionLine() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Exception e) {
            return "-";
        }
    }

    // ------------------------------------------------------------- 条目控件

    /** 每个设置组只绘制一次背景，条目之间使用内缩分隔线。 */
    private void section(String text) {
        TextView heading = new TextView(this);
        heading.setText(text);
        heading.setTextSize(FinishUi.styled()?17:16);
        heading.setTextColor(SECTION);
        heading.setTypeface(android.graphics.Typeface.create(
                "sans-serif-medium", android.graphics.Typeface.NORMAL));
        FinishUi.heading(heading);
        heading.setPadding(d(6), d(20), d(6), d(9));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        container.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        currentGroup = new LinearLayout(this);
        currentGroup.setOrientation(LinearLayout.VERTICAL);
        currentGroup.setBackground(WallUi.surface(this, CARD, WallUi.CARD_RADIUS));
        currentGroup.setClipToOutline(true);
        container.addView(currentGroup, new LinearLayout.LayoutParams(-1, -2));
    }

    private LinearLayout row(String title, String desc) {
        if (currentGroup == null) section("设置");
        if (currentGroup.getChildCount() > 0) {
            View divider = new View(this);
            divider.setBackgroundColor(STROKE);
            LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(
                    -1, Math.max(1, d(0.5f)));
            line.setMargins(d(16), 0, d(16), 0);
            currentGroup.addView(divider, line);
        }

        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setMinimumHeight(d(58));
        r.setPadding(d(16), d(14), d(16), d(14));
        r.setBackground(WallUi.ripple(this, Color.TRANSPARENT, 0, VALUE));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, d(10), 0);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(17);
        col.addView(t);
        if (desc != null && !desc.isEmpty()) {
            TextView detail = new TextView(this);
            detail.setText(desc);
            detail.setTextColor(MUTED);
            detail.setTextSize(15);
            detail.setLineSpacing(d(2), 1f);
            detail.setPadding(0, d(5), 0, 0);
            col.addView(detail);
        }
        r.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        currentGroup.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    // -------------------------------------------------------- 语音识别（实时字幕）

    // 语言档位定义在 AsrModels 里 —— 播放页的字幕弹窗也要用同一份，避免两处漂移
    private static final String[] ASR_THREADS = {"1", "2", "3", "4", "6", "8"};
    private static final int REQ_PICK_MODEL = 2001;

    private int asrLangIndex() {
        return AsrModels.langIndex(prefs.asrLanguage());
    }

    private int asrThreadIndex() {
        String cur = String.valueOf(prefs.asrThreads());
        for (int i = 0; i < ASR_THREADS.length; i++) {
            if (ASR_THREADS[i].equals(cur)) return i;
        }
        return 3;   // 默认 4 线程
    }

    private int asrThreadIndex2() {
        String cur = String.valueOf(prefs.mtThreads());
        for (int i = 0; i < ASR_THREADS.length; i++) {
            if (ASR_THREADS[i].equals(cur)) return i;
        }
        return 3;
    }

    /** 挑模型文件。用 SAF，不需要任何存储权限。 */
    private void pickModelFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_PICK_MODEL);
        } catch (Throwable t) {
            toast("这台设备没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK_MODEL || resultCode != RESULT_OK || data == null) return;

        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) uris.add(u);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (!uris.isEmpty()) importModelFiles(uris);
    }

    /** 把选中的文件拷进模型目录。几百 MB 的模型要拷几十秒，所以放后台线程。 */
    private void importModelFiles(List<Uri> uris) {
        toast("开始导入 " + uris.size() + " 个文件…");
        final java.io.File dir = AsrModels.rootDir(this);
        new Thread(() -> {
            int ok = 0;
            for (Uri u : uris) {
                String name = fileNameOf(u);
                if (name == null || name.isEmpty()) continue;
                java.io.File dst = new java.io.File(dir, name);
                try (java.io.InputStream in = getContentResolver().openInputStream(u);
                     java.io.OutputStream out = new java.io.FileOutputStream(dst)) {
                    if (in == null) continue;
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    ok++;
                } catch (Throwable t) {
                    Log.w("Settings", "导入失败: " + name, t);
                }
            }
            final int done = ok;
            runOnUiThread(() -> {
                toast("已导入 " + done + " 个文件");
                rebuildItems();
            });
        }, "asr-import").start();
    }

    private String fileNameOf(Uri u) {
        try (android.database.Cursor c = getContentResolver()
                .query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String s = c.getString(idx);
                    if (s != null && !s.isEmpty()) return s;
                }
            }
        } catch (Throwable ignored) {
        }
        String p = u.getLastPathSegment();
        if (p == null) return null;
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    private void copyToClipboard(String text) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("path", text));
                toast("路径已复制到剪贴板");
            }
        } catch (Throwable t) {
            toast("复制失败：" + text);
        }
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            copyToClipboard(url);
            toast("没有可用浏览器，链接已复制");
        }
    }

    /** 一行可编辑文本：点开弹一个输入框。 */
    private void textInput(String title, String desc, String value, OnText onChange) {
        LinearLayout r = row(title, desc);
        TextView v = new TextView(this);
        v.setTextColor(VALUE);
        v.setTextSize(14);
        v.setMaxLines(1);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        boolean sensitive = "翻译接口密钥".equals(title);
        v.setText(value == null || value.isEmpty() ? "未设置"
                : sensitive ? "••••••••" : value);
        v.setMaxWidth(d(120));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        r.addView(v, lp);

        TextView arrow = new TextView(this);
        arrow.setText("  ›");
        arrow.setTextColor(MUTED);
        arrow.setTextSize(15);
        r.addView(arrow);

        r.setOnClickListener(view -> {
            android.widget.EditText input = new android.widget.EditText(this);
            if (sensitive) {
                input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                if (Build.VERSION.SDK_INT >= 26) {
                    input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                }
            }
            input.setText(value == null ? "" : value);
            input.setSelectAllOnFocus(true);
            input.setTextSize(16);
            int pad = d(16);
            input.setPadding(pad, pad, pad, pad);

            new MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setView(input)
                    .setPositiveButton("保存", (dlg, w) -> onChange.on(input.getText().toString()))
                    .setNegativeButton("取消", null)
                    .show();
        });
    }

    private interface OnText {
        void on(String value);
    }

    private void switchItem(String title, String desc, boolean value, OnBool onChange) {
        LinearLayout r = row(title, desc);
        MaterialSwitch sw = new MaterialSwitch(this);
        sw.setSwitchMinWidth(d(58));
        int[][] states = {{android.R.attr.state_checked}, {}};
        boolean dark = Color.red(BG) < 128;
        sw.setTrackTintList(new android.content.res.ColorStateList(states,
                new int[]{dark ? 0xFF44C69D : 0xFF008452, dark ? 0xFF526174 : 0xFFCDD5E1}));
        sw.setThumbTintList(new android.content.res.ColorStateList(states,
                new int[]{dark ? 0xFF102B24 : Color.WHITE, dark ? 0xFFF1F5F9 : 0xFF475569}));
        if(FinishUi.styled()){
            sw.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{VALUE,FinishUi.current()==FinishUi.GLASS?0xffa5bacf:0xffb3a896}));
            sw.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{Color.WHITE,TEXT_PRIMARY}));
        }
        sw.setContentDescription(title);
        sw.setChecked(value);
        sw.setOnCheckedChangeListener((CompoundButton b, boolean checked) -> onChange.apply(checked));
        r.addView(sw);
        r.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
    }

    private void choice(String title, String desc, String[] options, int index, OnInt onChange) {
        LinearLayout r = row(title, desc);
        TextView value = new TextView(this);
        value.setTextColor(VALUE);
        value.setTextSize(14);
        value.setMaxWidth(d(120));
        value.setTextSize(15);
        value.setPadding(d(8), d(6), d(8), d(6));
        value.setBackground(WallUi.surface(this, Palette.of(this).chip, 9));
        value.setMaxLines(3);
        value.setEllipsize(android.text.TextUtils.TruncateAt.END);
        final int[] selected = {Math.max(0, Math.min(index, options.length - 1))};
        value.setText(options[selected[0]]);
        r.addView(value);

        TextView arrow = new TextView(this);
        arrow.setText("  ›");
        arrow.setTextColor(MUTED);
        arrow.setTextSize(15);
        r.addView(arrow);

        r.setOnClickListener(view -> new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(options, selected[0], (dialog, which) -> {
                    selected[0] = which;
                    value.setText(options[which]);
                    dialog.dismiss();
                    onChange.apply(which);
                })
                .setNegativeButton("取消", null)
                .show());
    }

    private void action(String title, String desc, Runnable r) {
        LinearLayout item = row(title, desc);
        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextColor(VALUE);
        arrow.setTextSize(24);
        item.addView(arrow);
        item.setOnClickListener(v -> r.run());
    }

    private void info(String title, String value) {
        LinearLayout r = row(title, null);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(MUTED);
        v.setTextSize(15);
        r.addView(v);
    }

    private int d(float v) {
        return (int) (v * dp);
    }
}
