# 视频墙 VideoWall

## VideoWall v4.0 · 多路视频墙

- 支持动态宫格、横排、顶部固定和主副屏布局。长按编号交换位置，拖动分隔把手调整比例。
- 上下滑换片、左右滑调进度、双指缩放和平移。长按布局键管理窗口、换源与收藏。
- 点击播放键旁的「自动换片」，开启定时随机、播完随机或同目录顺序播放。支持逐路来源、倒计时和锁定。
- 长按音频键独立混音，支持单路独听、焦点增强和静音。首页可恢复最近的视频墙。
- 设置按场景分类，保留本地字幕识别及翻译设置。

Android 7.0+，ARM64 / ARMv7。最多选择 16 路，实际并发取决于设备和视频规格。仅支持本地视频。使用项目正式签名的旧版可覆盖安装。

下方旧版说明如有差异，以 v4.0 界面为准。

- 项目地址：<https://github.com/AZNixl/VideoWall>
- **下载**：<https://github.com/AZNixl/VideoWall/releases> —— 取 `VideoWall-<版本>-release.apk`，用发布密钥签名
- 包名 `com.aznixl.videowall` · minSdk 24 / targetSdk 36
- 界面组件使用 **Material Components**（Material 3 主题 + 明暗切换）
- 视频解码/渲染全部走平台 API：`TextureView` / `MediaPlayer`
- 版本历史与踩坑记录见 [CHANGELOG.md](CHANGELOG.md)

最初的东西是一份 Tasker「Java 代码」动作里的 650 行内嵌脚本，本工程把它重写成正规 `Activity`，
再按实际使用反馈迭代了十几版。

---

## 1. 它能做什么

### 挑片

- 按文件夹浏览（`MediaStore` 的 `BUCKET_ID` 归组）
- 首页可切**单列列表**或**两列网格** —— 这一档**贯穿两级**：点进文件夹后的视频列表也是两列卡片
- **下拉刷新**重新扫描媒体库（不用重启应用）
- 顶栏第二个图标键开**浏览设置**弹窗：排布 + 文件夹排序 + 视频排序
  （名称 / 时长 / 大小 / 日期；顺序的措辞随依据变 —— `A → Z`、`最短优先`、`最新优先`……）
- 文件夹可以在设置里排除掉，首页不再出现
- 会记住上次选的那 4 个视频

### 播放

- **两种排布**：2×2 网格 / 一字排开（1×4），手动切换
  - 排布**不随系统横竖屏自动改**；但旋转时 Activity 不重建，画面跟着屏幕转
- 不足 4 个时按数量**弹性铺满**，不留黑格
- **逐格独立控制**：每格自己的 后退 / 播放暂停 / 前进 / 全屏，加独立进度条
- **放大为全屏**：某一格独占整屏，其余几路暂停（不是释放）；还原时按原状态续起
- **播放时隐藏信息**：进度条/文件名/编号默认只在唤出控制条时出现
- **续播或从头播**：可记住每路看到哪儿，也能一键清空
- **音频两档**：四路同时出声 / 只让选中格出声（选中格会带强调色描边）
- **单视频专属体验**（只播一路，或把某一路放大到全屏时自动启用）：
  | 操作 | 行为 |
  |---|---|
  | 单击画面 | 暂停 / 继续 |
  | 双击画面 | 快进 10 秒 |
  | 左半屏上下滑 | 亮度（只改本窗口，不动系统设置） |
  | 右半屏上下滑 | 音量（系统媒体音量） |
  | 顶栏额外两键 | **A-B 循环** ｜ **字幕** |

  多路播放时这些全部关闭 —— 四宫格里做全屏手势既没地方滑，也容易误触。
- **实时语音字幕**（同样只在单视频时）：没有字幕文件也能看 —— 用 whisper.cpp 在你手机上
  离线识别音轨，边看边出字幕。**识别跑在播放头前面 60 秒**，所以基本看不到"等字幕"。
  实测 8 秒音频识别约 1.5 秒（5.5 倍实时）。模型自己下、自己放，见 §7。

