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
