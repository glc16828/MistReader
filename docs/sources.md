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