### 界面

- Material 3，**亮色 / 暗色 / 跟随系统**三档，首页顶栏一键切换
- 播放页浮层为保证可读性固定深色（压在不确定亮度的视频上，跟主题走反而会糊）
- 首次启动有介绍页：用法 + 权限用途 + 拒绝授权后的补救路径

### 起了问题能看见

- 起播前预检：有 4K / 多路 2K 时先给结论性提醒（可勾「不再提醒」）
- 每一格用自己的 `setOnErrorListener`，把分辨率、错误码、可能原因画在格子上
- 设置页有诊断：`MEDIA_PERFORMANCE_CLASS`、各 codec 的并发实例上限、
  以及每个文件"平台会派哪个解码器（硬解/软解）"

---

## 2. 交互流程

### 首页（挑片）

```
文件夹列表
  · 顶栏：视频墙 ｜ [主题图标] ｜ [排布图标] ｜ [设置图标]
  │        主题：☀ 亮色 / ☾ 暗色 / A 跟随系统（三档循环）
  │        排布：▤ 列表 / ▦ 两列网格（同时作用于文件夹内部）
  └─ 点文件夹 → 视频列表，点一下勾选（最多 4 个）
       · 底部 4 个槽位显示已选，点槽位可移除
       └─ 「开始播放 · N 路」→（有 4K 时先弹性能提醒）
```

### 播放页

```
沉浸式铺满全屏
  · 点画面任意处 = 选中该格 + 唤出菜单（不改播放状态）
  · 格内底部（从上到下）：编号 + 文件名 + 分辨率 + 编码 ｜ 逐格控制条 ｜ 进度条
      逐格控制条：[« 后退] [⏯ 播放暂停] [» 前进] [⛶ 全屏]
      2 列以内四格都显示；1×4、1×3 时每格太窄，只给选中格显示
      最下排的控件按底部手势区往上抬；首列/末列的进度条按左右手势区往里缩
  · 选中格：强调色描边 + 编号变白
  · 收起：静置后自动隐藏（时长可设），没有单独的手动收起入口
  · 顶栏（唯一的浮层，5 个图标键）：
      [← 返回] [⏯ 播放/暂停·全局] [↻ 全部重播] [▦ 布局切换] [🎧 音频切换]
      图标表示"当前是什么"：在播显暂停、排布显当前排布、音频显当前档
```

**为什么点格子不切播放/暂停**：原来「控制条收起时唤出控制条、控制条已显示时切播放/暂停」
是同一个手势承担两件事 —— 想选中一格（比如切到「单路音频」后指定哪格出声）时手一抖就把它暂停了。
现在**点击只做"选中"**，播放/暂停交给格内那排的按键，语义唯一、可预期。

---

## 3. 设置项

| 分组 | 条目 | 默认 |
|---|---|---|
| 外观 | 主题：跟随系统 / 亮色 / 暗色 | 跟随系统 |
| 排布与显示 | 排布模式：2×2 网格 / 一字排开（1×4） | 2×2 |
| | 不足 4 个时自动铺满 | 开 |
| | 起播前检查分辨率 | 开 |
| | 播放时一直显示进度条 / 文件名 / 格子编号 | 关 |
| | 控制条自动隐藏：从不 / 2s / 4s / 8s | 4s |
| 音频 | 音频模式：四路同时出声 / 只让选中格出声 | 四路同时 |
| 播放行为 | 开始播放时：从头播放 / 继续播放 | 从头播放 |
| | 清除已记住的播放进度 | — |
| | 自动起播 / 单个循环 / 播放中常亮 / 记住上次选的视频 | 开 / 关 / 开 / 开 |
| 媒体库 | 列表显示缩略图 / 不显示的文件夹 / 文件夹排序 / 视频排序 | 开 / 无 / 数量 / 时间 |
| 关于 | 关于本应用、作者、版本、项目主页、开源许可、查看使用指引、设备并发解码能力 | — |

---

## 4. 关于 4K 与并发解码

**4 路 4K 在手机上是做不到的，这是硬件限制，不是软件问题。**

