package cn.mist.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonElement
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal const val ReaderBottomInfoKey501="readerShowBottomInfo"
private const val LegacyTime="readerShowTime"
private const val LegacyPage="readerShowPageNumber"

internal fun readerBottomInfoPreference501(prefs:SharedPreferences):Boolean =
    if(prefs.contains(ReaderBottomInfoKey501))
        runCatching{prefs.getBoolean(ReaderBottomInfoKey501,false)}.getOrDefault(false)
    else listOf(LegacyTime,LegacyPage).any{runCatching{prefs.getBoolean(it,false)}.getOrDefault(false)}

internal fun migrateReaderBottomInfo501(prefs:SharedPreferences){
    if(prefs.contains(LegacyTime)||prefs.contains(LegacyPage))
        prefs.edit().putBoolean(ReaderBottomInfoKey501,readerBottomInfoPreference501(prefs))
            .remove(LegacyTime).remove(LegacyPage).apply()
}

/** Canonical preference wins (even false); old independent flags are read-only aliases.
 * Missing all three fields means the backup has no opinion, not "reset current". */
internal fun normalizeReaderBottomInfoBackup501(values:Map<String,JsonElement>):Map<String,JsonElement>{
    fun bool(key:String):Boolean?=values[key]?.takeIf{it.isJsonPrimitive&&it.asJsonPrimitive.isBoolean}?.asBoolean
    val canonical=bool(ReaderBottomInfoKey501)
    val time=bool(LegacyTime)
    val page=bool(LegacyPage)
    val merged=canonical?:if(time!=null||page!=null)time==true||page==true else null
    return (values-LegacyTime-LegacyPage-ReaderBottomInfoKey501)+
        if(merged==null)emptyMap() else mapOf(ReaderBottomInfoKey501 to JsonPrimitive(merged))
}

internal data class FooterTone501(val darkInk:Boolean,val tinyBackdrop:Boolean=false)

/** Median chooses the foreground; the low/high tails catch fine mixed artwork.
 * Keep the previous color in a small dead band to avoid flashes between pages. */
internal fun footerTone501(values:List<Float>,previous:Boolean):FooterTone501{
    val sorted=values.filter{it.isFinite()}.sorted()
    if(sorted.isEmpty())return FooterTone501(previous)
    val median=sorted[sorted.lastIndex/2]
    val dark=when{
        median>=.25f->true
        median<=.12f->false
        else->previous
    }
    val low=sorted[(sorted.lastIndex*.15f).toInt()]
    val high=sorted[(sorted.lastIndex*.85f).toInt()]
    return FooterTone501(dark,if(dark)low<.12f else high>.25f)
}

private fun luminance501(pixel:Int):Float{
    fun channel(v:Int):Double=(v/255.0).let{if(it<=.04045)it/12.92 else Math.pow((it+.055)/1.055,2.4)}
    return (.2126*channel((pixel shr 16)and 255)+.7152*channel((pixel shr 8)and 255)+.0722*channel(pixel and 255)).toFloat()
}

/** Only a 96×12 downsample of the bottom display region is requested, after
 * scrolling settles. Neither the image nor the sample is persisted or uploaded. */
private suspend fun sampleFooter501(window:Window,rect:Rect,previous:List<FooterTone501>):List<FooterTone501>?=
    withTimeoutOrNull(900L){
        suspendCancellableCoroutine{continuation->
            val bitmap=Bitmap.createBitmap(96,12,Bitmap.Config.ARGB_8888)
            try{
                PixelCopy.request(window,rect,bitmap,{result->
                    try{
                        if(continuation.isActive){
                            val sampled=if(result==PixelCopy.SUCCESS){
                                val pixels=IntArray(96*12)
                                bitmap.getPixels(pixels,0,96,0,0,96,12)
                                // Sample the actual left/center/right text neighborhoods,
                                // not the entire frame or the current cover color.
                                listOf(0..21,34..61,72..95).mapIndexed{index,columns->
                                    val values=buildList{
                                        for(y in 0..11)for(x in columns)add(luminance501(pixels[y*96+x]))
                                    }
                                    footerTone501(values,previous[index].darkInk)
                                }
                            }else null
                            continuation.resume(sampled)
                        }
                    }finally{bitmap.recycle()}
                },Handler(Looper.getMainLooper()))
            }catch(_:Exception){
                bitmap.recycle()
                if(continuation.isActive)continuation.resume(null)
            }
        }
    }

private fun batteryPercent501(intent:Intent?):Int?{
    val level=intent?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1)?:-1
    val scale=intent?.getIntExtra(BatteryManager.EXTRA_SCALE,-1)?:-1
    if(level<0||scale<=0||level>scale)return null
    return (level*100.0/scale).roundToInt().coerceIn(0,100)
}

