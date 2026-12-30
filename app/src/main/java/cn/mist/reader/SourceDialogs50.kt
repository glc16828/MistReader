package cn.mist.reader

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable

/** Compact dialogs live in the same modal host as the rest of the app:
 * one viewport, one back stack, bounded scrolling and the shared glass. */
@Composable
internal fun CenteredGlassDialog50(
    title:String,close:()->Unit,footer:@Composable (() -> Unit)?=null,
    showClose:Boolean=true,
    content:@Composable ColumnScope.()->Unit
){
    val actions: (@Composable ColumnScope.() -> Unit)? = if(footer==null)null else {{ footer() }}
    Panel(title,close,centered=true,footer=actions,showClose=showClose,
        closeDescription="关闭窗口",bodySpacing=9,body=content)
}
