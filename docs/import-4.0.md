> **4.4 更新：** 本文为旧版本格式说明。专用插件已退役；现版仅支持原生声明式规则以及安全转换后的外部规则，静态通过不代表实际可读。

# 4.0 图源导入与兼容性

导入在本机进行格式识别、字段映射、规则能力校验和去重，不联网逐个检验源。只保存至少有一个合法的搜索或发现目录能力的来源。预览区显示总数、新增、重复、完整原生规则、仅目录/搜索和不兼容跳过数，并显示跳过的条目名称/原因。名称及原规则字段来自用户输入，不能证明网站在线或资源有授权。历史导入记录不因升级被删除；订阅刷新即使上游条目无法转换亦保留旧记录，完全不兼容的订阅刷新不提交。

| 格式 | 支持范围 | 不支持 |
| --- | --- | --- |
| 雾漫 / 异次元明文 | 原生字段及已明示的 sourceName/sourceUrl 等别名；JSON 对象、数组及旧版受支持压缩格式 | 专用编码、图片解码器、任意代码/动态签名；不可只凭地址或图源名称推出规则 |
| 阅读 Android JSON | 明确书源类型为漫画/图片（bookSourceType=2），映射 ruleSearch、ruleBookInfo、ruleToc、ruleContent、ruleExplore 中的常用结构化字段；简单 CSS、XPath、JSONPath；目录和画页下一页规则 | 阅读 3.x 所有 JS/Java 接口、复杂动态规则、URL 对象选项、登录、专用图片解码器；其他类型图源 |
| 益达 .yds | 显式漫画类型、JSON 规则对象中已经提供雾漫声明式字段且带 host/name 的可移植子集；配置内的 $keyWord / $pageIndex 替换为原生查询变量 | 常规益达 JavaScript 规则、Cookie/crypto 工具、视频/小说等，不会自动执行 .yds 文件，不会自动跟随配置中的外链；没有声明式字段的源需人工移植 |
| 雾漫插件 | 版本化 mistplugin 声明式清单，须通过插件清单校验 | 未知 API 版本或格式、未声明能力；插件文件不能任意调用系统接口 |

阅读字段依据 Android JSON 书源结构（[Legado Android 源码](https://github.com/gedoor/legado)）；益达模板占位符与请求约定参考 [益达规则文档](https://github.com/CJ-Hot/YiDa/blob/main/%E7%9B%8A%E8%BE%BE%E6%96%87%E6%A1%A31.3.6.md)。该文档描述大量脚本工具接口，不代表存在能自动移植全部规则的通用声明式标准。4.0 的益达子集实质是开发者先将选择器写成雾漫字段后可导入的轻量 JSON 容器，不能宣传为兼容任意原生益达 .yds。

示例仅采用保留的 `.invalid` 域名：

```json
{
  "bookSourceName":"本地样例",
  "bookSourceUrl":"https://sample.invalid",
  "bookSourceType":2,
  "searchUrl":"/search?q={{key}}&p={{page}}",
  "ruleSearch":{"bookList":"$.books","name":"$.name","bookUrl":"$.url","coverUrl":"$.cover"},
  "ruleToc":{"chapterList":"$.chapters","chapterName":"$.name","chapterUrl":"$.url"},
  "ruleContent":{"content":"$.pages[*]"},
  "exploreUrl":"推荐::/featured",
  "ruleExplore":{"bookList":"$.books","name":"$.name","bookUrl":"$.url"}
}
```

同一语法的真实网站是否可用，需要用户手动校验。本次兼容测试为合成数据；未测试真实第三方合集、未知编码或付费/登录内容。
