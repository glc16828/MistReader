package cn.mist.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

/** Explicit, local preview; neither values nor expression are saved to provider metadata. */
@Composable
internal fun SourceScriptPreview() {
    var expanded by remember { mutableStateOf(false) }
    TextButton(onClick={expanded=!expanded}) { Text(if(expanded)"收起 JSON 转换实验" else "JSON 转换实验（可选）") }
    if(!expanded) return
    val scope=rememberCoroutineScope()
    val ctx=LocalContext.current
    var expression by remember { mutableStateOf("input.items.filter(x => x.enabled).map(x => x.title)") }
    var input by remember { mutableStateOf("""{"items":[{"title":"样本 A","enabled":true},{"title":"样本 B","enabled":false}]}""") }
    var result by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("仅用于手动试验自编表达式和示例 JSON。不联网、不保存，不支持任意 JS、账号或第三方源脚本。请勿输入任何个人数据。",fontSize=12.sp)
        OutlinedTextField(value=expression,onValueChange={expression=it.take(SourceScriptTransform.MAX_EXPRESSION);result=""},label={Text("只读 JSON 表达式")},modifier=Modifier.fillMaxWidth(),enabled=!busy,maxLines=4)
        OutlinedTextField(value=input,onValueChange={input=it.take(SourceScriptTransform.MAX_JSON);result=""},label={Text("示例 JSON")},modifier=Modifier.fillMaxWidth(),enabled=!busy,maxLines=6)
        Button(enabled=!busy && expression.isNotBlank() && input.isNotBlank(),modifier=Modifier.fillMaxWidth(),onClick={
            val approvedExpression=expression
            val approvedInput=input
            busy=true
            result=""
            scope.launch {
                try { result=SourceScriptSandbox.evaluate(ctx,approvedExpression,approvedInput,approved=true) }
                catch(_:TimeoutCancellationException){ result="转换超时，已解除隔离进程绑定" }
                catch(e:CancellationException){throw e}
                catch(e:Exception){result=e.message ?: "转换失败"}
                finally{busy=false}
            }
        }){Text(if(busy)"转换中…" else "同意并运行本次转换")}
        if(result.isNotEmpty()) Text(result.take(4096),fontSize=12.sp)
    }
}
