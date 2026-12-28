# 雾漫声明式插件 v1（.mistplugin）
 
插件与普通图源共享同一套公开 HTTP(S) 请求限制、原生规则解析器、导入预览、启停状态和本地阅读数据。插件清单只是带能力声明的 JSON，不需安装 APK，不运行下载的代码。没有预装真实平台插件，也不自带在线内容。

可以把下面结构保存为 UTF-8 的 `.mistplugin` 文件；示例域名是故意不可访问的测试域名，需自行替换成有权访问的公开资源，并按实际响应设计选择器。

```json
{
  "format": "mistplugin",
  "apiVersion": 1,
  "id": "cn.example.comics",
  "version": "1.0.0",
  "capabilities": ["search", "discover", "catalog", "pages"],
  "rules": {
    "bookSourceName": "示例漫画",
    "bookSourceUrl": "https://example.invalid",
    "ruleSearchUrl": "/search?q={{searchKey}}",
    "ruleSearchList": "$.books",
    "ruleSearchName": "$.title",
    "ruleSearchNoteUrl": "$.url",
    "ruleSearchCoverUrl": "$.cover",
    "ruleRecommendUrl": "/recommended",
    "ruleChapterList": "$.chapters",
    "ruleChapterName": "$.title",
    "ruleContentUrl": "$.url",
    "ruleBookContent": "$.images"
  }
}
```

- `format` 固定为 mistplugin；`apiVersion` 为整数 1；`id` 由小写字母、数字、点、短横线和下划线组合；版本按三段数字书写（可带预发布后缀）。
- `rules` 使用现有声明式图源字段，值均为字符串；字段和规则示例见 [sources.md](sources.md)。本例假定推荐响应与搜索响应相同，真实场景可用独立的推荐选择器。
- 至少声明 search（搜索）或 discover（发现/推荐）之一；pages（画页）依赖 catalog（目录）。未声明的能力不会调用，声明并不代表真实网站在线或页面结构有效。
- 只有 discover 或 search 的目录展示插件可用于找到作品。没有完整原生画页能力时，应提供明确的官方网页入口，不应虚构可读章节。
- 同一站点的不同插件 ID 不应混用阅读数据；更新同一插件时保留 ID、名称和网站，改变规则或版本不需要删除书架和历史。禁用或删除插件保留本地收藏、已保存阅读历史与离线文件。
- account 为保留能力。当前公开的 v1 插件不支持官方账号登录、VIP 验权、登录 Cookie、授权令牌或付费内容绕过。无授权内容不可读取。测试中仅用本地虚构账户验证免费、需要登录和未授权三种状态。
- 不支持把其他项目的 JavaScript 或 APK 当作插件执行；也不自动执行导入内容。清单里不应有密码、静态 Cookie、Token 或任何秘密。

## 公开网页内容协商与有限搜索

同一网页地址可能按照客户端类型返回完全不同的 HTML，默认 Android UA 与桌面站的选择器不一定匹配。可以使用已有的 `httpUserAgent` 字段明确请求普通公开桌面网页；不用于绕过登录、访问限制或获取授权内容。调试器提供 HTTP 状态、响应类型和大小、选择器命中数、有效结果数，不会显示原始 URL、账号信息、请求头或响应正文。

对于没有公开搜索接口但有静态公开作品列表的站点，可声明 `ruleSearchQueryMode: "publicIndex"`（规则字符串字段）。此模式使用明确的公开同源 GET 索引地址，解析后按作品名或作者名筛选。4.2 支持 `ruleSearchIndexPages` 为 1–4 时使用明确的分页模板，限定请求次数，不代表全站搜索，不允许猜测分页、伪造结果或 POST。规则应明确其有限覆盖范围。

4.1 对此前已导入的原始公开首话验证样本进行严格规则指纹匹配；仅完全未修改的旧样本自动修复桌面网页协商并补充有限搜索。保留已有 ID 和启停状态，不新建任何图源，不增加访问范围。改过的样本不自动覆盖。
