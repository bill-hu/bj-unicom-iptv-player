# 编译成果发布说明（Release）

这套脚本把编译好的 APK / exe 发布到 **GitHub 和 Gitee 的 Release**，网友无需编译，直接在发行版页面下载。

## 为什么用 Release

- 二进制不进 git 历史，仓库不会被 APK 撑大；
- 有版本号、更新说明、下载统计，一个页面下全所有平台包；
- 免登录下载（GitHub），链接好分享。

> 网页播放器里的"安装 App"走的是盒子本地 `/apk/` 目录，和这里的 Git Release 是两码事。Release 是给网友从网上下载的。

## 一次性准备

### 1. 建仓库

本仓库 `bj-unicom-iptv-player` 同时托管在 Gitee 和 GitHub，发布脚本默认就往这两个仓库发：

- **Gitee**：`gitee.com/bill_hu1971/bj-unicom-iptv-player`
- **GitHub**：`github.com/<你的用户名>/bj-unicom-iptv-player`

若仓库名或用户名不同，用环境变量 `GH_OWNER` / `GH_REPO` / `GT_OWNER` / `GT_REPO` 覆盖。

### 2. 申请 token（只填一次，别传进 git）

**GitHub**：Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate new token，勾选 `repo` 权限（或 fine-grained token 给 `Contents: write`）。

**Gitee**：设置 → 私人令牌 → 生成新令牌，勾选 `projects` 权限（能创建 release、上传附件）。

生成后**不要写进任何文件、不要提交**。只在运行时用环境变量传入。

### 3. 环境依赖

只需 `curl` 和 `python3`（脚本用它生成/解析 JSON，无需 jq、无需 gh）。

## 每次发布

```bash
cd dist

# 1. 先重编最新产物（在项目根目录执行）
#    bash ../android-app/build.sh
#    bash ../server-app/build.sh

# 2. 整理产物到 dist/player、dist/server
bash prepare-assets.sh

# 3. 设置 token（本终端窗口有效，不写入文件）
export GITHUB_TOKEN="你的GitHub令牌"
export GITEE_TOKEN="你的Gitee令牌"

# 4. 发布（两个平台各建一个 Release 并上传 5 个文件）
export GH_OWNER="你的GitHub用户名"
export TAG="v1.0.0"
export TITLE="北京联通 IPTV 全屋播放方案 v1.0.0"
bash publish-release.sh
```

不想发某个平台就不设它的 token，脚本会自动跳过。

## 产物清单

| 发布文件名 | 来源 | 装到哪 |
| --- | --- | --- |
| `bjiptv-player-universal.apk` | android-app 通用包 | 观看设备（通用） |
| `bjiptv-player-arm64.apk` | android-app arm64 | 观看设备（64 位） |
| `bjiptv-player-armv7a.apk` | android-app armv7a | 观看设备（32 位） |
| `bjiptv-server.apk` | server-app | 服务器盒子 |
| `iptv-server.exe` | server/ | Windows 电脑（可选） |

发布说明文案在 [RELEASE_NOTES.md](RELEASE_NOTES.md)，发布前可改。

## 重新发布 / 改说明

脚本用固定 `TAG`，重复运行会新建 Release（若 tag 已存在会失败）。要改说明或换包，建议：
- 换一个版本号（如 `v1.0.1`），或
- 先在网页删除旧的 Release / tag 再跑。
