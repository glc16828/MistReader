# 4.6 公开字面 DOM 投影（非浏览器渲染）

4.5 曾在不具有应用网络和存储权限的 Android 隔离 UID 中尝试 WebView。Android 14 设备测试未能实际完成渲染，4.5 因此移除了该实验功能。4.6 不降低隔离要求，不启用通用 WebView、脚本引擎、JS Bridge 或网页自动登录。`rulePageRender=dom` 仍明确不支持。

4.6 新增可选 `rulePageRender=literalDom`，用于极窄范围内的公开、自包含章节：普通站点返回的 HTML 中已有完整图片地址字面量，只借助简单内联 DOM 添加语句显示它们。原生解析器只识别该封闭字面结构，用 Jsoup 构造普通 HTML 节点，**不运行网页脚本**，不请求额外资源、不继承 Cookie/账号/存储，也不猜测地址。仅在用户导入并启用明确声明此模式的原生源时，既有受控 HTTP 客户端读取普通章节；投影步骤本身无任何网络调用。它不能代替真实浏览器动态渲染，不能适配依赖循环、计算、外部脚本、网页交互或授权状态的页面。

合成原生源片段（实际网站需已确认正常授权、结构和完整阅读，不能直接套用示例）：

```json
{
  "bookSourceName": "字面 DOM 合成测试",
  "bookSourceUrl": "https://fixture.invalid",
  "rulePageRender": "literalDom",
  "ruleBookContent": "@css:#pages img[src]@src"
}
```

仅接受下列精确语法为整个非空内联脚本的内容（允许正常 ASCII 空白、单双引号；每句必须有分号，字面字符串不接受转义、模板、换行、拼接或变量计算）：

```html
<div id="pages"></div>
<script>
 const a = document.createElement('img');
 a.src = '/example-one.webp';
 a.className = 'page';
 document.getElementById('pages').appendChild(a);
 let b = document.createElement("img");
 b.setAttribute("src", "/example-two.jpg");
 document.getElementById("pages").appendChild(b);
</script>
```

- 仅支持声明单独图片（const、let、var）、固定属性值（src、alt、title、className 及通过 setAttribute 赋值的 class、width、height）、将图片添加到此前已存在的唯一空可见容器（div/section/article/main/figure）。图片必须声明完整、仅追加一次；不能替换现有内容。扫描整个脚本，不从复杂代码或条件分支中选择有利片段。所有声明都需成功，不提供局部成功回退。
- 章节和每个生成图片引用均须是同源公网 HTTPS，图片为明确的普通图片扩展名，无账户、签名等地址参数。这里约束的是投影输出的引用地址与章节请求；后续通用图片加载仍使用雾漫既有的公网、凭据及重定向校验，不额外承诺图片传输始终同源。仅单个直接章节；不能组合中间画页、画页后续请求或分页。普通 HTML 响应须没有脚本安全策略、认证挑战或附件提示，避免把不应按普通页面处理的响应视为可见内容。
- 拒绝依赖外部脚本、事件、表单、样式、iframe 等文档，包括当前无法确认浏览器真实可见性的页面；不从隐藏容器或试读/权限/验证码/禁止下载提示提取。投影返回前移除全部 script 与隐式模板内容。画页选择器的输出必须与投影生成的图片按 DOM 顺序完全一致，不允许漏页、替换或猜测。
- 输入最多 160 KB、8000 个节点、96 层嵌套、8 个脚本（单个 24 KB），最多 384 句、96 张图；支持线程取消。没有通用代码执行、循环、URL 推导、DOM 事件或任意网页访问能力。

当前用户看到的是明确的“公开字面 DOM”失败原因或原生画页候选，**不是**整章/整站可用保证。导入静态成功也不代表该站满足上述文法。

## 架构边界

[Chromium WebView architecture](https://chromium.googlesource.com/chromium/src/+/main/android_webview/docs/architecture.md) 说明浏览器端代码在宿主应用的上下文及权限下运行。
[Android service](https://developer.android.com/guide/topics/manifest/service-element) 和 [Application Sandbox](https://source.android.com/docs/security/app-sandbox) 说明隔离进程与应用 UID 权限边界。
[WebView data directory suffix](https://developer.android.com/reference/android/webkit/WebView#setDataDirectorySuffix(java.lang.String)) 仅分离数据目录，不提供另一个应用 UID。无法把 4.5 隔离实验换成普通同 UID 子进程再声称保有无网络/私有文件权限的 OS 边界。独立无 INTERNET 权限的另一 APK/UID 可能有独立可写 WebView 数据目录，但需要额外安装流程、签名 IPC 与独立设备安全/完整性测试，未纳入本次单 APK 发布。

## 验证

JVM 及 Android 设备合成测试使用相同原生导入器、能力判定及 Network.pages 实际调用的画页选择函数；不访问真实站点、不响应服务端授权、不下载真实作品，不跳过测试。测试包括正向字面节点投影、未知语句、外部/隐藏依赖、限制提示、跨域/带参数/非图片地址、遗漏画页和资源预算；Android 用例对真实设备运行的结论以 CI 结果为准。
