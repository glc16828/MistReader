package cn.mist.reader

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.SSLException

internal fun normalizeIndexText(text:String):String =
    Normalizer.normalize(text.take(1024), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

/** Diagnostic events exist only for an active debugger. Never record URLs, body snippets,
 * request headers, query keywords, hostnames, credentials or raw exception messages. */
internal object SourceNetworkTrace {
    private val sink=ThreadLocal<((String)->Unit)?>()
    fun <T> track(observer:((String)->Unit)?,operation:()->T):T {
        val previous=sink.get()
        if(observer==null)sink.remove()else sink.set(observer)
        return try{operation()}finally{
            if(previous==null)sink.remove()else sink.set(previous)
        }
    }

    fun http(code:Int,declaredType:String?,redirected:Boolean) {
        val type=declaredType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        val kind=when {
            type=="text/html" || type=="application/xhtml+xml" -> "HTML"
            type=="application/json" || type.endsWith("+json") -> "JSON"
            type.startsWith("image/") -> "图片"
            type.startsWith("text/") -> "文本"
            else -> "其他"
        }
        sink.get()?.invoke("HTTP $code · $kind"+ (if(redirected) " · 已重定向" else ""))
    }
    fun failure(e:IOException) {
        val category=when(e){
            is UnknownHostException->"DNS 或公网地址校验失败"
            is SSLException->"TLS/证书失败"
            is SocketTimeoutException->"超时"
            is ConnectException->"连接失败"
            else->"网络传输失败"
        }
        sink.get()?.invoke(category)
    }
    fun body(bytes:Int,json:Boolean){sink.get()?.invoke("响应 ${bytes} B · 解析为 "+ (if(json) "JSON" else "HTML"))}
    fun selection(matched:Int,valid:Int,returned:Int) {
        sink.get()?.invoke("选择器匹配 $matched 项 · 有效 $valid 项 · 返回 $returned 项")
    }
}
