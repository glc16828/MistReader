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

## 安全声明式规则（兼容范围扩展）

雾漫会为每条图源显示格式不兼容的具体原因；格式通过也不代表服务器在线或章节、图片实际可访问。

- **搜索模板**：支持 searchKey、searchPage，也支持 `{{key}}`、`{{page}}`、`{{searchKey}}`、`{{searchPage}}`。页码从 1 开始，固定分页偏移可用 `{{(searchPage-1)*20}}` 或 `{{20*(searchPage-1)}}`；其他动态表达式不执行。
- **CSS / XPath / JSONPath**：支持 `@css:`、`@xpath:`、`@json:` 前缀，普通 CSS、HTML 属性和异次元的 `class.foo bar@tag.a@href` 写法，XPath 属性谓词，JSONPath 的属性、整数/负数索引、通配符、限定深度的递归属性查找。JSONPath 脚本过滤器、完整表达式语言暂不支持。
- **组合规则**：`||` 或 `|` 表示依次尝试，`&&` 或 `&` 表示合并，列表规则开头 `-` 倒序。可在普通字符串结果上用 `#原文本#替换文本` 做替换；有限长度、受限结构的正则捕获替换使用线性复杂度的 RE2/J，拒绝复杂的重复分组、回溯引用与环视等；选择器内嵌任意正则不支持。URL 查询字符串的 & 保留原样。
- **链接模板**：`https://test.invalid/read/{$.id}` 从当前 JSON 节点提取字段并做 URL 编码；仅单独插值时保留字段值并在请求前校验 URL。
- **变量**：`$.title@put:{comic_id:$.id}` 保存当前条目内的少量字符串字段；`https://test.invalid/read/@get:{comic_id}` 安全代入已保存变量。只从选择器读取少量数据，不执行 JS。也识别简单的 `{{result.id}}` 字段读取声明。
- **请求元数据**：仅 GET/HEAD、HTTP(S) 公网地址，可用 `@Header:{Referer:host,"Accept-Language":"zh-CN"}`（Referer 也支持 thisPage）、静态 User-Agent、Accept/Accept-Language 及少量内容协商、平台版本字段；`@charset:GB18030` 等固定编码也可使用。网页请求应用这些元数据，图片路径支持公开 Referer。Cookie、Authorization、Host、自定义密钥或动态请求头不注入，并显示已忽略警告；依赖这些凭据或头的站点可能无法读取。搜索地址中的静态访问凭据被拒绝。
- **不支持**：异次元的专有编码 `:_R..._`、外部 JS/Java/桥接、任意代码/WebView、专用图片解码器、动态签名、自动登录/验证码/访问控制绕过及任意 POST。遇到这些规则会显示原因，而非执行；无法解析的附加元数据或可选详情规则被安全忽略并提示，必要规则不支持则不能启用。
- **限制**：规则、节点数、变量、分页与替换文本都有上限，阻止凭据 URL、内网/本机地址以及重定向到非公开目标。不会把外部规则或个人阅读数据内置到 APK；仅用户明确导入并启用图源后联网。