Android 兼容性定义（CDD）对声明了 `MEDIA_PERFORMANCE_CLASS` 的设备给出的并发硬解会话下限：

| MPC 档位 | 并发实例数（任意 codec 组合） | 分辨率 |
|---|---|---|
| 10 | 2 | 720p@30 |
| 20 | 4 | 720p@30 |
| 30 / 31 | 6 | 720p@30 |
| 33 | 6 | 1080p@30 |
| 34 / 35 | 6 = 3×1080p30 + 3×4K30 | 混合 |

即使最高的 34/35 档也只保证 **3 路 1080p + 3 路 4K**，而 4K 解码器通常只能同时开 1～2 个。
真实瓶颈往往是**内存带宽**，不是实例计数。

应用的做法是「让失败可读」：起播前给结论性提醒（可勾「不再提醒」）→
失败的那一格显示分辨率与错误码 → 还有 ≥2 路在播时问一次「保留 2 路」。

### 解码器能不能调？—— 现在不能

`MediaPlayer` / `VideoView` **不提供**选择解码器的 API：平台自己从 `MediaCodecList` 里挑，
既不能强制软解，也没有"降级到 1080p 解码"（本地文件只有一个码流）。

所以本项目只做到**如实报告**：用 `findDecoderForFormat()` 告诉你
平台**会**用哪个解码器、是硬解还是软解、并发上限多少。
注意那是**预测值** —— `MediaPlayer` 最终实际用了哪个并不对外开放，无法从应用层确认。

真要能选，得换 Media3 / ExoPlayer（它允许自定义 `MediaCodecSelector`）。

---

## 5. 工程结构

| 文件 | 职责 |
|---|---|
| `MainActivity.java` | 介绍页 / 选择页 / 播放页三段式界面、排布、逐格控制、预检、诊断 |
| `SettingsActivity.java` | 设置页 |
| `Prefs.java` | 全部设置项的唯一入口 + 各处序列化格式 |
| `Palette.java` | 从当前主题解析界面用色 |
| `App.java` | Application，按设置决定明暗模式 |
| `tools/make_icon.py` | 从同一套几何生成各密度 PNG 图标与预览图 |
| `res/drawable/ic_*.xml` | 13 个手写矢量图标 |

界面**全部是代码里手工搭的**（没有布局 XML），所以颜色不能是写死的常量：

1. `attrs.xml` 定义 11 个主题属性
2. `values/themes.xml`（亮）与 `values-night/themes.xml`（暗）用**同名 style** 分别赋值
3. `Palette.of(context)` 在 Activity 的 `onCreate` 里一次性解析成字段

---

## 6. ABI：v7a / v8a 都支持

包内 `0 个 .so`、没有 `lib/` 目录，只有 dex —— **纯 Java 应用，架构无关**，
armeabi-v7a / arm64-v8a / x86 都能装。
视频解码走系统自带的 `MediaCodec`（由系统按 CPU 架构提供），不打包进 APK。

---

## 7. 编译与发布签名

### fork 之后怎么构建

**不需要任何密钥、不需要改任何文件**，克隆下来直接编：

```bash
git clone https://github.com/AZNixl/VideoWall.git
cd VideoWall
./gradlew assembleDebug        # Windows 用 gradlew.bat
```

前提只有两个：**JDK 17** 和**能用的 Android SDK**（`compileSdk 36` / `build-tools 36.0.0`）。
SDK 位置要么写进 `local.properties`（`sdk.dir=...`，这个文件已 gitignore），
要么设 `ANDROID_HOME` 环境变量 —— 两者有一个就行。

依赖只有 Material 3 和一个下拉刷新库，都会从 Maven Central 正常拉取。
APK 里**没有 native 库**，所以不用配 NDK，任何 ABI 都能跑（见 §6）。

> `gradlew`、`gradle-wrapper.jar`、`.gitattributes`（统一 LF）都已入库 ——
> 这四样缺任何一样，别人克隆下来就编不动。`.gitattributes` 尤其容易被忽略：
> 它不在的话，Windows 上提交会把 `gradlew` 变成 CRLF，
> Linux/macOS 执行时报 `bad interpreter`。

