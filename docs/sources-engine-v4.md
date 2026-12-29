# 雾漫 4.6 原生声明式公开数据扩展（MistSource v2 容器）

文件仍使用 `{"format":"mist-source","version":2,"rules":{...}}`，不改变旧源格式；新字段仅适用于 4.6 或更新版本。这里只示范合成数据和保留的 `.invalid` 域名。实际制源要核实普通公开页面或合法公开接口的结构、许可和 URL 形式；声明导入成功不表示实际阅读成功。

## 1. 纯数据映射、数量序列与固定模板

沿用 4.5 `@pipe:` 严格 JSON 管线（每条最多 4096 字符、12 步、4000 个结果、200 万累计字符和 16000 次运算）。新增：

- `object.fields` 仍接受静态选择器字符串。也可接受 `{"rule":"selector","capture":"固定 RE2/J 正则","group":1}`（仅一个明确捕获组）、`{"literal":"常量"}`、`{"variable":"已绑定变量名"}`，或 `{"when":{"rule":"selector","match":"equals","value":"公开值"},"then":"选择器或字段表达式","else":"选择器或字段表达式"}`。条件允许 nonEmpty、empty、equals、notEquals、contains，不执行脚本。条件嵌套最多两层。字段选择器 `@self` 是当前文本，`@raw` 是有界原始节点文本。
- `sequence`：输入必须是至多 12 个标量字段的公开映射对象。`countRule` 必须在当前对象中取到明确非负整数（最多 1000）；`start` 是确切已知起始编号（默认 1），也可声明 `startRule` 从当前对象获取非负整数，每个输出对象保留原字段并增加 `index`。零数量为空；缺少/超限数量不能生成猜测地址。
- `template`：`pattern` 使用 `{name}` 字段或 `{index:pad3}`（非负整数补零宽度 1–8）进行固定替换，`fields` 是至多 8 个明确字段表达式，缺失字段拒绝输出。不是 JavaScript 运行时，不猜测序列或 URL，不支持运算、代码、鉴权或签名。新生成的网络地址须为 HTTPS 或普通相对路径，不得带可识别的凭据、签名、片段或私网地址。

例：合成 HTML 中有公开说明的数量 `totalPages=3` 与已核实的公开路径前缀 `imgBaseUrl='https://cdn.fixture.invalid/pages'`，以及站点公开说明按三位编号生成 webp 文件。对应规则（按标准 JSON 字符串编码为图源字段）：

```json
{
 "select":"@css:script#public-data",
 "steps":[
   {"op":"scriptData"},
   {"op":"object","fields":{
      "count":{"rule":"@self","capture":"totalPages=([0-9]+)","group":1},
      "base":{"rule":"@self","capture":"imgBaseUrl='([^']+)'","group":1}
   }},
   {"op":"sequence","countRule":"$.count","start":1},
   {"op":"template","pattern":"{base}/{index:pad3}.webp","fields":{"base":"$.base","index":"$.index"}}
 ]
}
```

该规则仅提取已经公开的有界文本字段，根据明确数量和观察到的公开编号约定生成候选；不解析或执行其中的 JS。没有公开数量、模板、权限或完整画页结构，就不要使用序列。

## 2. 多阶段公开 HTTPS GET（仅普通公开只读链接）

可选字段 `ruleSearchRequestSteps`、`ruleChapterRequestSteps`、`ruleContentRequestSteps`，以及 `ruleFindRequestSteps`、`ruleRecommendRequestSteps` 等对应栏目系列。值为严格 JSON 数组（可直接写数组，或 JSON 字符串），1–3 步，每步只允许：

```json
[
 {"bind":{"series":"$.id"},"select":"$.publicDirectory"},
 {"select":"$.publicCatalog"}
]
```

先读取原来搜索/书目/章节/栏目普通公开入口；每一步从当前已获响应提取唯一可公开访问的链接。也可使用明确由响应公开字段构造、已核实的链接模板，例如 `https://fixture.invalid/catalog?id=@get:{series}`；不能填入猜测的接口、固定跳转序列或任意方法。可选 `bind` 每次最多 8 个选择器，贯穿此链及后续解析的变量合计最多 16 个，每个至多 512 字符，不能使用凭据字段。

所有步骤是同源 HTTPS GET；原始/最终地址以及每次重定向都执行普通公网、同源和凭据校验。访问限制、循环、空值、多链接、超时、取消或无效字段停止。不会转而猜请求或绕过登录/付费。搜索链仅支持 GET，不与旧搜索 POST/公开索引模式组合；目录链不与旧 `ruleChapterUrl` 同时使用。可继续使用明确合法的原生选择器与 `@pipe`，不能使用站点私有接口、外部脚本、授权码、动态签名或 Cookie。

## 3. 从公开响应读取结构化分页

可选字段 `ruleSearchPaging`、`ruleChapterPaging`、`ruleContentPaging`，或对应栏目 `ruleFindPaging` / `ruleRecommendPaging` 等。值为严格 JSON 对象（可直接写对象，或 JSON 字符串），和同阶段旧 `NextUrl` 规则互斥。

**明确页码与总页数**：

```json
{"mode":"page","parameter":"page","currentRule":"$.pageInfo.page","totalRule":"$.pageInfo.totalPages"}
```

普通公开首请求真实 URL 要包含已声明页码参数，例如 `https://fixture.invalid/catalog?series=5&page=1`；响应明确给出当前页和总页数。仅替换该查询参数为下一页，保持其余路径、参数与同源规则，不推断站点接口。可选 `first` 为 0 或 1（默认 1），总页数是实际页数。当前页字段和实际 URL 数值必须一致，缺失或冲突时报错。

**明确下个普通公开游标/偏移值**：

```json
{"mode":"cursor","parameter":"cursor","nextRule":"$.nextCursor","hasMoreRule":"$.hasMore"}
```

游标由公共响应明确返回，以普通有限字符/明确偏移值为范围（最多 96 字符）。可选 hasMoreRule 返回 true/false 或 1/0，明确结束即可停止。若服务器声称还有数据却不给下一游标，返回诊断错误。不能用游标传递访问令牌、签名、授权信息或猜测下一偏移。支持有限普通页码/游标查询字段。

搜索与推荐最多按请求重放 10 页，目录和画页结构化分页最多 24 页、累积 4000 个结果及 55 秒边界检查，遇到重复地址、跨源、非 HTTPS、权限限制或明确异常停止。目录/画页超出边界会报告未完整，不把半截结果冒充完整章节；源需提供更合适的真实公开分页方式。

## 4. 验证

`NativeEngine46Test` 使用完全合成的公开结构，覆盖数量与模板、条件对象、分页、同源链接与变量、非法声明、凭据、循环、付费限制及原生导入导出。样本通过不意味着任意真实站点可读。任何需要官方登录、付费、访问令牌、签名、受保护素材解码的内容须正常授权，并在制源诊断中区分。
