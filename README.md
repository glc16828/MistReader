# 雾漫 · MistReader 3.1.1

[![Android](https://github.com/glc16828/MistReader/actions/workflows/android.yml/badge.svg)](https://github.com/glc16828/MistReader/actions/workflows/android.yml)

Android 14（API 34）及以上的漫画阅读器。支持本地导入、自定义图源、离线下载。首次打开可体验三篇原创短漫，无需注册或联网。

## 开始使用

- **本地导入**　点首页加号选择 CBZ、ZIP、PDF、图片型 EPUB、多张图片或文件夹。应用会把图片复制到私有目录，按文件名自然排序。移出书架会删除应用内的本地副本。
- **在线搜索**　点首页右上角的图层图标，粘贴链接或选择 JSON 文件。新图源默认关闭，可单独启用或批量启用筛选结果。启用数量不限，最多并发八个搜索任务。点图源右侧的更多按钮可测试搜索或移除单条规则。
- **离线阅读**　在作品详情中点「离线阅读」，勾选有权保存的章节。书架右上角可打开下载管理。整章下载完成后，移除图源也能在下载管理中阅读。下载时请保持应用开启；下载队列可以暂停、继续、失败重试，已完成画页可恢复。
- **书架**　作品详情右上角可收藏。书架支持搜索、按标题或阅读顺序排列，以及在读、未读、本地和书签筛选。历史页可以删除单条记录。
- **阅读器**　点画面中央隐藏工具栏，点页码跳转。可设置条漫、左右方向翻页、画面亮度、音量键翻页及隐藏工具栏时的页码。书签记录具体章节和页数。
- **偏好设置**　从底栏「设置」可开关沉浸阅读、屏幕常亮、触感反馈、玻璃折射和减少动态效果。使用原生着色器处理玻璃高光和折射，设备性能不足时可选择省电模式。

## 3.1.1 网络兼容修复

- 公网 DNS 混合结果只使用通过检查的地址；支持公网 IPv4 的合法 DNS64/NAT64 地址及 Android 当前网络声明的 /96 转换前缀。仍拒绝内网、回环、测试网、伪造转换与凭据请求。
- 预览网络测试包使用独立 ID `cn.mist.reader.next.preview.network`，可与旧预览和正式版并存。

## 3.1 更新

- Android 14+：重新设计玻璃折射和高光、按压回弹、悬浮导航、封面至详情的位置与尺寸过渡、锚点玻璃菜单、渐进式边缘模糊、分组设置、深色与低能耗选项。实际帧率依赖设备。
- 启动图标可切换「雾页」与「暖狐」，包含 Android 自适应与系统主题图层。
- 图源导入可预览、分组、导出、批量检查。文件先原子保存成功，再更新界面；支持受限的声明式规则，具体兼容范围见 [图源格式](docs/sources.md)。不执行第三方 JavaScript、Java 桥接或未知解码器。
- 阅读器增加双页与纵向分页、单双页布局、双击缩放、图像边缘裁切/滤镜、可调整触控区域、画页预览、阅读配置和预加载。跨页续读保留偏移位置；宽图可选择左半或右半。
- 书架加入分类、阅读状态、已读/未读标记、手动换源及更新检查。可启用 Wi-Fi 定期检查（由应用运行时执行，不强制后台常驻）。
- 下载支持持久队列、暂停、继续、重试、Wi-Fi 限制及缓存额度。导入可读取本地文件夹、PDF 和图片型 EPUB。
- 备份恢复包含图源、书架、阅读记录、书签、分类及设置，不包含漫画图片。支持无痕阅读、本机自动备份及手动导出不含 URL 或搜索词的故障记录。

## 3.0 原生化

- 全部应用页面使用 Kotlin 与 Jetpack Compose，首页、书架、历史、设置和独立搜索按钮共用悬浮导航。首页两秒内连续返回两次回到桌面。
- 阅读时默认隐藏系统栏。顶部显示书名和书签，底部分开放置页码进度和翻页操作。Android 12 及以上支持背景模糊，Android 13 及以上支持边缘着色器。实际效果随设备和系统设置而异。
- 阅读亮度默认根据环境光自动调节，可改用系统亮度或手动模式。只调整当前窗口，退出阅读后恢复系统设置。
- 增加条漫自动滚动、可选页间距、章节定位、翻页衔接、已下载筛选和图片缓存清理。清理缓存不删除离线章节。

## 数据与隐私

无内置图源和预填地址。请只导入可信配置。使用在线功能后，设备直接请求对应站点，对方可以接收 IP、搜索词和图片请求。支持明文 HTTP，建议优先使用 HTTPS。规则解析器不会执行图源附带的脚本。详见[图源格式](docs/sources.md)。

3.0 沿用 2.0 的应用 ID `cn.mist.reader.next`，可与 1.x 并存。同签名覆盖升级会尝试从旧版本地存储读取书架、历史、图源、书签与下载。首次启动请等待迁移完成，保留自己的原始文件。清除应用数据或卸载会删除该版本的本机数据。

## 构建与测试

使用 JDK 17、Android SDK 35 和项目内的 Gradle 8.4 Wrapper。

```sh
python tests/smoke.py
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:assemblePreview
# 使用 Android 14+ 模拟器或已连接测试设备运行导入回归测试
./gradlew :app:connectedDebugAndroidTest
```

Windows 使用 gradlew.bat。项目检查、JUnit 规则测试和 Robolectric 界面测试均使用本地模拟数据。真机验证建议覆盖光线传感器、刘海屏、音量键、长条图片、旧版迁移和低端设备动画。

GitHub Actions 生成 MistReader-debug、R8 精简的 MistReader-compact-preview 和 MistReader-release-unsigned。后者需要开发者自行签名。项目不包含签名密钥。调试包使用独立应用 ID `cn.mist.reader.next.preview`，网络测试 APK 使用 `cn.mist.reader.next.preview.network`，均可和正式版并存；正式版本仍使用原 ID 和维护者签名。不要卸载已有正式版来测试预览。

## 维护

- Main.kt、Screens.kt 和 Reader.kt 负责窗口、页面和阅读视图。Glass.kt 负责背景采样、边缘折射和动画。
- Core.kt 负责规则和网络，Library.kt 保存书架、章节和离线文件。Migration.kt 只在检测到旧数据时用不显示的 WebView 读取旧版本机数据库。该组件禁止联网，不加载网站，不执行图源脚本。
- 贡献前请阅读 [AGENTS.md](AGENTS.md)。

## 许可与致谢

MistReader 采用 [GPL-3.0-only](LICENSE)。界面设计参考 [MeiloX](https://github.com/MeiloX/MeiloX) 和 [Glasmio](https://github.com/NEORUAA/Glasmio) 的公开动效及材质研究；采用独立 Android 实现，不捆绑 Apple 字体或专有图标。三篇示例短漫由 AI 生成。Gradle Wrapper 按其原有 [Apache-2.0 许可](docs/gradle-license.txt) 分发。
