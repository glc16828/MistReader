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

图源名称、站点地址、搜索模板共同标识一条记录。重复导入可更新同一规则。新的兼容图源默认启用，重复导入保留用户选择的启用状态；不兼容规则始终停用，来源文件中的启用字段不会覆盖这些选择。通过格式检查不表示服务器在线。原生搜索规则、原生阅读规则分别有格式诊断；即使搜索语法通过，章节或图片仍可能需要无法解析的专用规则，不能据此宣称完整可读。TLS 证书链、DNS、连接超时、HTTP/2 断流、HTTP 403 等是网络或网站访问问题，并非规则语法；不会通过忽略证书校验、注入登录凭据或绕过限制处理。

## 2.0 兼容格式

搜索模板还接受 `/search?q={{searchKey}}&p={{searchPage}}`，相对路径以 bookSourceUrl 为基准。支持常用的 `@css:`、`@xpath:`、`@json:` 前缀、CSS ID 选择器和 `$['books']` 格式的 JSON 键。仅支持部分选择器与路径表达式。

导入后自动分批检测新导入图源，依次检查规则、搜索、目录、画页和少量图片响应字节；可随时停止。手动测试可输入关键词，留空时尝试常见关键词。规则不兼容及确定的内容失败会预选供用户确认后批量删除；无匹配、网络异常和限流等情况仍为待检查，不自动删除。显示时间涵盖请求与解析，不能证明所有章节均可阅读。下载仅使用已启用来源提供的可访问内容。

## 3.0 原生搜索

在首页点图层按钮添加来源，可按名称、分组、地址筛选并批量启用。来源管理中的“打开网站”仅在用户点击后交给系统浏览器；拒绝脚本、凭据地址、本机/局域网 IP 等明显非公网地址，浏览器自行进行 DNS 与 TLS 校验。即使原生规则不兼容，公开站点地址也可独立打开（是否能够访问仍取决于站点和网络）。启用数量不限。每次搜索按最多八个并发任务排队，返回的结果逐批显示。点击停止可取消等待或忽略后续结果。规则支持范围以 Core.kt 和 NativeTest.kt 为准。选择器由 jsoup 处理，个别非标准 HTML 或 XPath 与旧版浏览器的结果可能不同。

## 推荐与发现

首页和发现页使用**已经启用的图源实际提供的数据**，不再内置推荐漫画或编造分类、榜单。支持简单公开 GET 发现入口，如 `ruleFindUrl` / `ruleDiscoverUrl` / `ruleExploreUrl` / `exploreUrl`，以及显式的 `ruleRecommendUrl`、`ruleRankUrl`、`ruleCategoryUrl`、`ruleUpdateUrl`。例如：

```json
{
  "ruleFindUrl": "热门推荐::/recommend\n本周排行::/rank?page={{page}}\n恋爱::/category/romance",
  "ruleFindList": "$.books",
  "ruleFindName": "$.title",
  "ruleFindNoteUrl": "$.url",
  "ruleFindCoverUrl": "$.cover"
}
```

也可使用仅含 `title` / `url`（可选 `kind`）字符串的 JSON 栏目数组，例如 `[{"title":"冒险","url":"/genre/adventure","kind":"category"}]`。发现专用选择器缺失时尝试相应搜索选择器；无法解析的必要规则会跳过本栏目，不影响普通搜索。榜单仅来自图源明示的榜单入口，顺序保持原样；其他栏目保留图源提供的名称，不推测名次。没有网站推荐规则时，可从至多三个当前启用图源自动搜索“漫画”，结果标记为“搜索发现”，并非网站推荐或排行榜。

仅在有启用且兼容的图源时自动发现。新增、停用或修改图源会立即隐藏其旧内容、取消过期请求并延迟重新识别；最多三个并发发现请求，每次加载 12 个栏目，每栏最多 24 部漫画，总显示栏目上限 72，先展示明确推荐。可手动刷新或加载更多栏目；同一应用会话内成功结果缓存 20 分钟，错误短暂退避。所有链接和请求头仍遵守下节安全限制，不执行发现脚本、登录或验证码绕过。

图源管理中长按任一来源进入选择，点按勾选；管理菜单可选择当前列表、全部或失败来源。返回退出选择。删除必须确认，不会连带清除缓存、下载或阅读记录。

## 安全声明式规则（兼容范围扩展）

雾漫会为每条图源显示格式不兼容的具体原因；格式通过也不代表服务器在线或章节、图片实际可访问。

