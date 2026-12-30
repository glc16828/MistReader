# 雾漫 5.x 正式版更新与覆盖安装

## 分发身份

从 4.1 起实际交付的紧凑体验包，应用 ID 为 `cn.mist.reader.next.preview.stable`。5.0 候选版延续此 ID、既有维护者签名、用户数据和启动器别名，版本名称为 `5.0.0`、versionCode 23。5.0.1 正式版延续原分发身份，版本名称为 `5.0.1`、versionCode 24。保留 Gradle 的 `preview` 构建类型名称仅为兼容既有 CI；向实际用户分发的 5.x 包必须取自该构建类型，并由维护者使用原有证书签名。不要发布 CI 调试签名的紧凑包。旧 Gradle `release` 产物的应用 ID 为 `cn.mist.reader.next`，属于独立历史包，不是现有体验用户的覆盖安装渠道。

已有 4.9 或 5.0 用户可以使用原包名和原签名直接覆盖安装 5.0.1，**不要先卸载**。操作前可使用本机备份保留收藏与阅读进度。APK 安装失败时不清除原应用的数据，也不提示通过卸载解决。Android 负责最终验签和安装。

## GitHub Releases 合同

5.0 的更新入口是「设置 → 关于雾漫 → 检查更新」。没有启动时自动检查、自动下载、第三方更新服务器、登录令牌或后台安装。
- 只请求公开的 [glc16828/MistReader 正式发行版](https://github.com/glc16828/MistReader/releases)，对应 REST API `https://api.github.com/repos/glc16828/MistReader/releases/latest`。
- 正式发行标签严格为 `vX.Y.Z`（例如 `v5.0.1`）；不要用草稿或预发行版作为正式更新。
- 上传唯一的含同包名、同证书、递增 versionCode、严格匹配 versionName 的 APK，附件命名 `MistReader-X.Y.Z.apk`（例如 `MistReader-5.0.1.apk`）。GitHub Release 附件自身须具备官方 REST 元数据中的 `digest: sha256:…` 字段。未发布、附件命名不符、元数据不完整等均明确报告失败，不猜测附件、不向其他账号查找，也不会把更新服务异常显示为「已是最新」。
- 比较三个数值版本字段；拒绝低版本安装。用户确认获取更新包后，限制包大小为 128 MiB，逐字节验证 GitHub 提供的 SHA-256 与声明大小，并且不接受不受信任的重定向。安装前再次检查完整性，通过 Android PackageManager 读取 APK 包名、当前签名证书集合、versionName 与 longVersionCode；所有项目必须和当前安装身份及发行信息一致。
- 更新 APK 单独缓存在应用私有更新目录，只有验证后才通过单独的 FileProvider 授予系统安装器只读 URI。用户须亲自点击「安装更新」，必要时在 Android 系统中授权本应用安装其他应用，然后返回再次点击。无静默安装；如用户取消系统安装，可重新尝试。校验异常的临时文件会清理，过期更新包会在后续获取更新包时回收。
- 当前仅支持完整单 APK，不支持拆分 APK bundles、差分更新、其他签名或自动版本迁移。版本签名及 SHA-256 验证不会替代用户确认和系统验签。

REST Release asset 的 digest 字段参见 [GitHub REST 文档](https://docs.github.com/en/rest/releases/assets)。APK 安装权限由 [Android PackageManager](https://developer.android.com/reference/android/content/pm/PackageManager#canRequestPackageInstalls()) 管理。

## 验证边界

本地/CI 模拟 API 与下载响应，覆盖版本、仓库、附件、摘要、大小、URI 重定向、证书集合、错误及取消。设备测试调用 Android 实际 APK 包解析与 FileProvider 权限检查。覆盖安装测试以 4.9／5.0 原始代码创建固定测试数据，分别直接用两个生产精简基线覆盖到生产精简 5.0.1，使用同应用 ID、同 CI 测试签名；升级后核对收藏、续读页码与页内位置、书签、缓存文件、图源、封面和图标。维护者签名在 CI 外管理，实际用户签名包额外进行证书、清单及真实签名 APK 安装检查（见正式发版验收）。

在真实公共 Release 资产上传与签名验证以前，不能声称真实在线更新与系统安装流程已验证；测试候选包可先分发给维护者试用。不将测试结果伪装成已经公开发行。


## 5.0.2 自动检查（新增）

首次进入 5.0.2 不自动联网（也包括旧版本覆盖后的第一次启动）。后续正式签名
版本进入前台时可在「关于雾漫」关闭或开启自动检查；默认开启，成功或失败均最多
每 24 小时发起一次元数据请求，退出前台可取消。仅通知已发现的新版本，错误静默。
手动检查仍可随时使用，获取 APK 与系统确认安装仍需用户主动操作。
5.0.2 的 versionCode 为 25；包名和维护者证书不变。


## 5.0.2 自动检查更新

5.0 / 5.0.1 为手动检查模式。5.0.2 新增「关于雾漫 → 自动检查更新」开关，默认开启，首次进入该版本保持离线，之后仅正式签名前台应用最多每天检查一次 GitHub 公开发行元数据。不会自动下载或安装；关闭后仍可手动检查。新版本号 5.0.2，versionCode 25，正式附件 `MistReader-5.0.2.apk`，覆盖安装沿用既有实际签名。详见 [5.0.2 验证记录](release-5.0.2.md)。
