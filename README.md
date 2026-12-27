# 雾漫 · MistReader 2.0

[![Android](https://github.com/glc16828/MistReader/actions/workflows/android.yml/badge.svg)](https://github.com/glc16828/MistReader/actions/workflows/android.yml)

Android 8.0 及以上的漫画阅读器。支持本地导入、自定义图源、离线下载。首次打开可直接试读三篇原创短漫，无需注册或联网。

## 开始使用

- **本地导入**　点首页加号选择 CBZ、ZIP 或多张图片。应用会把图片复制到私有目录，按文件名自然排序。移出书架会删除应用内的本地副本。
- **在线搜索**　在图源页粘贴链接或选择 JSON 文件。新图源默认关闭，点启用后即可搜索。最多同时启用六个来源。点图源右侧的更多按钮可测试搜索或移除单条规则。
- **离线阅读**　在作品详情中点「离线阅读」，勾选有权保存的章节。书架右上角可打开下载管理。整章下载完成后，移除图源也能在下载管理中阅读。下载时请保持应用开启，中断的章节需重新下载。
- **书架**　作品详情右上角可收藏。书架支持搜索、按标题或阅读顺序排列，以及在读、未读、本地和书签筛选。历史页可以删除单条记录。
- **阅读器**　点画面中央隐藏工具栏，点页码跳转。可设置条漫、左右方向翻页、画面亮度、音量键翻页及隐藏工具栏时的页码。书签记录具体章节和页数。
- **偏好设置**　首页右上角可开关沉浸阅读、屏幕常亮、触感反馈、玻璃折射和减少动态效果。Android 13 及以上在支持的设备上使用原生着色器处理导航高光边缘，其他设备使用半透明高光。

## 数据与隐私

无内置图源和预填地址。请只导入可信配置。使用在线功能后，设备直接请求对应站点，对方可以接收 IP、搜索词和图片请求。支持明文 HTTP，建议优先使用 HTTPS。规则解析器不会执行图源附带的脚本。详见[图源格式](docs/sources.md)。

2.0 使用独立应用 ID `cn.mist.reader.next`，可与 1.x 并存。两个版本的书架、图源、历史和下载互相独立。清除应用数据或卸载会删除该版本的本机数据。

## 构建与测试

使用 JDK 17、Android SDK 34 和项目内的 Gradle 8.4 Wrapper。

```sh
./gradlew :app:assembleDebug :app:assembleRelease
python -m pip install playwright==1.51.0
python -m playwright install chromium
python tests/smoke.py
```

Windows 使用 gradlew.bat。已有 Chrome 时可设置 CHROME_BIN 指向浏览器程序，跳过 Chromium 下载。测试使用本地模拟数据，覆盖启动、导航、书架、书签、阅读进度、搜索、下载及移除来源后的离线阅读。

GitHub Actions 生成 MistReader-debug 和 MistReader-release-unsigned。后者需要开发者自行签名。项目不包含签名密钥。自动构建的调试包与维护者签名的安装包不能相互覆盖。

## 维护

- SettingsActivity.kt 使用 Jetpack Compose，Main.java 负责 Android 系统桥接、文件、网络与着色器。
- assets 目录的 ui.js 管理页面和导航，library.js 管理书架与来源，reader.js 处理阅读设置与书签，offline.js 处理下载，rules.js 解析规则。
- glass.js 和 motion.js 负责交互动画，lens.agsl 负责导航边缘折射。提交前请阅读 [AGENTS.md](AGENTS.md)。

## 许可与致谢

MistReader 采用 [GPL-3.0-only](LICENSE)。界面设计参考 [MeiloX](https://github.com/MeiloX/MeiloX)。三篇示例短漫由 AI 生成。Gradle Wrapper 按其原有 [Apache-2.0 许可](docs/gradle-license.txt) 分发。
