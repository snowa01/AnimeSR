<div align="center">

# Mirror Player

**基于 `libmpv` (`gpu-next`) 的 Android 动漫实时神经网络超分辨率与 10-bit 硬件 HDR10 播放器**

*A high-efficiency Android video player featuring resolution- and bitrate-adaptive GLSL neural super-resolution, dual GPU-API power orchestration, and a 10-bit Vulkan `BT.2020 PQ` hardware HDR10 pipeline.*

[![Release](https://img.shields.io/github/v/release/snowa01/Mirror-Player?color=2563EB&label=Release)](https://github.com/snowa01/Mirror-Player/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(arm64--v8a)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Stack](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Backend](https://img.shields.io/badge/Renderer-libmpv%20%2F%20libplacebo-0EA5E9)](https://mpv.io/)
[![License](https://img.shields.io/badge/License-MIT-64748B.svg)](LICENSE)

</div>

---

## 概述

**Mirror Player** 面向 Android 高分辨率平板与大屏移动设备设计，旨在在移动端有限的功耗与显存预算内，实现接近桌面级质量的动漫实时画质重建与硬件 HDR10 呈现。

项目以 `SurfaceView` + `libmpv` (`gpu-next` / `libplacebo`) 为核心，围绕移动端动漫播放中常见的**压缩模糊、边缘白光晕、色度渗色、柔和区域硬化、色块误生假线及高刷功耗偏高**等工程问题进行了系统性重构：

- **双开关极简交互**：画质面板仅暴露「超分」与「硬件 HDR」两项独立控制及实时原画对比；分辨率分流、码率判定、前置降噪、抗锯齿顺序及 GPU 后端切换均由引擎自动编排。
- **零掉帧与能效优先**：纯 SDR 场景锁定低功耗 OpenGL ES 管线；仅在启用硬件 HDR 或播放原生 HDR10/HLG 片源时无缝切换至 Vulkan 10-bit `BT.2020 PQ` 交换链，并支持全屏息条后自适应降频至视频原生整数倍刷新率（`48Hz / 60Hz`）。

---

## 画质对比实测

以下对比图均采集自真机（Xiaomi Pad 9 Pro Max，`3408×2272`，纯 SDR OpenGL ES 输出），采用**同一暂停帧即时切换原画 / 超分**的方式获取原始屏幕输出，未经过任何后期锐化或调色处理。

### 1. 1080p 原生片源超分对比（`1080p → 4K` 管线）

> **测试管线**：`AnimeCleanLite (LUMA + CHROMA)` → `CfL_Prediction_Lite` → `Anime4K_Restore_CNN_M`（各向同性线条掩码）→ `Anime4K_Upscale_CNN_x2_M` → `CAS (SCALED)` → `PostFused (SCALED)`

![1080p Super-Resolution Comparison](docs/images/compare_1080p.png)

<p align="center"><sub>从左至右：人物全景与局部放大区域（蓝框） ｜ 原画 1080p（Spline36） ｜ <b>Mirror 超分（1080p → 4K，蓝框标示）</b></sub></p>

**观察要点**：
- **线条清晰度与实度**：睫毛、刘海细线与眼眶轮廓显著收紧且保持实黑，避免传统锐化导致的线条削窄与断裂。
- **零白光晕与零假线**：亮部严格受限于局部 3×3 最大亮度 `mxY3`，消除逆光边缘白边；鼻梁高光与脸颊明暗色块交界保持纯色块过渡，未产生多余暗线。
- **柔和渐变保护**：面部阴影与背景散景的柔和过渡保持自然，无硬化或涂抹伪影。

---

### 2. 720p 压缩片源超分对比（`720p → 1440p` 旗舰 VL 管线）

> **测试管线**：`AnimeCleanLite (LUMA + CHROMA)` → `CfL_Prediction_Lite` → `Anime4K_Clamp_Highlights` → `Anime4K_Upscale_Denoise_CNN_x2_VL`（147 KB，8 通道）→ `CAS (SCALED)` → `PostFused (SCALED)`

![720p Super-Resolution Comparison](docs/images/compare_720p.png)

<p align="center"><sub>从左至右：人物全景与局部放大区域（蓝框） ｜ 原画 720p（Spline36） ｜ <b>Mirror 超分（720p → 1440p 旗舰 VL，蓝框标示）</b></sub></p>

**观察要点**：
- **压缩模糊重建**：720p 原片中模糊发虚的眉毛、睫毛与发丝线条重建为平滑连续的高分辨率轮廓，消除 H.264 振铃与蚊式噪点。
- **洁净底色与色度还原**：前置色度双边去色斑配合亮度引导色度重建（CfL），发色高光与瞳孔边缘干净通透，无彩边渗色。
- **细节与柔光兼顾**：发丝交叉处无团块粘连，脸颊腮红与高光渐变过渡细腻平滑。

---

## 系统渲染架构

```mermaid
flowchart LR
    A["媒体输入<br/>本地存储 / SAF fdclose / 网络流"] --> B["硬件解码<br/>mediacodec-copy / mediacodec"]
    B --> C{"流属性分类器<br/>分辨率 · 平均码率 · 编码格式"}

    C -->|"≤ 800p (720p)"| D1["Pre-Clean Y+UV → CfL<br/>Clamp → Denoise_CNN_x2_VL (1440p)"]
    C -->|"低码率 1080p<br/>H.264 ≤ 1.85M / HEVC ≤ 1.05M"| D2["Pre-Clean Y+UV → CfL<br/>Catmull-Rom 810p → Denoise_VL (2.9K)"]
    C -->|"常规 / 高码率 1080p"| D3["Pre-Clean Y+UV → CfL<br/>Restore_CNN_M → Upscale_CNN_x2_M (4K)"]
    C -->|"1440p / 4K 原生"| D4["CfL_Prediction_Lite<br/>跳过 2× 神经放大"]

    D1 & D2 & D3 & D4 --> E["缩放与防振铃<br/>spline36 / catmull_rom (antiring=0.85)"]
    E --> F["SCALED 后处理 (BT.709, 无黑边)<br/>CAS (0.34) → PostFused (4-Tap 切线 AA + 暗脊补实)"]

    F --> G{"输出色彩空间路由"}
    G -->|"SDR 模式"| H1["OpenGL ES<br/>BT.709 省电直出"]
    G -->|"硬件 HDR / 原生 HDR10"| H2["Vulkan (androidvk)<br/>10-bit BT.2020 PQ + AnimeHDR_PQ (OUTPUT)"]

    H1 & H2 --> I["SurfaceView 显示合成<br/>息条自动锁定 48Hz / 60Hz 原生整数倍帧率"]
```

---

## 核心技术设计

### 1. 分辨率与码率自适应超分策略

移动端动漫片源质量差异极大，单一模型无法兼顾低码率压制源与高码率原生源。引擎在 `FILE_LOADED` / `VIDEO_RECONFIG` 阶段自动读取片源分辨率、封装平均码率及视频编码格式（区分 H.264 与 HEVC/AV1/VP9），动态构建对应的 GLSL 着色器链：

| 档位分类 | 判定条件 | 核心模型与输出尺度 | 设计意图 |
| :--- | :--- | :--- | :--- |
| **标清 / 720p 档** | `height ≤ 800` | `Anime4K_Upscale_Denoise_CNN_x2_VL` (`→ 1440p`) | 利用 8 通道大感受野网络深度去除压缩模糊与块效应 |
| **极低码率 1080p 档** | `801 ≤ height ≤ 1200`<br>H.264 `≤ 1.85 Mbps` 或 HEVC/AV1 `≤ 1.05 Mbps` | `Catmull-Rom 810p Descale` + `Denoise_CNN_x2_VL` (`→ 2.9K`) | 针对低码率 H.264 产生的 3–5px 虚边，先抗振铃反缩再由 VL 模型重建清晰线条 |
| **标准 1080p 档** | `801 ≤ height ≤ 1200`（常规/高码率） | `Restore_CNN_M` + `Upscale_CNN_x2_M` (`→ 4K`) | 保留原生 1080p 精细笔画与高频纹理，同时实现 4K 子像素抗锯齿重建 |
| **2K / 4K 原生档** | `height > 1200` | `CfL` + `CAS` + `PostFused` | 避免 1440p/4K 触发 5K/8K 中间缓冲导致显存暴涨与掉帧 |

### 2. 面向动漫特征的着色器工程改进

在经典开源着色器基础上，针对实机测试暴露的典型画质缺陷完成了以下底层改进：

1. **各向同性 3×3 线条掩码（柔和区域保护）**
   - 在 `Anime4K_Restore_CNN_M` 中结合 3×3 对比度、Sobel 梯度与 8 邻域暗谷检测构造平滑掩码 `lineMask`，使云层、腮红、景深虚化等低梯度区域完全保持原始柔和质感，仅对真实轮廓线施加去模糊。
2. **非对称抗削线与全范围保色映射**
   - 抑制 `Restore_CNN_M` 正向侵蚀分量（`dY > 0` 缩放至 `0.50×`）而保留暗部压实分量（`dY < 0` 维持 `0.96×`），防止 2px 抗锯齿黑线被削窄为 1px 锯齿细线；向下压黑取消硬倍率下限，消除过渡灰毛边。
3. **拓扑级「阶跃色块 vs. 真实墨线」分离**
   - 通过 `±1px` 与 `±2px` 对称邻域最小值 `oppMin` 区分**单调明暗阶跃**（如皮肤受光面与阴影面交界）与**双侧夹亮暗谷**（1–3px 真实墨线）：阶跃色块严格锁死在局部 `[mnY3, mxY3]` 内，数学上杜绝在皮肤阴影交界生成假黑线；真实墨线则开放 `darkFloor` 保持扎实墨色。
4. **前置色度去杂色与 `SCALED` 阶段后处理**
   - `AnimeCleanLite` 同时处理 `LUMA`（去蚊式噪点）与 `CHROMA`（4:2:0 色斑清理）；
   - 将 `CAS` 与 `PostFused`（4-tap 沿边缘切线方向双边抗锯齿 + `±2px` 暗脊补实）按**先微锐化、后切线抗锯齿**的顺序部署于 `//!HOOK SCALED`，在进入 PQ 压缩前于标准 BT.709 空间完成处理，同时跳过 3:2 屏幕约 15% 的上下黑边算力开销，确保开/关 HDR 时超分观感严格一致。
5. **4K 阶段平坦色块早退优化**
   - 在 `Upscale_CNN_x2_M` 与 `Restore_CNN_M` 输出端加入 `|delta| < 0.0025` 早退分支，动漫画面中超过 70% 的平坦色块像素直接跳过 8 邻域采样，大幅降低 GPU 纹理带宽与整机功耗。

### 3. 10-bit Vulkan 硬件 HDR10 映射管线

- **双 GPU-API 动态切换**：通过 `Display.hdrCapabilities` 与 `hdrSdrRatio` 探测面板硬件余量。纯 SDR 播放始终运行在低功耗 `OpenGL ES`；当用户开启「硬件 HDR」或检测到原生 `PQ / HLG` 视频流时，引擎自动重配置为 `Vulkan (androidvk)` 10-bit `BT.2020 PQ` 交换链，并启用单队列 FIFO、FP16 中间帧缓冲（`rgba16hf`）与着色器磁盘缓存。
- **无拐点 C∞ 电影级映射（`AnimeHDR_PQ.glsl`）**：
  - 前置开启 2 轮去色带（`deband-iterations=2`, `deband-threshold=48`, `deband-range=20`, `grain=0`），先平滑 8-bit 源片渐变阶梯；
  - 采用单条连续可微幂函数主曲线（`1.0 + 2.20 * pow(Y, 2.75)`）与连续 p-norm 高光软肩（`760 nits`）及连续高亮退饱和，避免分段曲线拐点与饱和度倒挂导致的火焰/云层断层；
  - 暗部清透锚点温和压低抬升灰底（极暗处平滑回归 `1.00×` 保留全部暗部层次），搭配肤色保护与通道非负约束（`safeMaxVib`）的 BT.2020 广色域扩展，确保高饱和红/橙光效不裁切、人物肤色自然不发橘。

---

## 实测性能参考

测试平台：**Xiaomi Pad 9 Pro Max**（XRING O3，Android 17，`3408×2272` 120Hz/144Hz 屏幕，`hdrSdrRatio = 2.25×`），24fps 动漫持续播放实测数据：

| 播放场景 | 渲染后端与输出 | 活跃着色器链 | 实测帧率 / 丢帧 | 整机典型功耗（息条 48Hz） |
| :--- | :--- | :--- | :--- | :--- |
| **720p 超分 + HDR10** | Vulkan 10-bit PQ | `AnimeCleanLite` → `CfL` → `Clamp` → `Denoise_VL` → `CAS` → `PostFused` → `AnimeHDR_PQ` | `24.0 fps` / **0 丢帧** | `~1.0 – 1.3 W` |
| **1080p 超分 + HDR10** | Vulkan 10-bit PQ | `AnimeCleanLite` → `CfL` → `Restore_M` → `Upscale_M` → `CAS` → `PostFused` → `AnimeHDR_PQ` | `24.0 fps` / **0 丢帧** | `~1.5 – 1.8 W` |
| **原画硬解直通（SDR）** | OpenGL ES (`mediacodec`) | 无（0 Shader） | `24.0 fps` / **0 丢帧** | 最低直通功耗 |

---

## 完整功能清单

- **三合一本地媒体发现**：`MediaStore` 自动合并全盘直扫（覆盖未建索引及 `.nomedia` 目录视频）、内置「本机存储」真实目录树浏览器（支持快捷目录跳转与隐藏目录切换）、系统文件选择器（SAF 直连，`content://` 自动通过 `fdclose://` 原生零拷贝播放）。
- **平板防误触手势系统**：边缘防误触死区、横滑实时缩略图预览精准定位（`absolute+exact`）、左滑亮度（读取系统真实亮度避免突跳）、右滑音量、双指自由缩放/平移与一键复位、长按倍速、双击快进退/暂停。
- **播放与系统生态**：网页视频嗅探与后台多任务下载、交互式画中画（PiP）、后台听音与 `MediaSession` 耳机/通知栏控制、外挂字幕（`.ass / .srt / .ssa / .vtt`）导入与字号/位置/延迟调节、高清超分原图一键截图至系统相册、浅色/深色/自定义壁纸动态取色主题。

---

## 目录结构

```text
app/src/main/
├── assets/
│   ├── cacert.pem                                # 网络流 TLS 根证书
│   └── shaders/                                  # 10 个核心 GLSL 着色器
│       ├── AnimeCleanLite.glsl                   # LUMA + CHROMA 双边去块/去色斑
│       ├── CfL_Prediction_Lite.glsl              # 亮度引导色度上采样
│       ├── Descale_LowBitrate_768p.glsl          # 低码率 1080p Catmull-Rom 810p 反缩放
│       ├── Anime4K_Clamp_Highlights.glsl         # VL 亮部防振铃统计
│       ├── Anime4K_Upscale_Denoise_CNN_x2_VL.glsl# 720p / 低码率 1080p 旗舰去噪超分（含阶跃防假线）
│       ├── Anime4K_Restore_CNN_M.glsl            # 1080p 各向同性线条掩码护柔光去糊
│       ├── Anime4K_Upscale_CNN_x2_M.glsl         # 1080p -> 4K 全范围子像素重建（含平坦区早退）
│       ├── CAS.glsl                              # SCALED 色相锁定无光晕微锐化
│       ├── PostFused_Dual_SDR.glsl               # SCALED 4-tap 沿切线抗锯齿 + ±2px 暗脊补实
│       └── AnimeHDR_PQ.glsl                      # OUTPUT 10-bit BT.2020 PQ C∞ 电影级 HDR
├── java/
│   ├── is/xyz/mpv/MPVLib.java                    # libmpv JNI 接口
│   └── com/xring/player/
│       ├── MainActivity.kt                       # 媒体库宿主与 SAF / 外部 Intent 路由
│       ├── PlayerActivity.kt                     # 播放器宿主（PiP / 音频焦点 / 刷新率 / 截图）
│       ├── engine/
│       │   ├── MpvEngine.kt                      # libmpv 渲染控制（GPU-API 切换 / HDR / 码率识别）
│       │   ├── ShaderCatalog.kt                  # 自适应着色器编排与热更新管理
│       │   └── PlaybackMediaSession.kt           # 后台听音与媒体会话控制
│       ├── data/
│       │   ├── MediaRepository.kt                # MediaStore + 全盘直扫 + 存储浏览 + 缩略图缓存
│       │   ├── PlayerPrefs.kt                    # 播放偏好、网络历史与网站书签
│       │   ├── SeekPreviewProvider.kt            # 进度条关键帧缩略图提取
│       │   ├── VideoDownloadManager.kt           # 后台下载调度
│       │   └── AppearancePrefs.kt                # 主题模式与壁纸主题色提取
│       └── ui/
│           ├── library/                          # 媒体库、文件夹、存储浏览、网页嗅探、设置页
│           ├── player/                           # 播放控条、防误触手势层、侧边抽屉、时间轴
│           └── theme/                            # Material 3 主题与毛玻璃背景容器
└── jniLibs/arm64-v8a/                            # 预编译 libmpv 与 FFmpeg 原生动态库
```

---

## 构建与安装

### 环境依赖
- **JDK 17**（推荐 Eclipse Temurin 17）
- **Android SDK**（`compileSdk 35` / `targetSdk 35` / `minSdk 26`）
- 目标运行设备：**Android 8.0+ (`arm64-v8a`)**；硬件 HDR10 需 **Android 14+** 且面板支持 HDR 输出

### 从源码编译

```bash
git clone https://github.com/snowa01/Mirror-Player.git
cd Mirror-Player

# Linux / macOS
./gradlew :app:assembleDebug

# Windows PowerShell
.\gradlew.bat :app:assembleDebug
```

构建产物默认输出至 `app/build/outputs/apk/debug/Mirror_Player.apk`，可通过 ADB 安装：

```bash
adb install -r app/build/outputs/apk/debug/Mirror_Player.apk
```

也可以直接前往 [Releases](https://github.com/snowa01/Mirror-Player/releases/latest) 页面下载预编译安装包。

---

## 许可证与第三方致谢

- 本仓库的应用层代码及自定义/改进 GLSL 着色器依据 **[MIT License](LICENSE)** 开源。
- 项目集成的底层媒体内核及上游着色器均遵循其各自开源协议，特此致谢：
  - **[mpv](https://github.com/mpv-player/mpv)** / **[mpv-android](https://github.com/mpv-android/mpv-android)** / **[libplacebo](https://code.videolan.org/videolan/libplacebo)** / **[FFmpeg](https://ffmpeg.org/)**
  - **[Anime4K](https://github.com/bloc97/Anime4K)**（MIT License）
  - **[glsl-chroma-from-luma-prediction (CfL)](https://github.com/Artoriuz/glsl-chroma-from-luma-prediction)**（MIT License）
  - **[AMD FidelityFX CAS](https://github.com/GPUOpen-Effects/FidelityFX-CAS)**（MIT License）
