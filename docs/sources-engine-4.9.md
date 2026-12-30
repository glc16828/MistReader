# 雾漫 4.9 原生引擎专项升级

原生图源仍使用 `{"format":"mist-source","version":2,"rules":{...}}`。已有导入图源的规则字节、本地标识和健康证据不变。新声明需要 4.9；增加新字段属于规则内容变化，而不是修改已有图源标识。这里用保留的 .invalid 域名和合成片段示范，不提供真实网站作品或授权凭据。语法接受、实际搜索、目录完整、画页地址有效、实际解码是不同证据。

## 混合 CSS / XPath / JSONPath

- JSONPath 固定字段过滤支持 `&&`（且）、`||`（或）及分组括号（最多 8 个固定谓词、5 层分组），仍仅支持存在、固定字符串/数字/布尔值、数字范围和受限 RE2/J 匹配。例：`$.items[?(@.visible == true && (@.rank <= 10 || @.name == '示例'))].url`。没有函数、脚本、自定义运算符或代码执行。
- 数组切片支持 `[start:end:stride]`，省略起止位置使用切片方向的默认位置；负数索引、倒序和有限非零步长（-1000～1000）可用。例：`$.images[::2]`、`$.images[::-1]`。图片分页必须按实际声明的完整顺序提取，切片不能冒充完整章节。
- CSS 静态终端提取支持 `@css:a::attr(href)`、`@css:h3::text`，等价于雾漫已有 `@href` / `@text`。XPath 支持 `@xpath:@href` 当前节点属性、`@xpath:text()` 当前节点文本和 `@xpath:normalize-space(//h3/text())` / `@xpath:string(./a/@href)` 的有界首项字符串转换。不是任意 XPath 字符串函数执行环境。
- HTTP JSON 使用严格流式令牌解析，在分配树前限制为 12,000,000 字符、160,000 节点、48 层；内嵌结构化 JSON 仍为 2,000,000 字符/50,000 节点。重复对象键、超限数字/指数、非 JSON 值、未闭合和额外语句一律拒绝，避免用重复访问状态覆盖前一项。

## 新的声明式管线

`@pipe:` 仍为 JSON 对象（`select`, `mode`, `steps`），每条规则最多 4096 字符、18 步、4000 节点、2,000,000 累计文本字符和 24,000 次管线运算。沿用 [4.6 数据映射与公开流程](sources-engine-v4.md) 支持的所有原生操作。

### JSON 中的公开 HTML 片段转为真正节点

假设普通 JSON 响应包含字段 `html`，值为明确公开的 HTML 片段（非需要运行的网页代码），可把 CSS、XPath、JSONPath 混合使用：

```json
{"select":"$.html","mode":"values","steps":[
  {"op":"parseHtml"},
  {"op":"select","rule":"@xpath://a[@class='card']","mode":"nodes"},
  {"op":"object","fields":{
    "title":"@css:h3::text",
    "url":"@xpath:@href",
    "cover":"@css:img::attr(data-src)"
  }}
]}
```

把上面的严格 JSON 压成字符串，前面加 `@pipe:` 后可放入搜索或目录列表字段，后续标题、链接等选择器从映射后的 JSON 节点取 `$.title`、`$.url`、`$.cover`。片段仅由 Jsoup 惰性解析；不会加载脚本、iframe、CSS、网络资源，不执行表单或事件。每个片段最多 250,000 字符，每批最多 128 片段、4000 DOM 节点；显式访问限制停止解析，不回退到其他受限数据。

### 公开字符串处理

- `decodeEntities`：标准 HTML 实体解码。
- `percentDecode`：严格 UTF-8 百分号编码，保留字面量 `+`（不是表单编码），拒绝无效字节和不完整编码。
- `base64UrlUtf8`：URL-safe Base64 的公开 UTF-8 数据；与旧 `base64Utf8`、`gzipBase64Utf8` 同为有界透明格式解析，不用于专用加密、访问控制或签名。
- `flatten`：显式展开嵌套 JSON 数组，如 `{"op":"flatten","depth":2}`（1–4 层，不推断隐藏结构）。
- `resolveUrl`：按实际响应地址解析普通相对公开 HTTPS 链接；拒绝私网、非 HTTPS、凭据、片段和不安全声明。CDN 地址必须是源明确提供、可普通访问的公网页面。

