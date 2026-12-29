package cn.mist.reader

import android.Manifest
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.JsPromptResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

private object DomProtocol {
    const val REQUEST = 1
    const val RESPONSE = 2
    const val CANCEL = 3
}

/** Bind the offline renderer only when a source explicitly declares the render mode.
 * The caller already fetched public HTML through the guarded native HTTP client.
 * No sensitive URL, credentials, or storage data is sent to the isolated worker. */
internal object DynamicWebRenderer {
    private val gate = ReentrantLock()
    private const val TIMEOUT = 9_000L

    fun initialize(context: Context) {
        val app = context.applicationContext
        DynamicPageRenderer.install { html, _ -> render(app, html) }
    }

    internal fun render(app: Context, raw: String): String {
        if (Looper.myLooper() == Looper.getMainLooper()) throw IOException("网页渲染不能阻塞界面线程")
        if (!gate.tryLock(250, TimeUnit.MILLISECONDS)) throw IOException("离线网页渲染繁忙，请重试")
        val done = CountDownLatch(1)
        val outcome = AtomicReference<Result<String>?>(null)
        val remote = AtomicReference<Messenger?>(null)
        var bound = false
        fun finish(result: Result<String>) {
            if (outcome.compareAndSet(null, result)) done.countDown()
        }
        val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == DomProtocol.RESPONSE) {
                val value = message.data.getString("html")
                val code = message.data.getString("code")
                if (value != null && value.toByteArray(Charsets.UTF_8).size <= DynamicPageRenderer.LIMIT)
                    finish(Result.success(value))
                else finish(Result.failure(IOException(when (code) {
                    "unavailable" -> "系统隔离 WebView 不可用，未执行网页脚本"
                    "timeout" -> "离线网页渲染超时"
                    "limit" -> "网页渲染结果超限"
                    else -> "离线网页渲染失败"
                })))
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (outcome.get() != null) return
                val messenger = Messenger(binder)
                remote.set(messenger)
                try {
                    messenger.send(Message.obtain(null, DomProtocol.REQUEST).apply {
                        replyTo = reply
                        data = Bundle().apply { putString("html", raw) }
                    })
                } catch (_: Exception) {
                    finish(Result.failure(IOException("系统隔离 WebView 不可用")))
                }
            }
            override fun onServiceDisconnected(name: ComponentName) = unavailable()
            override fun onBindingDied(name: ComponentName) = unavailable()
            override fun onNullBinding(name: ComponentName) = unavailable()
            private fun unavailable() = finish(Result.failure(IOException("系统隔离 WebView 不可用，未回退到联网浏览器")))
        }
        try {
            bound = app.bindService(Intent(app, NativeDomRenderService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) throw IOException("无法启动离线网页渲染")
            if (!done.await(TIMEOUT, TimeUnit.MILLISECONDS)) throw IOException("离线网页渲染超时")
            return outcome.get()?.getOrThrow() ?: throw IOException("离线网页渲染失败")
        } finally {
            // No callback may publish a stale result after timeout/interruption.
            finish(Result.failure(IOException("已取消网页渲染")))
            try { remote.get()?.send(Message.obtain(null, DomProtocol.CANCEL)) } catch (_: Exception) {}
            if (bound) try { app.unbindService(connection) } catch (_: Exception) {}
            gate.unlock()
        }
    }
}

/**
 * The renderer runs under a distinct OS-isolated UID; no application INTERNET
 * permission or private storage access. This can be unsupported on some
 * Android WebView implementations, and must fail closed in that case.
 */
