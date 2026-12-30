package cn.mist.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

/** The surrounding compact dialog provides bounded internal scrolling. */
@Composable
fun SourceSubscriptionManagement(l:Library){
    val allowed=l.ready&&!l.importing&&!l.sourcesSaving
    val subscriptions=l.subscriptions
    val ctx=LocalContext.current
    if(subscriptions.isEmpty()){
        Text("暂无图源订阅",color=mute,modifier=Modifier.padding(vertical=8.dp))
        Text("通过公网合集链接导入可创建订阅。",color=mute,fontSize=12.sp)
        return
    }
    subscriptions.forEachIndexed{index,item->
        key(item.url){
            var menu by remember{mutableStateOf(false)}
            var confirmRemove by remember{mutableStateOf(false)}
            val refreshing=l.subscriptionBusy==item.url
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(card.copy(.68f))
                .padding(start=12.dp,end=5.dp,top=7.dp,bottom=7.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Text("订阅 ${index+1} · ${item.host}",fontSize=14.sp,fontWeight=FontWeight.Medium,maxLines=1,
                            overflow=TextOverflow.Ellipsis)
                        val whenText=if(item.refreshedAt>0L)DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
                            .format(Date(item.refreshedAt)) else "未刷新"
                        Text("${item.received} 条 · $whenText",color=mute,fontSize=11.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                    Box{
                        Tool(Icons.Rounded.MoreHoriz,"订阅更多"){menu=true}
                        // Native popup belongs to the focused dialog window, not the root
                        // backdrop overlay (whose coordinates are in another window).
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                            DropdownMenuItem(text={Text("刷新订阅")},enabled=allowed,onClick={menu=false;l.refreshSourceSubscription(item.url)})
                            DropdownMenuItem(text={Text("复制链接")},onClick={
                                menu=false
                                val clipboard=ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("图源订阅",item.url))
                                l.notify("订阅链接已复制")
                            })
                            DropdownMenuItem(text={Text("取消订阅",color=MaterialTheme.colorScheme.error)},enabled=allowed,
                                onClick={menu=false;confirmRemove=true})
                        }
                    }
                }
                if(refreshing)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                if(confirmRemove){
                    Text("仅取消订阅，已导入图源保留。",color=mute,fontSize=12.sp)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                        TextButton(onClick={confirmRemove=false}){Text("返回")}
                        TextButton(onClick={confirmRemove=false;l.removeSourceSubscription(item.url)},enabled=allowed){Text("确认取消")}
                    }
                }
            }
        }
    }
}
