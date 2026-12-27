package cn.mist.reader

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.*
import com.google.gson.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

// A one-time local storage reader. Never added to the view hierarchy. No network access.
@SuppressLint("SetJavaScriptEnabled")
suspend fun Library.migrate() {
    if (prefs.getBoolean("native3", false)) return
    if (!File(host.dataDir, "app_webview").isDirectory) {
        toggle("native3", true)
        return
    }
    val done = CompletableDeferred<Boolean>()
    val web = WebView(host)
    val cache = File(host.cacheDir, "legacy-transfer")
    cache.deleteRecursively()
    cache.mkdirs()
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        blockNetworkLoads = true
        allowFileAccess = false
        allowContentAccess = false
    }
    web.addJavascriptInterface(
        object {
            @JavascriptInterface
            fun put(key: String, chunk: String) {
                if (key.matches(Regex("meta|[0-9]+_[0-9]+")) && chunk.length <= 100000) {
                    File(cache, key).appendText(chunk)
                }
            }

            @JavascriptInterface
            fun finish(ok: Boolean) {
                done.complete(ok)
            }
        },
        "Legacy",
    )
    try {
        web.loadDataWithBaseURL(
            "https://reader.invalid/",
            """
        <script>
        function send(k,s){for(let i=0;i<s.length;i+=60000) Legacy.put(k,s.slice(i,i+60000))}
        async function read(db,table,key){
          return new Promise((resolve,reject)=>{
            const r=indexedDB.open(db);
            r.onerror=()=>reject();
            r.onsuccess=()=>{
              const d=r.result;
              if(!d.objectStoreNames.contains(table)){d.close();resolve([]);return}
              const store=d.transaction(table).objectStore(table)
              const q=key===null?store.getAll():store.get(key)
              q.onsuccess=()=>{d.close();resolve(q.result||[])}
              q.onerror=()=>{d.close();reject()}
            }
          })
        }
        (async()=>{
          const data={storage:{...localStorage},sources:await read('mist','data','sources'),items:await read('mist-offline','index',null)}
          for(let [i,e] of data.items.entries()){
            if(e.pending)continue
            for(let j=0;j<e.count;j++){
              const blob=await read('mist-offline','images',[e.id,j])
              if(!(blob instanceof Blob))continue
              const reader=new FileReader()
              await new Promise((ok,no)=>{reader.onload=ok;reader.onerror=no;reader.readAsDataURL(blob)})
              send(i+'_'+j,reader.result.split(',')[1])
            }
          }
          send('meta',JSON.stringify(data));Legacy.finish(true)
        })().catch(()=>Legacy.finish(false))
        </script>
        """
                .trimIndent(),
            "text/html",
            "utf-8",
            null,
        )
        check(withTimeout(90000) { done.await() })
        val meta =
            withContext(Dispatchers.IO) {
                JsonParser.parseString(File(cache, "meta").readText()).asJsonObject
            }
        val store = meta["storage"].asJsonObject
        fun JsonObject.text(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        fun JsonObject.num(k: String) = text(k).toIntOrNull() ?: 0
        fun JsonObject.book() =
            Book(
                text("id"),
                text("title"),
                text("source"),
                text("cover"),
                get("pages")?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.asString },
                text("sid"),
                text("url"),
                text("intro"),
                text("author"),
                text("comicId"),
                text("local") == "true",
            )
        fun list(k: String) =
            runCatching {
                    JsonParser.parseString(store.text(k)).asJsonArray.map { it.asJsonObject }
                }
                .getOrDefault(emptyList())
        val oldBooks = list("shelf").map { it.book() }
        val oldHistory =
            list("recent").map {
                Spot(
                    it.book(),
                    Chapter(it.text("chapter"), it.text("chapterUrl")),
                    it.num("pos"),
                    it.num("count"),
                    it.text("lastReadAt").toLongOrNull() ?: 0,
                )
            }
        val allBooks = (oldBooks + oldHistory.map { it.book } + stories).distinctBy { it.id }
        marks =
            allBooks.flatMap { b ->
                list("marks:" + b.id).map {
                    Spot(b, Chapter(it.text("label"), it.text("url")), it.num("page"), 0)
                }
            }
        val downloaded =
            withContext(Dispatchers.IO) {
                meta.getAsJsonArray("items").mapIndexedNotNull { i, item ->
                    val obj = item.asJsonObject
                    val count = obj.num("count")
                    if (count <= 0 || (0 until count).any { !File(cache, "${i}_$it").exists() })
                        return@mapIndexedNotNull null
                    val dir = File(files, UUID.randomUUID().toString())
                    dir.mkdir()
                    for (j in 0 until count) File(dir, "$j")
                        .writeBytes(
                            Base64.decode(File(cache, "${i}_$j").readText(), Base64.DEFAULT)
                        )
                    val ch = obj.getAsJsonObject("chapter")
                    Saved(
                        obj.getAsJsonObject("book").book(),
                        Chapter(ch.text("name"), ch.text("url")),
                        dir.name,
                        count,
                        obj.text("size").toLongOrNull() ?: 0,
                        obj.num("order"),
                    )
                }
            }
        val oldSources = meta.getAsJsonArray("sources")
        if (oldSources.size() > 0) {
            val active =
                oldSources
                    .filter { it.asJsonObject.text("active") == "true" }
                    .map { it.asJsonObject.text("id") }
                    .toSet()
            persistSources(
                parseSources(oldSources.toString()).map {
                    it.copy(active = it.id in active && it.usable)
                }
            )
        }
        shelf = oldBooks
        history = oldHistory
        saved = downloaded
        keep("shelf", shelf)
        keep("recent", history)
        keep("saved", saved)
        keep("marks", marks)
        dark = store.text("dark") == "1"
        toggle("dark", dark)
        volume = store.text("volume") == "1"
        toggle("volume", volume)
        showPage = store.text("showPage") != "0"
        toggle("showPage", showPage)
        mode = if (store.text("single") != "1") 0 else if (store.text("rtl") == "1") 2 else 1
        prefs.edit().putInt("mode", mode).apply()
        withContext(writes) { prefs.edit().putBoolean("native3", true).commit() }
    } catch (e: Exception) {
        notify("旧版数据暂未迁移，原数据仍保留。")
    } finally {
        web.destroy()
        cache.deleteRecursively()
    }
}
