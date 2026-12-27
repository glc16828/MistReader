# 雾漫 · MistReader

一款 Android 漫画阅读器，支持本地阅读和用户自定义图源。适用于 Android 8.0 及以上，建议使用较新的 Android System WebView。

## 开始阅读

- 点首页右上角的加号，导入 ZIP、CBZ 或多张图片。应用会复制图片到本机私有目录，按文件名排序。移出书架会删除副本。
- 点封面查看目录，点右上角加号收藏。阅读时轻触中央收起工具栏，可选择连续滚动或单页翻阅。底部续读条会回到上次阅读的位置。
- 图源页可导入 JSON 文件或链接。新安装没有图源，导入后需手动启用，最多同时搜索六个图源。升级到 1.1.0 时旧列表会停用一次，书架和历史保留。
- 底栏支持拖动切换和回弹。关闭系统动画时，支持减少动态效果的 WebView 会跳过切换动画。

## 图源和隐私

只导入可信且有权使用的内容。启用在线阅读后，设备会直接请求对应站点，搜索词、IP 和图片请求可能被对方记录。兼容 HTTP，建议优先使用 HTTPS。第三方站点的可用性由其运营方决定。

支持部分异次元 GET、CSS、XPath 和 JSON 路径规则。不会执行导入的脚本。暂不支持登录、付费授权和加密规则。见[图源格式](docs/sources.md)。

## 构建与测试

使用 JDK 17、Android SDK 34 和项目内的 Gradle 8.4 Wrapper。从根目录运行以下命令。

```sh
./gradlew :app:assembleDebug
python -m pip install playwright==1.51.0
python -m playwright install chromium
python tests/smoke.py
```

Windows 可用 gradlew.bat。调试包生成于 app/build/outputs/apk/debug/。自行构建的调试包使用本机密钥，无法直接覆盖其他密钥签名的版本。仓库未包含签名私钥。

## 项目结构

- app/src/main/java 下的 Main.java 管理 Android 文件选择、压缩包、WebView 和网络请求。
- app/src/main/assets 下的 rules.js 处理图源，ui.js 管理界面和阅读进度，glass.js 管理底栏手势，style.css 定义主题。
- tests/smoke.py 用虚构数据离线检查主要流程。贡献前请阅读 [AGENTS.md](AGENTS.md)。

## 许可和致谢

MistReader 采用 [GPL-3.0-only](LICENSE)。界面设计参考 [MeiloX](https://github.com/MeiloX/MeiloX)。随包提供三篇 AI 生成的示例短漫。Gradle Wrapper 按其原有 [Apache-2.0 许可](docs/gradle-license.txt) 分发。
