# KtMusic

[中文](README.md) | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

一款基于 **Jetpack Compose + AndroidX Media3 (ExoPlayer)** 构建的 Android 音乐播放器，专注流畅播放体验、弱网稳定性与现代歌词动效。

## 主要特性

- **高稳定性音频播放链路**：基于 Media3 1.5.0 与统一 OkHttp 4.12.0 连接栈，支持 HTTP/2、纯 IP HTTPDNS、多 CDN 测速竞速与故障冷却。
- **弱网与换网自动恢复**：内置 `NetworkCallback` 监听、错误分类分层重试、指数退避与断点续播，以及提前自适应下一首预取。
- **锁屏切歌保护**：锁屏状态下自动绕过协程淡入淡出节流并短暂持有 `PARTIAL_WAKE_LOCK`，避免切歌无声。
- **应用内更新检查**：启动时静默检测 GitHub Releases 新版本，弹窗展示更新日志并直达最新 APK 下载链接。
- **播放体验指标与诊断**：本地持久化播放体验分、缓冲/错误事件记录与网络自检。
- **现代界面与歌词**：Jetpack Compose Material 3 界面，支持逐字歌词与高级歌词视觉效果。

## 下载与更新

前往 [GitHub Releases](https://github.com/KtFAX821/KtMusic/releases) 下载最新签名 APK。

## 构建说明

1. 使用 Android Studio（Ladybug 或更新版本）打开工程，JDK 17。
2. 本地签名配置请放在 `local.properties`（已被 `.gitignore` 忽略，**切勿提交签名密钥**）。
3. 执行构建：
   ```bash
   ./gradlew assembleRelease
   ```

## 开源协议与致谢

- 本项目采用 [Apache License 2.0](LICENSE) 开源。
- 第三方开源依赖声明见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 [NOTICE](NOTICE)。

## 免责声明

本项目仅供学习与技术交流使用，不提供任何音频资源存储或分发服务。请尊重音乐版权，支持正版音乐服务。
