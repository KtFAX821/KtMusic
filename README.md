# KtMusic

[中文](README.md) | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

一款基于 Jetpack Compose 打造的现代 Android 音乐播放器，支持动态流体背景、逐字歌词效果与可插拔音源架构。

## 界面预览

<p align="center">
  <img src="docs/screenshots/11661.jpg" width="30%" alt="首页" />
  <img src="docs/screenshots/11662.jpg" width="30%" alt="播放页" />
  <img src="docs/screenshots/11663.jpg" width="30%" alt="歌词页" />
</p>

## 主要特性

- **高稳定性音频播放链路**：基于 Media3 1.5.0 与统一 OkHttp 4.12.0 连接栈，支持 HTTP/2、纯 IP HTTPDNS、多 CDN 测速竞速与故障冷却。
- **弱网与换网自动恢复**：内置 `NetworkCallback` 监听、错误分类分层重试、指数退避与断点续播，以及提前自适应下一首预取。
- **锁屏切歌保护**：锁屏状态下自动绕过协程淡入淡出节流并短暂持有 `PARTIAL_WAKE_LOCK`，避免切歌无声。
- **应用内更新检查**：启动时静默检测 GitHub Releases 新版本，弹窗展示更新日志并直达最新 APK 下载链接。
- **播放体验指标与诊断**：本地持久化播放体验分、缓冲/错误事件记录与网络自检。
- **现代界面与歌词**：Jetpack Compose Material 3 界面，支持逐字歌词与高级歌词视觉效果。
- **最近播放（v4.3.6 新增）**：资料库中位于「播放列表」与「艺人」之间，本地持久化保存近期播放的 **2,500 首**歌曲（按 `mid` 去重、最新置顶、原子落盘），采用与搜索结果一致的错峰入场动效。
- **个性电台（Smart Radio）**：主页内置无限连播入口，支持可插拔远端召回与本地轻量重排（150 首去重窗口、切歌/完播/收藏隐式反馈打分、歌手防扎堆），并在进入主页时后台预拉首曲封面实现点击秒播。

## 下载与更新

前往 [GitHub Releases](https://github.com/KtFAX821/KtMusic/releases) 下载最新签名 APK。

## 构建说明

1. 使用 Android Studio（Ladybug 或更新版本）打开工程，JDK 17。
2. 本地签名配置请放在 `local.properties`（已被 `.gitignore` 忽略，**切勿提交签名密钥**）。
3. 执行构建：
   ```bash
   ./gradlew assembleRelease
   ```

### 脱敏说明（MusicSourceConfig）

本开源仓库出于合规考量采用脱敏设计：`app/src/main/kotlin/com/neomusic/qq/data/qq/MusicSourceConfig.kt` 中的接口地址与 CDN 候选列表默认留空，直接编译开源源码时在线曲库功能不可用。开发者可在应用启动前自行注入自定义 `MusicSourceConfig` 端点与 CDN 候选列表。

### 本地签名配置（`local.properties`）

在项目根目录的 `local.properties` 中添加以下字段即可启用 Release 签名（未配置时 Gradle 会自动回退为 debug 签名）：

```properties
KT_STORE_FILE=your-release.keystore
KT_STORE_PASSWORD=<your-password>
KT_KEY_ALIAS=your_key_alias
KT_KEY_PASSWORD=<your-password>
```

## 开源协议与致谢

- 本项目采用 [Apache License 2.0](LICENSE) 开源。
- 第三方开源依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 [NOTICE](NOTICE)。

## 免责声明

- 本仓库**源代码**按 [Apache License 2.0](LICENSE) 开源，不附带任何音频、歌词或第三方平台授权。
- 本项目为独立开源客户端，与任何音乐平台及其所属公司均无隶属、合作或官方授权关系。
- 本项目不存储、不托管、不分发任何音频或歌词版权文件，所有媒体内容版权均归原权利人所有。
- 请勿将第三方音乐平台的版权内容或未经授权的接口用于商业用途、盈利行为或任何违反当地法律法规的场景；请支持正版音乐服务。
- 如权利方认为本项目内容涉及侵权或合规问题，请通过 GitHub Issues 联系，维护者将在核实后第一时间处理或下架相关内容。
