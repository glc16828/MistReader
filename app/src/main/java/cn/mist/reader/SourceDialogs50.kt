package cn.mist.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Compact centered dialog. A platform dialog deliberately captures focus and
 * keyboard/back navigation without a draggable bottom-sheet gesture. */
@Composable
internal fun CenteredGlassDialog50(
    title:String,close:()->Unit,footer:@Composable (() -> Unit)?=null,
    content:@Composable ColumnScope.()->Unit
){
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)){
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(horizontal=24.dp).imePadding(),
            contentAlignment=Alignment.Center
        ){
            val bodyHeight=(maxHeight*.58f).coerceIn(80.dp,480.dp)
            Surface(
                Modifier.widthIn(max=440.dp).fillMaxWidth(),
                shape=RoundedCornerShape(26.dp),
                color=MaterialTheme.colorScheme.surface.copy(alpha=.96f),
                tonalElevation=2.dp,shadowElevation=12.dp
            ){
                Column(Modifier.padding(horizontal=18.dp,vertical=16.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(title,fontSize=18.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                        Tool(Icons.Rounded.Close,"关闭窗口"){close()}
                    }
                    Column(Modifier.fillMaxWidth().heightIn(max=bodyHeight).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(9.dp),content=content)
                    footer?.invoke()
                }
            }
        }
    }
}
