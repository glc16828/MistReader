# 图源格式

入口接受单个 JSON 对象、对象数组或受支持的压缩分享包。下方只使用保留的 .invalid 域名，方便本地测试。它不会连接真实网站。

```json
{
  "bookSourceName": "测试",
  "bookSourceUrl": "https://test.invalid",
  "ruleSearchUrl": "https://test.invalid/search?q=searchKey&p=searchPage",
  "ruleSearchList": "$.books",
  "ruleSearchName": "$.title",
  "ruleSearchNoteUrl": "$.url",
  "ruleChapterList": "li",
  "ruleChapterName": "a@text",
  "ruleContentUrl": "a@href",
  "ruleBookContent": "img@src"
}
```

1. 搜索时将 searchKey 替换为编码后的关键词，searchPage 从 1 开始。示例读取 books 数组中的标题与详情链接。
2. 详情页用 li 选取章节，从链接文字和 href 取得章节名与地址。相对链接以响应地址为基准。
3. 章节页从 img 的 src 提取图片。可选字段 ruleSearchCoverUrl、ruleSearchAuthor 和 ruleIntroduce 对应封面、作者和简介。

图源名称、站点地址、搜索模板共同标识一条记录。重复导入可更新同一规则。新规则默认停用，来源文件中的启用字段不会自动生效。可尝试仅表示通过格式检查。

## 2.0 兼容格式

搜索模板还接受 `/search?q={{searchKey}}&p={{searchPage}}`，相对路径以 bookSourceUrl 为基准。支持常用的 `@css:`、`@xpath:`、`@json:` 前缀、CSS ID 选择器和 `$['books']` 格式的 JSON 键。仅支持部分选择器与路径表达式。

手动测试会向所选来源发送输入的关键词和第一页请求。显示时间涵盖请求与解析，无法据此判断所有章节是否能阅读。下载仅使用当前已启用来源提供的可访问内容。

## 3.0 原生搜索

在首页点图层按钮添加来源，可按名称、分组、地址筛选并批量启用。启用数量不限。每次搜索按最多八个并发任务排队，返回的结果逐批显示。点击停止可取消等待或忽略后续结果。规则支持范围以 Core.kt 和 NativeTest.kt 为准。选择器由 jsoup 处理，个别非标准 HTML 或 XPath 与旧版浏览器的结果可能不同。