@Composable private fun rememberFooterBattery501(context:Context,foreground:Boolean):Int?{
    var percent by remember{mutableStateOf<Int?>(null)}
    DisposableEffect(context,foreground){
        val filter=IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context,intent:Intent){percent=batteryPercent501(intent)}
        }
        val registered=if(foreground)runCatching{
            percent=batteryPercent501(context.registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED))
            true
        }.getOrDefault(false)else false
        onDispose{if(registered)runCatching{context.unregisterReceiver(receiver)}}
    }
    return percent
}

private val FooterWhite=Color(0xfff8f8f8)
private val FooterBlack=Color(0xff171717)
private fun footerInk(tone:FooterTone501)=if(tone.darkInk)FooterBlack else FooterWhite
private fun footerStyle501(tone:FooterTone501)=TextStyle(
    color=footerInk(tone),fontSize=11.sp,fontWeight=FontWeight.Medium,
    shadow=Shadow(if(tone.darkInk)Color.White.copy(.85f)else Color.Black.copy(.85f),Offset.Zero,2f)
)
private fun footerChip501(tone:FooterTone501):Modifier=
    Modifier.then(if(tone.tinyBackdrop)Modifier.background(
        if(tone.darkInk)Color.White.copy(.34f) else Color.Black.copy(.34f),RoundedCornerShape(3.dp))
    else Modifier).padding(horizontal=2.dp,vertical=1.dp)

@Composable private fun FooterBatteryIcon501(percent:Int?,color:Color){
    Canvas(Modifier.size(15.dp,9.dp)){
        val outline=1.dp.toPx()
        val corner=CornerRadius(2.dp.toPx())
        val bodyWidth=size.width-2.4.dp.toPx()
        drawRoundRect(color,Offset(outline/2,outline/2),
            Size(bodyWidth-outline,size.height-outline),corner,style=Stroke(outline))
        drawRoundRect(color,Offset(bodyWidth+0.4.dp.toPx(),size.height*.32f),
            Size(1.6.dp.toPx(),size.height*.36f),CornerRadius(.5.dp.toPx()))
        val innerWidth=(bodyWidth-4*outline)*(percent?:0).coerceIn(0,100)/100f
        if(innerWidth>0)drawRoundRect(color,Offset(2*outline,2*outline),
            Size(innerWidth,size.height-4*outline),CornerRadius(outline))
    }
}

@Composable internal fun ReaderBottomInfo501(
    l:Library,foreground:Boolean,scrolling:Boolean,page:Int,total:Int,paletteDark:Boolean,
    contentRevision:Any,modifier:Modifier=Modifier
){
    var clock by remember{mutableStateOf("")}
    LaunchedEffect(foreground){
        if(foreground)while(isActive){
            val now=System.currentTimeMillis()
            clock=android.text.format.DateFormat.getTimeFormat(l.host).format(java.util.Date(now))
            delay((60_000L-now%60_000L).coerceAtLeast(1L))
        }
    }
    val battery=rememberFooterBattery501(l.host,foreground)
    var bounds by remember{mutableStateOf<Rect?>(null)}
    var tones by remember{mutableStateOf(List(3){FooterTone501(paletteDark)})}
    LaunchedEffect(bounds,scrolling,foreground,contentRevision){
        val area=bounds?:return@LaunchedEffect
        if(!foreground||scrolling)return@LaunchedEffect
        // No frame sampling, especially no pixel reads as the user scrolls.
        delay(450)
        sampleFooter501(l.host.window,area,tones)?.let{tones=it}
    }
    Row(modifier.fillMaxWidth().padding(horizontal=4.dp)
        .onGloballyPositioned{coords->
            val r=coords.boundsInWindow()
            if(r.width>1&&r.height>1){
                val next=Rect(floor(r.left).toInt().coerceAtLeast(0),floor(r.top).toInt().coerceAtLeast(0),
                    ceil(r.right).toInt(),ceil(r.bottom).toInt())
                if(!next.isEmpty&&bounds!=next)bounds=next
            }
        }.testTag("reader-bottom-info"),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.weight(1f),contentAlignment=Alignment.CenterStart){
            if(clock.isNotEmpty())Text(clock,style=footerStyle501(tones[0]),
                maxLines=1,overflow=TextOverflow.Clip,modifier=footerChip501(tones[0]).testTag("reader-quiet-time"))
        }
        Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
            Text("${page.coerceIn(1,total.coerceAtLeast(1))}/${total.coerceAtLeast(1)}",style=footerStyle501(tones[1]),
                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=footerChip501(tones[1]).testTag("reader-quiet-page"))
        }
        Box(Modifier.weight(1f),contentAlignment=Alignment.CenterEnd){
            Row(footerChip501(tones[2]).testTag("reader-quiet-battery")
                .semantics{contentDescription=battery?.let{"电量 $it%"}?:"电量未知"},
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(3.dp)){
                FooterBatteryIcon501(battery,footerInk(tones[2]))
                Text(battery?.let{"$it%"}?:"--%",style=footerStyle501(tones[2]),maxLines=1)
            }
        }
    }
}