- **搜索模板**：支持旧式 `|char=gbk`、`|char=gb2312`、`|char=big5`、`|charset=UTF-8` 等有限编码后缀，按指定字符集编码关键词，并从请求地址移除后缀；响应优先遵守明示编码。支持 searchKey、searchPage，也支持 `{{key}}`、`{{page}}`、`{{searchKey}}`、`{{searchPage}}`。页码从 1 开始，固定分页偏移可用 `{{(searchPage-1)*20}}` 或 `{{20*(searchPage-1)}}`；其他动态表达式不执行。
- **CSS / XPath / JSONPath**：支持 `@css:`、`@xpath:`、`@json:` 前缀，普通 CSS、HTML 属性和异次元的 `class.foo bar@tag.a@href` 写法，XPath 属性谓词，JSONPath 的属性、整数/负数索引、通配符、限定深度的递归属性查找。JSONPath 仅增加 `[?(@.title)]` 固定字段存在检查、`[?(@.type==30)]` / `!=` 固定值比较、`[?(@.style=~/30/)]` 受限 RE2/J 匹配；不执行脚本过滤器、方法调用或任意表达式。CSS `[src~=jpg]` 等固定字面属性匹配可用，任意内嵌正则仍不支持。
- **组合规则**：`||` 或 `|` 表示依次尝试，`&&` 或 `&` 表示合并，列表规则开头 `-` 倒序。可在普通字符串结果上用 `#原文本#替换文本` 做替换；有限长度、受限结构的正则捕获替换使用线性复杂度的 RE2/J，拒绝复杂的重复分组、回溯引用与环视等；选择器内嵌任意正则不支持。URL 查询字符串的 & 保留原样。
- **链接模板**：`https://test.invalid/read/{$.id}` 从当前 JSON 节点提取字段并做 URL 编码；仅单独插值时保留字段值并在请求前校验 URL。
- **变量**：`$.title@put:{comic_id:$.id}` 保存当前条目内的少量字符串字段；`https://test.invalid/read/@get:{comic_id}` 安全代入已保存变量。只从选择器读取少量数据，不执行 JS。也识别简单的 `{{result.id}}` 字段读取声明。
- **请求元数据**：仅 GET/HEAD、HTTP(S) 公网地址，可用 `@Header:{Referer:host,"Accept-Language":"zh-CN"}`（Referer 也支持 thisPage）、静态 User-Agent、Accept/Accept-Language 及少量内容协商、平台版本字段；`@charset:GB18030` 等固定编码也可使用。网页请求、封面/阅读图片、图源验图与下载均应用相同的允许请求头；图片的公开 Referer 和静态 User-Agent 等元数据在请求前再校验，Accept-Encoding 由网络库协商。图片检测使用实际 GET 的少量响应字节识别 JPEG、PNG、GIF、WebP、BMP、AVIF、HEIF 等格式，不只凭 Content-Type 判定；这不代表整张图片已经解码成功。Cookie、Authorization、Host、自定义密钥或动态请求头不注入，并显示已忽略警告；依赖这些凭据或头的站点可能无法读取。搜索地址中的静态访问凭据被拒绝。
- **声明式兼容补充**：支持 `sourceName` / `sourceUrl`、`searchUrl`、`ruleSearchBookList`、`ruleSearchBookName`、`ruleSearchBookUrl`、`ruleCatalogList`、`ruleChapterLink`、`ruleImageList` 等明确别名，优先原字段。章节地址中明示 `-`、`""`、`''` 可使用当前目录页面（真正缺失仍不兼容）。仅固定写法 `@js:baseUrl` / `@js:thisPage`、`选择器@js:result ? result : baseUrl`、`选择器<js>result+'@header:{User-Agent:mobile}'</js>` 可转换为等价原生当前页、空值回退或静态请求头，绝不运行 JS。遇到 `声明式规则||专用规则` 仅尝试前置安全分支，忽略后续代码和可能属于代码的请求元数据，并显示兼容提示；没有可用前置分支仍不支持。
- **不支持**：异次元的专有编码 `:_R..._`、外部 JS/Java/桥接、任意代码/WebView、专用图片解码器、动态签名、自动登录/验证码/访问控制绕过及任意 POST。遇到这些规则会显示原因，而非执行；无法解析的附加元数据或可选详情规则被安全忽略并提示，必要规则不支持则不能启用。
- **限制**：规则、节点数、变量、分页与替换文本都有上限，阻止凭据 URL、内网/本机地址以及重定向到非公开目标。不会把外部规则或个人阅读数据内置到 APK；仅用户明确导入并启用图源后联网。
