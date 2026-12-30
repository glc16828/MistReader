# 4.9 公开 JSON 装载（hydrationDom）

与 4.6 的 `literalDom` 相同，这仍是明确选择、无脚本执行的公开数据解析，不是浏览器或通用动态渲染。4.5 隔离浏览器实验未通过设备验证，4.9 不将其降级为普通同权限进程，也不执行任何网页 JS 或外部图源脚本。对于前端通过已公开、合法可见的初始化 JSON 生成章画的页面，新增精准入口，要求章级明确免费/公开、完整原始图片数组，而不是可能静默跳过项目的通用投影。

以下只为 **合成测试**，不能用于猜测真实站点结构：

```html
<html><head>
  <script id="reader-state" type="application/json">
    {"chapter":{"access":"free","requiresLogin":false,"pageCount":2,
      "pages":[{"image":"/one.webp"},{"image":"/two.jpg"}]}}
  </script>
  <script src="/public-app.js"></script>
</head><body><div id="app"></div></body></html>
```

```json
{
  "bookSourceName": "合成装载数据示例",
  "bookSourceUrl": "https://fixture.invalid",
  "rulePageRender": "hydrationDom",
  "ruleHydrationScript": "reader-state",
  "ruleHydrationArray": "$.chapter.pages",
  "ruleBookContent": "$.image"
}
```

- `ruleHydrationScript`: 明确的 script **id**（不加 #），必须唯一。默认只读取 `application/json` / `application/ld+json` 类型的严格 JSON 对象数据块。
- 仅当网页实际给出的一个完整内联脚本形如 `window.__CHAPTER_DATA__={...};`，且右侧是严格 JSON 对象时，才可额外声明 `"ruleHydrationBinding":"window.__CHAPTER_DATA__"`。该情况下，非空 id 要求与唯一绑定匹配；也可不声明 id，按明确的固定绑定定位唯一完整脚本。整个脚本须是这一个赋值，其余语句、回调、控制流、拼接、`JSON.parse`、转义绑定名或动态变量均拒绝；无脚本执行，不会从复杂脚本中截取有利用途片段。未选中的普通外部 JS 文件一律不读取、不执行。
- `ruleHydrationArray`: 直接 JSON 路径，如 `$.chapter.pages`、`$.chapters[0]['pages']`，最后一级为对象中的明确数组字段。数组原始长度必须在 1–96。数组所属**同一对象**须声明 `access:"free"` / `access:"public"`，或 `isFree:true` / `isPublic:true` 等明确免费/公开字段；只有 canRead 或别处免费标记并不充分。如存在 pageCount/imageCount/totalPages/totalImages，则数值必须和原始数组完全一致。
- `ruleBookContent`: 在每个数组项目上求值的直接路径（`$` 用于字符串项目、`$.image` 用于对象项目）。路径不接受通配、集合、筛选、切片、递归、外部变量、计算或变换；每个项目必须得到一个真实字符串图片地址。拒绝空值、缺失、非字符串、重复和不满足图片地址约束的数组，绝不返回其余部分伪装完整内容。
- 对路径上的对象、整个选中章的数据和每张图检查明确的付费/会员/锁定/登录/预览标记、访问提示及凭据状态，冲突或不明确的已知访问字段一律拒绝；不代表能识别所有站点自定义授权模型，作者仍须验证对应章确实是合法公开完整版。缺少明确免费/公开标记、授权提示、验证码、禁止下载、受限页面、签名或凭据均不应尝试此模式。
- 仍使用公开 DOM 模式既有同源 HTTPS 章节地址、实际 HTTP 响应类型/访问限制、重定向和 160KB 限制。章节及输出图片 URL 都必须是同源无参数无片段的普通图片扩展名；输出 URL 约束不是图片最终跨域重定向或实际图像解码保证，后续图片照常使用原生网络校验。禁止组合中间画页、画页后续请求或分页。拒绝地址重写、选中 script 外链或在隐藏/模板容器内、外部文档和脚本安全策略等文档。
- JSON 块 96KB、最多 10,000 个节点、32 层嵌套、直接路径 16 步，严格 JSON 重复键拒绝、Thread 中断即取消。只读取普通已经收到的 HTML 文档，无跨站请求、浏览器、Cookie、账号存储、网页交互能力，不猜测 API。
- 静态 import/能力检查只是说明声明合法；合成数据提取可证明固定文法和安全失败路径。真实校验还要证明合法可见的实际画页读取完整、图片解码。涉及复杂运算、JS 状态、验证挑战、访问受限或无公开完整数据的真实站点仍不支持此模式。

完整 4.6 字面模式仍见 [literal-dom-4.6.md](literal-dom-4.6.md)。
