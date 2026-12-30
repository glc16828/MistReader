# 雾漫 · MistReader

<img src="app/src/main/res/drawable-nodpi/mist_fox_launcher.webp" width="110" alt="雾漫 · 雾狐" />

[![Android 构建](https://github.com/glc16828/MistReader/actions/workflows/android.yml/badge.svg)](https://github.com/glc16828/MistReader/actions/workflows/android.yml) [![发行版本](https://img.shields.io/github/v/release/glc16828/MistReader)](https://github.com/glc16828/MistReader/releases/latest) [![License: GPL v3](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

**专注阅读的原生 Android 漫画阅读器。** 轻盈的液态玻璃、可定制的阅读体验，以及透明可验证的声明式图源。无需注册；首次启动无内置在线漫画、图源或预填网址，不自动联网。支持 Android 14（API 34）及以上。

[APK 下载（GitHub Releases）](https://github.com/glc16828/MistReader/releases/latest) · [制源指南](docs/source-workflow-5.0.md) · [隐私政策](PRIVACY.md) · [免责声明](DISCLAIMER.md) · [更新日志](CHANGELOG.md)

## 功能一览

- **推荐**：仅展示所选来源的实际推荐栏目，支持切换、轮播和自动分页，不虚构排行或作品。
- **收藏**：三列封面书架，已读作品直接续读；批量管理、检查更新、更换封面、关联缓存清理。
- **阅读**：条漫和左右翻页、连续跨话、有限自动重试、预缓存、亮度与背景控制、可选底部时间/页码/电量。
- **图源**：原生声明式规则、来源分组与批量检验、分阶段诊断、订阅、原生导入导出及 AI 制源提示。无内置在线内容，不执行导入的任意脚本。
- **离线**：本地漫画、主动缓存与临时缓存独立管理；可恢复缓存任务，支持本机备份和恢复。
- **外观**：液态玻璃 Dock、封面取色、深浅色及纯黑模式、八款动物图标；触感、玻璃和动态效果可调。

## 界面预览

以下为 Android 15（API 35）模拟器上实际正式签名版雾漫 5.0.2 的运行截图，使用仓库 AI 原创示例和合成测试图源。推荐展示未启用在线来源时的真实空态；不展示真实用户数据或第三方漫画内容。

| 推荐空态 | 收藏 | 作品详情 |
| :---: | :---: | :---: |
| <img src="docs/showcase/5.0.2/01-recommendation.png" width="230" alt="推荐空态" /> | <img src="docs/showcase/5.0.2/02-shelf.png" width="230" alt="收藏" /> | <img src="docs/showcase/5.0.2/03-detail.png" width="230" alt="作品详情" /> |

| 图源 | 设置 | 深色模式 |
| :---: | :---: | :---: |
| <img src="docs/showcase/5.0.2/05-sources.png" width="230" alt="图源" /> | <img src="docs/showcase/5.0.2/06-settings.png" width="230" alt="设置" /> | <img src="docs/showcase/5.0.2/07-dark.png" width="230" alt="深色模式" /> |

## 安装与更新

从 [GitHub Releases](https://github.com/glc16828/MistReader/releases/latest) 下载 `MistReader-X.Y.Z.apk`，安装时由 Android 系统确认。同包名、同签名的用户可在「设置 → 关于雾漫 → 检查更新」升级，无须卸载；建议先备份重要数据。自动检查更新可关闭，第一次进入 5.0.2 不检查，随后正式签名前台应用最多每天检查一次，只请求 GitHub Release 元数据，不自动下载或安装。签名、包名、版本、附件摘要和大小不符时拒绝安装。详见 [更新规范](docs/update-5.0.md) 与 [5.0.2 验证记录](docs/release-5.0.2.md)。

## 开始使用

1. 在「收藏」页点 +，导入自己有权阅读的 CBZ、ZIP、PDF、图片型 EPUB、图片或文件夹；原始外部文件不会随收藏删除。
2. 在「图源」页点 + 导入可信的原生 JSON 或受支持的声明式规则。校验后可按状态批量管理，不会自动删除失败图源。
3. 在推荐页切换已验证可提供推荐的来源，或使用搜索；本地文件无须在线图源即可阅读。
4. 在作品详情选择章节后主动缓存（仅保存获授权内容）。离线缓存与临时缓存分别管理；卸载会删除应用私有数据，备份不包含漫画原图。

## 图源制作

雾漫原生格式使用 `mist-source` v2 JSON 容器，以公开结构数据和有界声明式规则为基础。推荐、搜索、详情、目录、画页与解码分别验证；其他格式支持安全的兼容子集，导入成功不等于可读。不会执行外部脚本、获取账号凭据或绕过登录与付费限制。

- [原生规则入门与格式](docs/sources.md)
- [5.0 引擎扩展](docs/sources-engine-5.0.md) · [4.9 规则规范](docs/sources-engine-4.9.md)
- [制源、AI 提示与推荐管理](docs/source-workflow-5.0.md)
- [导入与格式兼容历史](docs/import-4.0.md)

在图源管理的 AI 制源入口粘贴网址、规则或公开图源链接，即可复制提示词，交给你选择的 AI；应用不调用云端 AI。请使用规则调试器验证实际响应，不将样例或静态检查当作完整阅读证据。

## 数据与隐私

应用为本地优先，不要求账户、不内置线上来源。启用图源后，设备会按使用功能访问相应第三方站点；该站点可能看到 IP、请求路径和搜索词。请确认来源可信且拥有访问与保存授权，优先 HTTPS。查看 [隐私政策](PRIVACY.md)、[数据与备份](docs/backup-5.0.1.md)、[免责声明](DISCLAIMER.md)。

## 构建与测试

要求 JDK 17、Android SDK 35、仓库 Gradle 8.4 Wrapper。

```sh
python tests/smoke.py
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assemblePreview
./gradlew :app:connectedDebugAndroidTest
```

设备测试需 Android 14+ 测试设备/模拟器；Windows 使用 gradlew.bat。CI 使用合成测试数据和调试/测试签名。正式发行来自 `preview` 类型，由维护者使用原证书签名，应用 ID 为 `cn.mist.reader.next.preview.stable`；调试或历史 `release` APK 不是正式覆盖渠道。仓库不包含签名密钥，请勿将未签名或测试签名 APK 作为正式版发行。维护前阅读 [AGENTS.md](AGENTS.md)。

## 许可与致谢

源代码采用 [GPL-3.0-only](LICENSE)。界面参考 [MeiloX](https://github.com/MeiloX/MeiloX) 和 [Glasmio](https://github.com/NEORUAA/Glasmio) 的公开动效及材质研究，采用独立 Android 实现；不捆绑 Apple 字体或专有图标，非这些项目的官方客户端。三个示例短漫由 AI 生成；演示截图使用合成素材。Gradle Wrapper 按原有 [Apache-2.0 许可](docs/gradle-license.txt) 分发。第三方依赖适用各自许可。欢迎在 [Issues](https://github.com/glc16828/MistReader/issues) 提交脱敏复现步骤。
