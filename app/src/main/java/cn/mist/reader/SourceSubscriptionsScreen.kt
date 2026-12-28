package cn.mist.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.DateFormat
import java.util.Date

/** Embedded in the source import/management glass Panel. No third-party URL is shown in
 * notifications; the displayed domain is enough to identify a subscription at a glance. */
@Composable
fun SourceSubscriptionManagement(l: Library) {
    val allowed = l.ready && !l.importing && !l.sourcesSaving
    val subscriptions = l.subscriptions
    var confirmRemove by remember { mutableStateOf<String?>(null) }
    Text(
        "通过公开链接导入的合集会记住订阅地址。仅手动刷新规则，不自动校验。上游移除的图源会保留。",
        color = mute, fontSize = 13.sp, lineHeight = 20.sp,
    )
    if (subscriptions.isEmpty()) {
        Text("暂无图源订阅", color = mute, modifier = Modifier.padding(vertical = 22.dp))
        return
    }
    Column(Modifier.fillMaxWidth().heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
    subscriptions.forEachIndexed { index, item ->
        key(item.url) {
            val refreshing = l.subscriptionBusy == item.url
            Column(
                Modifier.fillMaxWidth().padding(vertical = 5.dp)
                    .clip(RoundedCornerShape(18.dp)).background(card.copy(.68f))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text("订阅 ${index + 1} · ${item.host}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val whenText = if(item.refreshedAt > 0L)
                    DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(item.refreshedAt))
                else "未刷新"
                Text("${item.received} 条 · $whenText", color = mute, fontSize = 12.sp)
                if(item.added>0 || item.updated>0 || item.disappeared>0 || item.skippedDeleted>0) {
                    Text("新增 ${item.added} · 更新 ${item.updated} · 缺少 ${item.disappeared}（保留）" +
                        if(item.skippedDeleted>0) " · 已删除 ${item.skippedDeleted}" else "",
                        color = mute, fontSize = 12.sp)
                }
                if(refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick={l.refreshSourceSubscription(item.url)}, enabled=allowed) {
                        Icon(Icons.Rounded.Refresh,null,Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("刷新")
                    }
                    TextButton(onClick={confirmRemove=item.url}, enabled=allowed) {
                        Icon(Icons.Rounded.DeleteOutline,null,Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text("移除订阅")
                    }
                }
                if(confirmRemove==item.url) {
                    Text("仅移除订阅链接，保留当前图源。",color=mute,fontSize=12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.End) {
                        TextButton(onClick={confirmRemove=null}) { Text("取消") }
                        TextButton(onClick={confirmRemove=null;l.removeSourceSubscription(item.url)},enabled=allowed) { Text("确认移除") }
                    }
                }
            }
        }
    }
    }
}
