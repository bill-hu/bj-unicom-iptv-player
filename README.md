# 北京联通 IPTV 全屋播放方案

把北京联通 IPTV 的组播信号转成 HTTP，让**卧室电视、客厅电视、手机、网页**都能看，光猫几乎不用改设置。

包含编译好的**服务端**和**播放器**：一台安卓盒子跑服务端接收 IPTV，全屋设备在 App 或浏览器里观看。**不想自己编译的话，直接到 Releases 下载 APK 即可用**（[Gitee](https://gitee.com/bill_hu1971/bj-unicom-iptv-player/releases) · [GitHub](https://github.com/bill-hu/bj-unicom-iptv-player/releases)）。

> 节目源（m3u 频道列表）来自上游 [wuwentao/bj-unicom-iptv](https://github.com/wuwentao/bj-unicom-iptv)，本仓库复用其结果，在此之上做了服务端、播放器和组网方案。

## 它是怎么来的

家里只有客厅一个联通机顶盒和一根网线，父母来北京想在卧室看电视。思路是：把 IPTV 转发到安卓盒子上播放，盒子能播，卧室电视就能看。现在已扩展到电视、手机、网页全屋可看，且客厅机顶盒和本方案可以共存。

客厅电视如果是**安卓智能电视，可以直接装播放器 App**——只用电视遥控器就能既看电视自带 APP、又看 IPTV，不用机顶盒遥控器，这是最省事的方式。完整的来历、IP 规划、客厅电视的三种观看方式和两种组网拓扑图见 [SOLUTION.md](SOLUTION.md)。

## 下载哪个文件

到 Releases 页面（[Gitee](https://gitee.com/bill_hu1971/bj-unicom-iptv-player/releases) / [GitHub](https://github.com/bill-hu/bj-unicom-iptv-player/releases)）下载，按装到哪台设备选：

| 文件 | 装到哪 | 说明 |
| --- | --- | --- |
| `bjiptv-player-universal.apk` | 观看设备（通用） | 不确定架构就下这个，通吃 |
| `bjiptv-player-arm64.apk` | 64 位手机/盒子/智能电视 | 体积小，推荐 |
| `bjiptv-player-armv7a.apk` | 32 位老盒子/电视 | 体积小 |
| `bjiptv-server.apk` | **服务器盒子** | 注意：这是服务端，不是播放器 |
| `iptv-server.exe` | Windows 电脑（可选） | 在 Windows 上跑服务端 |

> 播放器装在**观看**的设备上——可以是手机、盒子，也可以**直接装在安卓智能电视上**；服务端装在**提供 IPTV 信号**的那台盒子上，别装反。

## 快速开始

1. 光猫 DHCP 地址池限制到 1–200；旧路由器当交换机设 `192.168.1.201`（可选），机顶盒固定 `192.168.1.202`，服务器盒子固定 `192.168.1.203`。
2. 在服务器盒子安装 `bjiptv-server.apk`，启动服务（默认端口 8088）。
3. 在观看设备安装播放器 APK，服务器地址填 `http://192.168.1.203:8088`。
4. 遥控器数字键选台、左右键换台，播放页下键循环切换画面比例。

节目源只在**北京联通 IPTV 网络**内可用（组播段 `239.3.x.x`），本方案不提供节目源本身。

## 主要功能

- 组播转 HTTP，全屋共享一路 IPTV，光猫不用改桥接
- 播放器视频硬解（MediaCodec），4K HDR / 1080i 去隔行正常
- 音频软解开关（手机 MP2 无声时可开）
- 数字选台、开机自启、自动播放上次频道、画面比例按画质档位记忆
- 网页播放器 + 盒子/手机 App 双端
- GOP 关键帧对齐，切台首帧快、不黑屏

## 目录结构

```
server/        Go 服务端源码 + 网页播放器（web/）
server-app/    把服务端打包成安卓 App（含开机自启、APK 下载）
android-app/   播放器 App（Media3/ExoPlayer）
channel-data/  节目源 m3u 快照 + 从上游同步的脚本
dist/          编译产物整理与一键发布 Release 的脚本（见 dist/README.md）
resource/      组网拓扑图
SOLUTION.md    方案来历、IP 规划、两种组网方式
```

## 自己编译

```bash
bash android-app/build.sh    # 播放器 APK
bash server-app/build.sh     # 服务端 APK（需 Go，交叉编译 armv7）
```

构建脚本里写死了作者本机的 Gradle 路径（`build.sh` 里的 `GRADLE=` 变量），按自己的 Gradle 安装位置修改即可。产物整理与发布见 [dist/README.md](dist/README.md)。

## 更新节目源

```bash
bash channel-data/sync-m3u.sh
```

从上游拉取最新 m3u，更新快照和服务端内嵌列表，自动做频道数校验，差异需人工核对后再提交。

## 许可

MIT License，见 [LICENSE](LICENSE)。播放器基于 [Media3/ExoPlayer](https://github.com/androidx/media)，音频软解用 [Jellyfin FFmpeg 解码器](https://github.com/jellyfin/media3-ffmpeg-decoder)。
