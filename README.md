# Mirror Player

> 面向 Android 平板与大屏设备的 **libmpv + 动漫实时超分 + 硬件 10-bit HDR10** 极简影音播放器。
>
> *A minimalist, flagship Android anime & video player powered by `libmpv` (`gpu-next`), resolution- & bitrate-adaptive GLSL neural super-resolution, and true 10-bit Vulkan `BT.2020 PQ` hardware HDR10.*

[![Android](https://img.shields.io/badge/Android-8.0%2B%20(arm64--v8a)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Engine](https://img.shields.io/badge/Engine-libmpv%20gpu--next-1E88E5)](https://mpv.io/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

---

## 核心亮点

### 1. 极简画质交互，零折腾开箱即用
画质抽屉仅保留 **「超分」** 与 **「硬件 HDR」** 两个独立开关，搭配顶部 **「按住对比」** 一键秒切原画 A/B 对比——所有复杂的分辨率分流、码率判断、去噪、抗锯齿与 GPU 后端切换均在底层全自动完成。

### 2. 分辨率 + 码率自适应动漫超分管线
针对不同清晰度与压缩程度的动漫片源自动匹配最优 GLSL 着色器链，兼顾清晰度、线条质感与 0 丢帧低功耗：

| 片源类型 | 自动匹配的着色器管线 | 核心优化 |
| :--- | :--- | :--- |
| **≤ 800p（720p 及以下）** | `AnimeCleanLite (Y+UV)` → `CfL_Lite` → `Clamp_Highlights` → **`Anime4K_Upscale_Denoise_CNN_x2_VL`** → `CAS` → `PostFused` | 147 KB 旗舰 8 通道去噪超分，消除低码率色块与蚊式噪点 |
| **极低码率 1080p**<br>*(H.264 ≤ 1.85 Mbps / HEVC ≤ 1.05 Mbps)* | `AnimeCleanLite (Y+UV)` → `CfL_Lite` → `Descale_810p (Catmull-Rom)` → `Clamp_Highlights` → **`Anime4K_Upscale_Denoise_CNN_x2_VL` (2.9K)** → `CAS` → `PostFused` | 先将压糊的宽虚边反缩收紧，再以旗舰 8 通道神经网络重建锐利线条 |
| **常规 / 高码率 1080p** | `AnimeCleanLite (Y+UV)` → `CfL_Lite` → **`Anime4K_Restore_CNN_M`** → **`Anime4K_Upscale_CNN_x2_M` (4K)** → `CAS` → `PostFused` | 原生 1080p → 4K，70%+ 平坦色块早退，稳定 0 丢帧 |
| **1440p / 4K 原生高清** | `CfL_Lite` → `CAS` → `PostFused` | 跳过 2× 神经放大避免 5K/8K 掉帧，保留原生细节 |

**针对动漫画面痛点的深度魔改：**
- **柔和区域保护**：各向同性 3×3 线条掩码（`lineMask`），云层、腮红、景深虚化等柔和渐变保持原生丝滑不变硬。
- **杜绝白光晕与边缘杂色**：色度前置双边去杂色（`CHROMA`）+ 色相锁定亮度映射 + 严格局部 3×3 `mxY3` 亮部封顶。
- **色块与墨线拓扑分离**：通过 `±1px / ±2px` 对称邻域检测区分**皮肤明暗阶跃色块**与**真实墨线**——皮肤阴影交界绝不被画成假黑线，1–3px 真实黑线饱满扎实且不收窄。
- **先锐化后切线抗锯齿**：`CAS` 与 `PostFused`（4-tap 沿切线方向抗锯齿 + 暗脊墨线补实）均挂在 `SCALED` 阶段，在进入 PQ 色彩空间前完成处理并跳过上下黑边，确保开/关 HDR 下超分观感完全一致。

### 3. 真 10-bit Vulkan 硬件 HDR10 与智能功耗切换
- **智能双 GPU 后端**：纯 SDR 场景自动运行在低功耗 **OpenGL ES**；开启「硬件 HDR」或播放原生 HDR10/HLG 片源时自动无缝热切至 **Vulkan (`androidvk`)** 10-bit `BT.2020 PQ` 交换链。
- **C∞ 无拐点电影级 HDR 映射**（`AnimeHDR_PQ.glsl`）：
  - 前置 2 轮去色带（`deband-iterations=2`, `grain=0`）先抹平 8-bit 源片渐变阶梯；
  - 暗部清透锚点去除液晶灰雾，极暗处回归 `1.00×` 绝不压死暗部细节；
  - 肤色保护的 BT.2020 广色域扩展 + 连续 p-norm 软肩与高亮退饱和，高饱和火焰与亮白云层过渡顺滑不断层。
- **低功耗刷新率联动**：全屏息条后自动停止高频 UI 重组并下发视频原生帧率提示，支持高刷平板自动降至 `48Hz / 60Hz` 整数倍刷新率省电播放。

### 4. 为平板与大屏打造的现代播放器体验
- **三合一本地找片**：MediaStore 自动合并**全盘深度直扫**（发现未建索引或 `.nomedia` 目录视频）+ 文件夹页内置**本机存储目录树浏览器** + 一键**打开系统文件**（SAF 直连，`content://` 自动通过 `fdclose://` 零拷贝原生播放）。
- **防误触平板手势**：边缘防误触死区、横滑精准缩略图预览快进/退、左侧亮度（读取真实系统亮度不突跳）、右侧音量、双指自由缩放/平移、长按倍速、双击快进退/暂停。
- **完整生态功能**：网页视频嗅探与后台下载、画中画（PiP 交互控制）、后台听音与媒体通知栏控制、外挂字幕导入与字号/位置/延迟调节、高清超分原图一键截图至相册、浅色/深色/自定义壁纸取色主题。

---

## 项目结构

```text
app/src/main/
├── assets/
│   ├── cacert.pem                         # 网络流 TLS 根证书
│   └── shaders/                           # 精简后的 10 个核心 GLSL 着色器
│       ├── AnimeCleanLite.glsl            # LUMA + CHROMA 双边去块/去色斑
│       ├── CfL_Prediction_Lite.glsl       # 亮度引导色度重建
│       ├── Descale_LowBitrate_768p.glsl   # 低码率 1080p Catmull-Rom 810p 反缩放
│       ├── Anime4K_Clamp_Highlights.glsl  # VL 高光防振铃统计
│       ├── Anime4K_Upscale_Denoise_CNN_x2_VL.glsl  # 720p & 低码率 1080p 旗舰去噪超分
│       ├── Anime4K_Restore_CNN_M.glsl     # 1080p 线条掩码护柔光去糊
│       ├── Anime4K_Upscale_CNN_x2_M.glsl  # 1080p -> 4K 全范围子像素重建
│       ├── CAS.glsl                       # SCALED 色相锁定无光晕微锐化
│       ├── PostFused_Dual_SDR.glsl        # SCALED 4-tap 沿切线抗锯齿 + ±2px 暗脊补实
│       └── AnimeHDR_PQ.glsl               # 10-bit Vulkan BT.2020 PQ C∞ 电影级 HDR
├── java/
│   ├── is/xyz/mpv/MPVLib.java             # libmpv JNI 桥接
│   └── com/xring/player/
│       ├── MainActivity.kt                # 媒体库宿主 & SAF/外部意图入口
│       ├── PlayerActivity.kt              # 播放页宿主（PiP / AudioFocus / 刷新率 / 截图）
│       ├── engine/
│       │   ├── MpvEngine.kt               # libmpv 渲染引擎（GPU-API 热切 / HDR / 码率识别）
│       │   ├── ShaderCatalog.kt           # 自适应着色器编排与版本热更新
│       │   └── PlaybackMediaSession.kt    # MediaSession 后台听音与耳机控制
│       ├── data/
│       │   ├── MediaRepository.kt         # MediaStore + 全盘直扫 + 存储浏览 + 缩略图缓存
│       │   ├── PlayerPrefs.kt             # 播放偏好 / 网络历史 / 书签
│       │   ├── SeekPreviewProvider.kt     # 进度条关键帧缩略图预览
│       │   ├── VideoDownloadManager.kt    # 后台下载与断点管理
│       │   └── AppearancePrefs.kt         # 主题与自定义壁纸取色
│       └── ui/
│           ├── library/                   # 媒体库 / 文件夹 / 本机存储 / 网页嗅探 / 设置
│           ├── player/                    # 播放控条 / 防误触手势 / 侧边抽屉 / 进度条
│           └── theme/                     # 主题配色与毛玻璃背景容器
└── jniLibs/arm64-v8a/                     # 预编译 libmpv 与 FFmpeg 原生库
```

---

## 环境要求与构建指南

### 运行环境
- Android 8.0+（`minSdk 26`，`targetSdk 35`），`arm64-v8a` 架构设备
- 硬件 HDR10 模式需 Android 14+ 且屏幕支持 HDR（支持 `hdrSdrRatio > 1.05`）

### 本地编译
1. 确保已安装 **JDK 17** 与 **Android SDK（API 35）**。
2. 克隆仓库并构建 Debug APK：
   ```bash
   git clone https://github.com/snowa01/Mirror-Player.git
   cd Mirror-Player
   ./gradlew :app:assembleDebug
   ```
   Windows PowerShell：
   ```powershell
   .\gradlew.bat :app:assembleDebug
   ```
3. 编译产物位于：
   ```text
   app/build/outputs/apk/debug/Mirror_Player.apk
   ```
4. 通过 ADB 一键安装到已连接设备：
   ```bash
   adb install -r app/build/outputs/apk/debug/Mirror_Player.apk
   ```

---

## 致谢与许可

- 本项目 Kotlin / Compose 应用代码与自研/魔改着色器基于 **[MIT License](LICENSE)** 开源。
- 播放器内核与内置开源组件遵循各自上游协议：
  - [mpv](https://github.com/mpv-player/mpv) / [mpv-android](https://github.com/mpv-android/mpv-android) / [libplacebo](https://code.videolan.org/videolan/libplacebo) / [FFmpeg](https://ffmpeg.org/)
  - [Anime4K](https://github.com/bloc97/Anime4K)（MIT License）
  - [CfL_Prediction](https://github.com/Artoriuz/glsl-chroma-from-luma-prediction)（MIT License）
  - [AMD FidelityFX CAS](https://github.com/GPUOpen-Effects/FidelityFX-CAS)（MIT License）
