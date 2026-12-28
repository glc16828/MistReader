package cn.mist.reader

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Caller must request consent for this exact expression and data. Never invoke automatically
 * on import, discovery, or provider responses. Do not pass account data or network headers.
 */
internal object SourceScriptSandbox {
    private const val TIMEOUT_MS = 4000L
    private val gate = Mutex()

    suspend fun evaluate(context: Context, expression: String, inputJson: String, approved: Boolean): String {
        require(approved) { "需要明确同意后运行" }
        require(expression.length <= SourceScriptTransform.MAX_EXPRESSION && inputJson.length <= SourceScriptTransform.MAX_JSON) { "输入长度超限" }
        return gate.withLock {
            withContext(Dispatchers.Main.immediate) {
                val app = context.applicationContext
                var connection: ServiceConnection? = null
                var bound = false
                try {
                    withTimeout(TIMEOUT_MS) {
                        suspendCancellableCoroutine { cont ->
                            val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                                if (message.what == ScriptProtocol.REPLY && cont.isActive) {
                                    val result = message.data.getString("value")
                                    if (message.data.getBoolean("ok") && result != null && result.length <= SourceScriptTransform.MAX_JSON)
                                        cont.resumeWith(Result.success(result))
                                    else cont.resumeWith(Result.failure(IllegalArgumentException(message.data.getString("error") ?: "转换失败")))
                                }
                                true
                            })
                            val conn = object : ServiceConnection {
                                private fun fail() {
                                    if(cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("隔离转换进程不可用")))
                                }
                                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                                    if (!cont.isActive) return
                                    try {
                                        val message = Message.obtain(null, ScriptProtocol.RUN).apply {
                                            replyTo = reply
                                            data = Bundle().apply {
                                                putString("expression", expression)
                                                putString("input", inputJson)
                                            }
                                        }
                                        Messenger(binder).send(message)
                                    } catch(_: Exception) { fail() }
                                }
                                override fun onServiceDisconnected(name: ComponentName) = fail()
                                override fun onBindingDied(name: ComponentName) = fail()
                                override fun onNullBinding(name: ComponentName) = fail()
                            }
                            connection = conn
                            try {
                                bound = app.bindService(Intent(app,SourceScriptService::class.java), conn, Context.BIND_AUTO_CREATE)
                                if (!bound && cont.isActive) cont.resumeWith(Result.failure(IllegalStateException("不能启动隔离转换进程")))
                            } catch (e: Exception) {
                                if(cont.isActive) cont.resumeWith(Result.failure(e))
                            }
                        }
                    }
                } finally {
                    // Cancellation/timeout always drops the binding; no persistent worker/API state.
                    if (bound) connection?.let { app.unbindService(it) }
                }
            }
        }
    }
}

private object ScriptProtocol {
    const val RUN = 1
    const val REPLY = 2
}

/** Android isolatedProcess gets a fresh UID without the application's Internet or file permissions. */
class SourceScriptService : Service() {
    private lateinit var worker: HandlerThread
    private lateinit var messenger: Messenger
    private val watchdog = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val stopHungWorker = Runnable { if(running.get()) Process.killProcess(Process.myPid()) }
    override fun onCreate() {
        super.onCreate()
        worker = HandlerThread("json-transform").apply { start() }
        messenger = Messenger(Handler(worker.looper) { message ->
            if(message.what == ScriptProtocol.RUN) {
                val reply = message.replyTo
                if(reply != null) {
                    // Defense in depth: do not evaluate if Android granted this process Internet access.
                    val result = Bundle()
                    running.set(true)
                    watchdog.postDelayed(stopHungWorker, 3000L)
                    try {
                        require(checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_DENIED) { "隔离权限异常，拒绝运行" }
                        val expression = message.data.getString("expression") ?: error("缺少表达式")
                        val input = message.data.getString("input") ?: error("缺少输入")
                        result.putString("value",SourceScriptTransform.evaluate(expression,input))
                        result.putBoolean("ok",true)
                    } catch (_: StackOverflowError) {
                        result.putString("error","语法复杂度超限")
                    } catch (e: Exception) {
                        // Do not return arbitrary parser error text or input fragments.
                        result.putString("error",if(e is IllegalArgumentException)e.message?.take(120) ?: "转换规则无效" else "不支持的转换语法")
                    } finally {
                        running.set(false)
                        watchdog.removeCallbacks(stopHungWorker)
                    }
                    try { reply.send(Message.obtain(null, ScriptProtocol.REPLY).apply { data = result }) }
                    catch (_: Exception) { /* Client left or timed out. */ }
                }
            }
            true
        })
    }
    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() {
        // Bounded evaluator is finite even after a client timeout. Discard queued work.
        worker.quit()
        // Keep watchdog active if a worker was stuck as the last client disconnected.
        super.onDestroy()
    }
}
