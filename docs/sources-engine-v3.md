# 雾漫 4.5：声明式引擎扩展（MistSource v2 文件容器）

原生源仍为 {"format":"mist-source","version":2,"rules":{...}}。仅扩展内容中的规则能力；无需插件，不运行外部图源脚本。新能力是**公开、已经提供的数据**的确定性解析，不代表访问授权，也不保证所有动态网站或作品可读。旧版本不理解新字段或新管线。

## 多步规则

普通 CSS、XPath、JSONPath 规则保留。新增声明式 @pipe: 后接严格 JSON 对象：select 是普通静态选择器（@root 为原始节点，@raw 为有界原始文本）；mode 为 nodes（默认）或 values；steps 为 1–12 个步骤。返回真实节点或映射对象，可用于列表或取值。可与普通规则用 || / && 组合；不能嵌套管线。每条规则长不超过 4096 字符，最多 4,000 节点、200 万累计字符、16,000 次选择/节点操作。线程取消会停止。普通规则及已有 @data / @nodes / @native 仍有效。

例：网站以可直接读取的 window.PUBLIC = {...}; 公开严格 JSON（没有计算/函数调用或追加语句），可这样把作品列表映射为原生节点：

    {"ruleSearchList":"@pipe:{\"select\":\"@css:script#state\",\"steps\":[{\"op\":\"scriptData\"},{\"op\":\"decodeJson\",\"mode\":\"assignment\",\"name\":\"window.PUBLIC\"},{\"op\":\"select\",\"rule\":\"$.books[*]\"},{\"op\":\"object\",\"fields\":{\"title\":\"$.name\",\"url\":\"$.url\"}}]}","ruleSearchName":"$.title","ruleSearchNoteUrl":"$.url"}

可用步骤：

- select：指定 rule，可选 mode，在每个上一步节点继续选择。
- scriptData：只取已选择 script 节点的文本，不执行其中内容。
- decodeJson：可选 mode=json 默认；assignment 或 jsonp 必须提供精确限定变量/回调 name。只接受完整严格 JSON 包装形式。无引用、计算、额外语句或专用脚本解包。
- base64Utf8 / gzipBase64Utf8：普通可公开读取的 Base64 UTF-8 或 Base64 包裹的标准 Gzip 数据；严格 UTF-8、解压限额。不是加密、签名或授权协议。
- object：fields 对象将最多 12 个字段映射到静态选择器。
- filter：每节点 rule，match 为 nonEmpty、equals、notEquals、contains；除 nonEmpty 外需 value 字符串。
- distinct：按 rule 非空值去重。
- sort：按 rule 稳定排序；type=text 默认或 number（非数字排末），可选 descending 布尔值。
- reverse；take / drop 使用 count（0–4000）。
- join：delimiter 固定分隔符最长 32 字符；urlEncode 进行 UTF-8 URL 组件编码。
- transform：rule 是现有 @native 转换的 JSON 对象但省略 select，例如 {"op":"transform","rule":{"op":"affix","prefix":"/book/","suffix":""}}。不会调用脚本。
- object、filter、distinct、sort 可用 @self 表示当前字符串。

这些步骤不含网络请求、Cookie、登录、任意 Java/Android 桥接、图片去加密或加签、自定义 JS 执行。发现需要登录/付费/访问验证，停止并显示原因。

## 多阶段公开请求和游标

- 搜索可设置 ruleSearchNextUrl（仅首请求为同源公开 HTTPS GET）；推荐可为相应系列设置 ruleFindNextUrl、ruleRecommendNextUrl 等。在每个响应选择明确存在的下一页地址，不推测下一页。最多 10 页，逐页读取直至目标页，遇到循环、跨域、凭据、超限、空地址或取消停止。它会重放必要的前页；固定页码仍优先选择普通模板。
- 原有章目录 ruleChapterNextUrl 与章节内容 ruleContentNextUrl 可以使用 @pipe 组成站点公开返回的游标地址；只跟随明确的同源下一页。没有专用接口发现。
- ruleImageResolve：若章节的 ruleBookContent 选择到的是同源、公开 HTTPS 中间文档而非直接图片，明确设置该字段作为中间文档的图片规则；按顺序最多访问 96 个中间文档，最终图片仍走现有网络和格式校验。每个中间页必须产生至少一张图，否则不宣称完整章节；循环和不安全地址拒绝。
- 可选 rulePageRender=dom 是受限的正常公开页面 DOM 辅助，仅适用于章节 HTML。默认不启用。单文档模式，不与中间画页或章节内翻页组合；只允许快照中实际可见并无查询参数的 HTTPS 画页。HTTP CSP 安全策略存在则拒绝。安卓渲染环境不可用、外部脚本/资源依赖、需要授权或访问验证均不等于支持。禁止任意图源脚本、登录和绕过限制。

## 验证

使用二阶段图片、游标或 DOM 需分别检查搜索/推荐/目录/画页以及实际可读完整性；成功导入或一张图可解码不是整章成功。合成测试只使用 fixture.invalid 和本地模拟响应。不要提交真实站点源、账户凭据或访问控制绕过规则。
