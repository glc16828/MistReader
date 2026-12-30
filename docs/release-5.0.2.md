# 雾漫 5.0.2 正式版验证记录

- 实际 APK 对应源码： [61258ea](https://github.com/glc16828/MistReader/commit/61258ea936e4955fec6cd58d40d914050201f626)；后续首页和截图为独立文档提交。
- [候选构建与回归测试](https://github.com/glc16828/MistReader/actions/runs/52783442744)：八项全部通过，JVM 354 项，Android 14 / 15 各执行 60 项（各有 8 项条件跳过），无失败；旧版 4.7、4.8、4.9、5.0、5.0.1 迁移回归通过。
- [原维护者签名的实际覆盖安装](https://github.com/glc16828/MistReader/actions/runs/52788180526)：签名校验；5.0.1 覆盖到正式 5.0.2，重启及收藏、进度、源、缓存数据、设置均保持；模拟器实际 UI 可见收藏、图源。该工作流仅因草稿 tag API 404 未完成发行，已经以原草稿 ID 恢复正式发布。
- [正式发行与第一次线上更新验证](https://github.com/glc16828/MistReader/actions/runs/52789781031)：公开发行成功；两次真实应用内查版、下载、摘要/版本/包名/证书核验，以及 Android 系统覆盖安装 versionCode 25 均成功。安装后同次自动脚本未能确认重启；后续复测遇到更新器网络/资源异常提示，未进入安装（[复测日志](https://github.com/glc16828/MistReader/actions/runs/52791924766)）。独立原签名覆盖安装与启动已经验证；需真机复核线上更新后的首次启动。[下载](https://github.com/glc16828/MistReader/releases/tag/v5.0.2)
- SHA-256：`3ccefed78958d98fd7cb91bca61c6b7c34acec7bcb971554223d15bac8545926`；8,350,602 字节；包名 `cn.mist.reader.next.preview.stable`，versionCode 25，Android 14+。
- 兼容性证书 SHA-256：`a679c14066d985f24e169e2ccf6adb7a30bff180c04d295e745161b1754b8f3c`（与正式版 5.0.1 一致）。
- README 六张截图来自实际运行的签名 APK，全部为合成数据；没有公开用户图源和漫画。阅读器截图未通过自动界面确认，未列入。
- 未使用 Android 17 真机；真实网站源数据、网络可用性和截图里用户报告的实际 30 条图源需用户验收（30 个合成规则变体导出再导入通过）。
