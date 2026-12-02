# LibChecker

**简体中文** | [English](../README.md)

[![Android CI](https://github.com/LibChecker/LibChecker/actions/workflows/android.yml/badge.svg)](https://github.com/LibChecker/LibChecker/actions/workflows/android.yml)
[![License](https://img.shields.io/github/license/LibChecker/LibChecker?label=License)](https://choosealicense.com/licenses/apache-2.0/)
[![Discussion](https://img.shields.io/badge/Telegram-Group-blue.svg?logo=telegram)](https://t.me/libcheckerr)
[![Crowdin](https://badges.crowdin.net/libchecker/localized.svg)](https://crowdin.com/project/libchecker)

![Header](/source/header.webp)

LibChecker 帮助您检查 Android 应用所使用的库和包详细信息。它可以分析已安装的应用、APK 文件、拆分包（Split APKs）以及应用快照，然后以直观易读的界面展示 LibChecker 规则匹配结果、原生库元数据、签名信息、权限、组件以及包变更。

## 功能特性

- 检查已安装的应用和 APK/APKS 格式的包，包括拆分 APK（Split APKs）以及分享给 LibChecker 的大型 APK 下载链接。
- 借助 [LibChecker-Rules](https://github.com/LibChecker/LibChecker-Rules) 检测知名的 SDK 和库，涵盖原生库、组件、权限、元数据、包名、共享 UID、签名以及 Intent Action。
- 查看 ABI 和原生库详细信息，包括 32 位/64 位架构、多架构包、16 KB 页面大小就绪状态、ZIP 对齐、剥离的符号表以及原生库提取。
- 查看应用包详细信息，例如清单文件条目、权限、签名方案、安装来源、DEX 优化状态、备用启动图标、主题图标、覆盖应用（Overlay apps）以及现代 Xposed API 模块信息。
- 探索跨应用的 ABI 分布、Android 版本分布和库引用统计。
- 捕获已安装应用的快照，对比一段时间内的变化，备份或恢复快照，并将保存的包与当前安装的版本进行对比。
- 在“设置”中导出应用信息，并在 WebUI 中打开导出的文件以查看可视化报告。

## WebUI

LibChecker 还有一个基于浏览器的配套 WebUI：[lc.absinthe.life](https://lc.absinthe.life/)。它与 Telegram 机器人以及共享的 JavaScript 分析器一起，在 [LibChecker/tgbot](https://github.com/LibChecker/tgbot) 项目中开发。

WebUI 可以在浏览器中通过本地处理来分析和对比 Android 包，它也可以打开由 LibChecker 导出的应用信息。

## 支持的版本

- Android 8.0 ～ 17
- Android 7 Nougat 用户可以使用 [nougat 分支](https://github.com/LibChecker/LibChecker/tree/nougat)
- Android 6 Marshmallow 用户可以使用 [marshmallow 分支](https://github.com/LibChecker/LibChecker/tree/marshmallow)

## 下载

<!-- [<img src="../source/coolapk-badge.png" width="323" height="125" />](https://www.coolapk.com/apk/com.absinthe.libchecker) -->
[<img src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png" width="323" height="125" />](https://play.google.com/store/apps/details?id=com.absinthe.libchecker)
[<img src="https://fdroid.gitlab.io/artwork/badge/get-it-on.png" width="323" height="125" />](https://f-droid.org/packages/com.absinthe.libchecker/)
[<img src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroid.png" width="323" height="125" />](https://apt.izzysoft.de/fdroid/index/apk/com.absinthe.libchecker)

## 文档

- [LibChecker 文档](https://github.com/LibChecker/LibChecker-Docs)
- [更新日志](/changelog/CHANGELOG.md)
- [已标记的库规则](https://github.com/LibChecker/LibChecker-Rules)
- [GitLab 上的规则镜像](https://gitlab.com/zhaobozhen/LibChecker-Rules)

## 社区

- [GitHub Discussions](https://github.com/LibChecker/LibChecker/discussions)
- [Telegram 群组](https://t.me/libcheckerr)

<img src="/source/tg_group_dark.png#gh-dark-mode-only" width="240" height="240" />
<img src="/source/tg_group_light.png#gh-light-mode-only" width="240" height="240" />