### 实时字幕的 .so 是怎么来的

`app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}/libwhisper_jni.so` 是用 NDK 编的 whisper.cpp
（约 2.8MB，两个 ABI 合计）。**源码和构建命令在 `tools/whisper-jni/`**，需要重编时按那里的注释走。

之所以把产物提交进仓库、而不是接到 Gradle 的 `externalNativeBuild`：那样每次 CI 构建
都要装 NDK 并重编一遍 ggml + whisper（几分钟），而且 AGP 自动下载 NDK 在 GitHub Actions 上不稳。
提交预编译 .so 让 CI 完全不需要 NDK。

### 发布签名

需要 JDK 17 + Android SDK（`compileSdk 36`，`build-tools 36.0.0`）。

```bash
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

签名材料按顺序找两处，都没有时 release **退回 debug 签名**
（保证 `assembleRelease` 在任何机器上都能出可安装的包）：

1. `keystore.properties`（已 gitignore，永不入库）
2. CI 环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`

生成自己的密钥：

```bash
keytool -genkeypair -v -keystore keystore/videowall-release.jks \
  -alias videowall -keyalg RSA -keysize 2048 -validity 10950 \
  -dname "CN=你的名字, OU=VideoWall, O=你的组织, C=CN"

cat > keystore.properties <<'EOF'
storeFile=keystore/videowall-release.jks
storePassword=...
keyAlias=videowall
keyPassword=...
EOF
```

CI 上让它签正式包，在仓库 Secrets 里加四个值：
`KEYSTORE_BASE64`（`base64 -w0 keystore/videowall-release.jks` 的输出）、
`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。

推 `v*` 标签会自动发一个 Release 并附上 APK。

---

## 8. 已知边界

- **渲染层是 `VideoView`/`MediaPlayer`**，不是 Media3/ExoPlayer。没有字幕、音轨选择、网络源、播放列表
- **解码器不可指定**（见 §4）
- **字幕只支持外挂 `.srt`**：内嵌字幕轨（mov_text / 3GPP）的字节格式因封装而异，
  要按格式分别解析，本版没做。自动查找同名 `.srt` 只在文件已进媒体库、
  且当前权限看得到时才有效 —— Android 13+ 只授了 `READ_MEDIA_VIDEO` 时基本查不到，
  这时会弹系统文件选择器让你手动挑一个。编码按 UTF-8 试，失败转 GB18030（中文字幕常见 GBK）
- **实时字幕的翻译**：三档 —— 原文 / 英文（Whisper 内置，离线）/ 中文（在线接口）。
  英文那档只能出英文（Whisper 的 `translate` 任务在预训练时就固定成「任意语言 → 英文」）；
  中文必须走在线接口，在「设置 → 实时字幕 → 翻译接口」填一个 OpenAI 兼容的
  base URL / key / model（DeepSeek、通义、智谱都行）。**选中文时，识别出的字幕文本会发到该接口**，
  不想让文本出设备就用前两档
- **实时字幕的模型要自己下**：`ggml-*.bin`（Tiny q5_1 约 32MB）从 hf-mirror 下，
  丢进 `/sdcard/Android/media/com.aznixl.videowall/asr/` 即可（用文件管理器直接能进去）。
  应用不代下 —— 你选哪个模型、放哪儿，自己说了算
- 没有「1 主 3 副」布局
- 每格可播放/暂停/seek/全屏，但**没有逐格音量**（要单独出声就切「单路」再点那一格）
- **四路同时出声时未处理 `AudioManager` 音频焦点**：交给系统混音，能同时响；
  但接电话或其他 App 抢焦点时行为未定义
- `onStop` 后不自动恢复播放，回到前台需手动点播放
- 未做视频缩放模式（适应/裁剪/拉伸）—— 原因见 [CHANGELOG](CHANGELOG.md) 末节
- 引入 Material 后 APK 约 5.6 MB（AppCompat + Material 的资源占大头）
