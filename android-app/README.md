# BJ IPTV 播放端（Android）

北京联通 IPTV 组播的 Android 播放客户端。配合内网的组播转 HTTP 服务使用，可在安卓电视、电视盒子、手机、平板上收看频道列表并播放直播流。

视频走 Media3 / ExoPlayer 的标准 MediaCodec 硬解路径（H.264 / H.265、4K HDR、1080i 去隔行均由芯片完成）；音频默认同样走硬解，手机等不支持 MP2 硬解的设备可在设置里开启 FFmpeg 音频软解。

## 功能特性

- **频道列表**：从服务端 `/api/channels` 拉取，按分组展示，含频道号、画质标签（4K / 1080i / 1080p / 高清 / 标清）；可在设置里关闭 4K 频道显示。
- **遥控器友好**：适配 Android TV / Leanback，支持方向键焦点导航、OK 播放、返回键退出播放页。
- **数字选台**：遥控器或键盘输入频道号（最多 3 位），停止输入约 1.8 秒后自动切台，屏幕上有频道号大字提示。
- **自动播放**：可选「开机自启后自动播放上次频道」和「手动进入程序时自动播放上次频道」。
- **开机延时自启**：通过 `BootReceiver` + `AlarmManager` 延时拉起（缺省 10 秒，可设 5–600 秒），避开运营商机顶盒上电后的播控认证窗口。
- **4K HDR / 去隔行**：标准 MediaCodec 硬解，在 TCL 电视、乐视盒子等设备上验证过 4K HDR 首帧正常、1080i 运动画面无拖影。
- **音频软解开关**：默认关闭（电视/盒子芯片带 MP2 硬解）；手机播放无声时勾选「音频软解」，仅音频走 FFmpeg 软解，视频仍保持硬解。
- **Git 版本烙印**：`versionName` 与 `BuildConfig.GIT_VERSION` 内嵌编译时的 Git 短哈希和编译时间，便于定位设备上装的是哪版代码。
- **服务端地址可配置**：设置里填写服务地址，默认 `http://192.168.1.203:8088`。

## 依赖的服务端接口

本 App 不直接拉取组播，需要一个把 UDP 组播转成 HTTP 的服务端（例如同项目的 IPTV server），监听 8088 端口，提供：

| 接口 | 用途 |
| --- | --- |
| `GET /api/channels` | 返回频道列表 JSON，字段：`number`、`name`、`group`、`logo`、`id`、`cnt`、`addr`、`url` |
| `GET /raw/<组播地址>` | 裸 MPEG-TS 流（保留音频轨），播放地址即 `服务器地址 + /raw/ + 频道 addr`，如 `http://192.168.1.203:8088/raw/239.3.1.245:2000` |

App 需要能访问该 HTTP 服务（同一局域网），并使用明文 HTTP（`usesCleartextTraffic=true`）。

## 编译

环境要求：

- JDK 17（`compileOptions` 设为 Java 17）
- Android SDK，`compileSdk 36`
- Gradle 8.12（或 Android Studio 自带的兼容版本）
- `minSdk 21`（兼容 Android 5.0 及以上的电视/盒子，含 Android 6.1 / SDK 22 的乐视盒子）
- `targetSdk 34`

仓库根目录的 `settings.gradle` 已配置 Google Maven 与 Maven Central 仓库。

用 Android Studio 打开本目录直接构建，或用 Gradle 命令行：

```bash
gradle assembleDebug --no-daemon
```

本目录的 `build.sh` 是作者本机用的便捷脚本（内部写死了本地 Gradle 路径），可按自己的 Gradle 安装位置修改后使用：

```bash
./build.sh
```

产物在 `app/build/outputs/apk/debug/`，按 ABI 拆包，包含：

- `app-armeabi-v7a-debug.apk`
- `app-arm64-v8a-debug.apk`
- `app-x86-debug.apk`
- `app-x86_64-debug.apk`
- `app-universal-debug.apk`（通用包）

电视/盒子一般装 `armeabi-v7a` 或 `arm64-v8a`，手机装 `arm64-v8a`。

## 安装与使用

1. 先在局域网内启动 IPTV 服务端，确认 `http://<服务地址>:8088/api/channels` 能返回频道列表。
2. 安装对应 ABI 的 APK 到电视/盒子/手机。
3. 首次打开若列表为空，点右上角「设置」，把服务器地址改成实际地址，保存后会自动重新加载。
4. 用遥控器方向键选中频道、按 OK 播放；或输入频道号数字选台。
5. 切换画面比例两种方式：
   - **盒子/电视（遥控器）**：播放页按**下键**直接循环切换——自适应 → 4:3 → 16:9 → 拉伸铺满 → 自适应……屏幕会短暂提示当前档位，无需聚焦按钮、无需按 OK。
   - **手机/触屏**：点一下画面唤出标题、返回键和右上角「比例」按钮，点按钮弹出选项选择。
6. 比例按**画质档位分别记忆**：标清 / 1080i / 1080p / 4K / 高清各存一份。在标清频道选了 4:3，下次看任意标清频道都自动用 4:3，不影响高清/4K。
7. 播放页按返回键回到列表。

设置项说明：

| 设置项 | 说明 |
| --- | --- |
| 服务器地址 | IPTV 服务的地址，可写 `http://` 开头的完整地址或仅 IP:端口 |
| 显示 4K 频道 | 关闭后列表和分组里都不显示 4K 频道 |
| 开机自动播放上次频道（开机自启时） | 配合自启，开机延时到点后自动播放上次看的频道 |
| 进入程序自动播放上次频道（手动打开时） | 手动打开 App 时自动播放上次频道 |
| 音频软解（手机无声音时勾选；电视/盒子不需勾选） | 开启后音频走 FFmpeg 软解，解决手机无 MP2 硬解导致的无声；电视/盒子保持关闭以走芯片硬解 |
| 开机延时秒数 | 自启延时，缺省 10 秒，范围 5–600 |

## 播放内核说明

- 视频：Media3 / ExoPlayer（`androidx.media3:media3-exoplayer`、`media3-ui`），`DefaultRenderersFactory` 的 MediaCodec 硬解路径；TS 流用 `ProgressiveMediaSource` + `DefaultExtractorsFactory` 解复用。
- 音频：默认走 MediaCodec 硬解；开启软解时，通过自定义 `RenderersFactory` 把 `FfmpegAudioRenderer` 加到音频渲染器列表最前，仅音频走 FFmpeg，视频路径不变。
- 音频软解扩展来自 `org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+2`，其 `minSdk` 为 21，与本项目的 `minSdk 21` 一致，兼容乐视盒子等 SDK 22 设备。
- 曾在早期版本使用 VLC 内核，后因 4K HDR 首帧冻结与 1080i 去隔行问题改用 ExoPlayer，并已彻底移除 VLC 依赖。

## 许可

MIT License，详见 [LICENSE](LICENSE)。