class NativeDomRenderService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var view: WebView? = null
    private var reply: Messenger? = null
    @Volatile private var active = false
    private var watchdog: Thread? = null
    private var profileInitialized = false
    private var snapshotStarted = false
    private val timeout = Runnable { complete(null, "timeout") }
    private lateinit var protocol: Messenger

    override fun onCreate() {
        super.onCreate()
        protocol = Messenger(Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                DomProtocol.REQUEST -> {
                    if (active) response(message.replyTo, null, "unavailable")
                    else begin(message.replyTo, message.data.getString("html"))
                }
                DomProtocol.CANCEL -> complete(null, "timeout")
            }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = protocol.binder

    private fun begin(target: Messenger?, raw: String?) {
        if (target == null) return
        // Never initialize a WebView able to route ordinary network requests under
        // the main application's Internet permission.
        if (checkSelfPermission(Manifest.permission.INTERNET) != PackageManager.PERMISSION_DENIED || raw == null) {
            response(target, null, "unavailable")
            return
        }
        active = true
        snapshotStarted = false
        reply = target
        handler.postDelayed(timeout, 7_000L)
        // Separate watchdog also covers a platform WebView constructor or
        // callback blocked on the isolated service thread itself.
        watchdog = Thread({
            try {
                Thread.sleep(8_000L)
                if (active) Process.killProcess(Process.myPid())
            } catch (_: InterruptedException) {}
        }, "mist-dom-watchdog").apply { isDaemon = true; start() }
        try {
            DynamicPageRenderer.checkInput(raw, DynamicPageRenderer.SYNTHETIC_ORIGIN)
            val html = DynamicPageRenderer.offlineDocument(raw)
            if (!profileInitialized) {
                WebView.setDataDirectorySuffix("mist_dom_isolated")
                profileInitialized = true
            }
            // WebView may reject an isolated UID due to its required private data
            // directory. Reject rather than starting a privileged WebView.
            val browser = WebView(this)
            view = browser
            val settings = browser.settings
            settings.javaScriptEnabled = true
            settings.blockNetworkLoads = true
            settings.blockNetworkImage = true
            settings.loadsImagesAutomatically = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.domStorageEnabled = false
            @Suppress("DEPRECATION")
            settings.databaseEnabled = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.setGeolocationEnabled(false)
            // Only run when network blocking is actually active.
            if (!settings.blockNetworkLoads) throw IOException("network policy unavailable")
            val cookies = CookieManager.getInstance()
            cookies.setAcceptCookie(false)
            cookies.setAcceptThirdPartyCookies(browser, false)
            val workers = ServiceWorkerController.getInstance().serviceWorkerWebSettings
            workers.blockNetworkLoads = true
            workers.allowContentAccess = false
            workers.allowFileAccess = false
            browser.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    request.deny()
                }
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.cancel()
                    return true
                }
                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.cancel()
                    return true
                }
                override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?): Boolean {
                    result?.cancel()
                    return true
                }
            }
            browser.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                    WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) complete(null, "unavailable")
                }
                override fun onPageFinished(view: WebView, url: String) {
                    if (active && this@NativeDomRenderService.view === view && !snapshotStarted) {
                        snapshotStarted = true
                        // A fixed short delay after ordinary load. Long-running
                        // asynchronous network-dependent sites are not supported.
                        handler.postDelayed({ snapshot(view) }, 500L)
                    }
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    complete(null, "unavailable")
                    return true
                }
            }
            browser.loadDataWithBaseURL(DynamicPageRenderer.SYNTHETIC_ORIGIN, html, "text/html", "UTF-8", null)
        } catch (_: Throwable) {
            complete(null, "unavailable")
        }
    }

    private fun snapshot(browser: WebView) {
        if (!active || browser !== view) return
        try {
            // No rule-supplied JS enters this function. Copy limited rendered DOM;
            // do not read window properties, hidden state, JS source, cookies etc.
            browser.evaluateJavascript(VISIBLE_DOM_ONLY) { result ->
                if (!active || browser !== view) return@evaluateJavascript
                val html = runCatching {
                    if (result.length > DynamicPageRenderer.LIMIT * 6) null else
                        JsonParser.parseString(result).takeIf {
                            it.isJsonPrimitive && it.asJsonPrimitive.isString
                        }?.asString
                }.getOrNull()
                if (html == null || html.toByteArray(Charsets.UTF_8).size > DynamicPageRenderer.LIMIT)
                    complete(null, "limit")
                else complete(html, null)
            }
        } catch (_: Throwable) {
            complete(null, "unavailable")
        }
    }

    private fun complete(html: String?, error: String?) {
        if (!active) return
        active = false
        watchdog?.interrupt()
        watchdog = null
        handler.removeCallbacksAndMessages(null)
        val browser = view
        view = null
        try { browser?.stopLoading() } catch (_: Throwable) {}
        try { browser?.destroy() } catch (_: Throwable) {}
        val target = reply
        reply = null
        response(target, html, error)
    }

    private fun response(target: Messenger?, html: String?, error: String?) {
        if (target == null) return
        try {
            target.send(Message.obtain(null, DomProtocol.RESPONSE).apply {
                data = Bundle().apply {
                    if (html != null) putString("html", html)
                    if (error != null) putString("code", error)
                }
            })
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        complete(null, "timeout")
        super.onDestroy()
    }

    companion object {
        // Trusted fixed snapshot operation applied to rendered DOM only.
        // Removing hidden nodes before serialization avoids passing webpage
        // hidden state (including script text, form tokens) to the source engine.
        private const val VISIBLE_DOM_ONLY = """(function(){
          var body=document.body;
          if(!body || body.querySelectorAll('*').length>8000)return null;
          var snapshotDoc=document.implementation.createHTMLDocument("");
          var skip={SCRIPT:1,STYLE:1,META:1,LINK:1,BASE:1,IFRAME:1,FRAME:1,OBJECT:1,EMBED:1,TEMPLATE:1,NOSCRIPT:1,INPUT:1,TEXTAREA:1};
          var keep=['id','class','title','alt','role','src','href','width','height'];
          function copy(node,depth) {
            if(depth>96)return null;
            if(node.nodeType===3)return snapshotDoc.createTextNode(node.nodeValue);
            if(node.nodeType!==1||skip[node.tagName]||node.hidden||node.getAttribute('aria-hidden')==='true')return null;
            var style=getComputedStyle(node);
            if(style.display==='none'||style.visibility==='hidden'||style.visibility==='collapse'||style.opacity==='0')return null;
            var out=snapshotDoc.createElement(node.tagName);
            for(var i=0;i<keep.length;i++) {
              var a=keep[i];
              if(a==='src'&&node.tagName!=='IMG'||a==='href'&&node.tagName!=='A')continue;
              var value=node.getAttribute(a);
              if(value!==null&&value.length<=2048)out.setAttribute(a,value);
            }
            for(var c=node.firstChild;c;c=c.nextSibling){var v=copy(c,depth+1);if(v)out.appendChild(v);}
            return out;
          }
          var result=copy(body,0);
          return result?result.outerHTML:null;
        })()"""
    }
}