### 响应式 / 懒加载图片候选

假设合成章节 DOM：

```html
<article class="reader">
  <img data-srcset="/img/low.webp 320w, /img/hi.webp 800w" src="/placeholder.png">
  <img data-src="/img/next.avif" src="/placeholder.png">
</article>
```

画页规则：

```json
{"select":"@css:.reader img","steps":[
  {"op":"imageCandidate","attributes":["data-srcset","data-src","src"]}
]}
```

每个明确选中的 `img` 或 `source` 节点按显式属性顺序选取一个真实候选 URL。允许 `src`、`srcset` 和安全普通 `data-*` 属性（最多 8、禁止凭据类名称）；宽度 `w` 或密度 `x` 列表中选实际声明的最大值，不混用单位、不猜 URL、不解析 data URI、模糊逗号或签名参数。如果某个节点未提供安全地址，整条候选流程失败，不将其他已命中画页冒充完整章节。新公开分页/画页流程的必要合并分支失败时会拒绝部分结果；明确 `||` 兼容回退可继续，但访问限制不可回退。达 4000 节点上限后无法证明结果完整，必要原生画页规则报告失败而非截断。

实际格式解码仍由 Android 原生图片解码器完成，例如公开 JPEG、PNG、WebP、AVIF、HEIF（设备支持为准）。不是任意编码或图片碎片还原器：未增加隐藏瓦片、专有加密、受保护画布、任意 CSS 视觉组合、动态签名或图片 URI 内嵌文件执行的支持。

## 明确公开多请求及偏移分页

同源 HTTPS GET 声明增加到最多 **5 步**（与已有的 45 秒流程预算和网络取消共用），每步保持明确的普通公开链接提取。支持仅绑定当前响应字段而不读取下一 URL：

```json
[
  {"bind":{"work":"$.seriesId"}},
  {"select":"$.publicDirectory"},
  {"select":"$.publicChapters"},
  {"bind":{"edition":"$.editionId"}}
]
```

绑定变量整个流程至多 16 个，每次最多 8 个、每个至多 512 字符；字段必须唯一、公开、非凭据。空值、多链接、循环、重定向跨源、不明访问状态或超限停止；不以登录、付费或访问限制为条件寻找替代隐藏数据。

在既有 page / cursor 之外，`ruleChapterPaging`、`ruleContentPaging`、`ruleSearchPaging` 及对应推荐栏目的 JSON 支持：

```json
{"mode":"offset","parameter":"offset","currentRule":"$.offset",
 "totalRule":"$.total","pageSizeRule":"$.size"}
```

必须在明确实际公开 URL 中观测到 `offset` 或 `start` 参数，以及每次响应中的当前偏移、总条数、实际页大小（1–4000）。当前偏移必须与响应 URL 一致；直到当前偏移 + 页大小达到总条数结束。其他查询字段不变。严格目录/画页模式验证每页实际条数和稳定总数；重定向不允许改动声明的页码/游标。当页数上限、超时、循环或者条数不符时明确报告未完整。仍不能改造未知接口、猜测请求、绕过访问控制；已有下一页链接规则与结构化分页互斥。

## 公开 hydration 字面量模式

详见 [hydration-dom-4.9.md](hydration-dom-4.9.md)：普通同源无参数 HTTPS 页面中，完整明确声明为免费或公开章节的惰性 JSON 数组投影。与 [literalDom](literal-dom-4.6.md) 一样不执行远程代码。它不是通用浏览器或 JS/WebView 自动化，不会把任意动态站点判为已支持。

## 验证与诊断

搜索、目录、页面提取与图片请求使用生产路径的同一规则入口。图源调试记录 HTTP 状态、响应种类、匹配数量、公开请求步骤和管线步骤输入/输出数（无 URL、字段值、关键词/凭据/响应原文）。实际调试读取并对封面及首/末有限画页样本做 Android 位图解码；不以 HTTP 字节头或图片地址数量冒充完整阅读。无法访问的源、登录授权要求、语法拒绝、目录或具体画页失败须分开说明。

`NativeEngine49Test`、`HydrationDom49Test`、`NativeEngine45Test`、`NativeEngine46Test` 等均针对合成公开数据进行回归验证。支持这些语法不意味着任何真实站点、特定源合集、全部章节已读成功。AI 制源只生成提示和规则建议，仍须真实结构、权限及实际读取验证。
