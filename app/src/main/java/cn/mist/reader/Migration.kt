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
    val created = mutableListOf<File>()
    var committed = false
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
        val oldMarks =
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
                    if (count !in 1..3000 || (0 until count).any { !File(cache, "${i}_$it").exists() })
                        return@mapIndexedNotNull null
                    val ch = obj.getAsJsonObject("chapter")
                    val book = obj.getAsJsonObject("book").book()
                    val chapter = Chapter(ch.text("name"), ch.text("url"))
                    if (saved.any { it.book.id == book.id && chapterKey(it.chapter) == chapterKey(chapter) })
                        return@mapIndexedNotNull null
                    val dir = File(files, UUID.randomUUID().toString())
                    check(dir.mkdir()) { "无法创建迁移目录" }
                    created.add(dir)
                    for (j in 0 until count) File(dir, "$j")
                        .writeBytes(
                            Base64.decode(File(cache, "${i}_$j").readText(), Base64.DEFAULT)
                        )
                    Saved(
                        book,
                        chapter,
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
            val old = withContext(Dispatchers.IO) { parseSources(oldSources.toString()).map {
                it.copy(active = it.id in active && runCatching { it.usable }.getOrDefault(false))
            } }
            // Prefer the existing native record on collision; retries must not restore stale switches.
            commitSources { current -> (current + old).distinctBy { it.id } }
        }
        // Merge into already-interacted-with native data instead of blindly overwriting it.
        val mergedShelf = (shelf + oldBooks).distinctBy { it.id }
        val mergedHistory = (history + oldHistory).sortedByDescending { it.time }.distinctBy { it.book.id }.take(100)
        val mergedSaved = (saved + downloaded).distinctBy { it.book.id to chapterKey(it.chapter) }
        val mergedMarks = (marks + oldMarks).distinctBy { Triple(it.book.id,chapterKey(it.chapter),it.page) }
        val recoveredDark = if(prefs.contains("dark")) dark else store.text("dark") == "1"
        val recoveredVolume = if(prefs.contains("volume")) volume else store.text("volume") == "1"
        val recoveredShowPage = if(prefs.contains("showPage")) showPage else store.text("showPage") != "0"
        val recoveredMode = if(prefs.contains("mode")) mode else if(store.text("single") != "1") 0 else if(store.text("rtl") == "1") 2 else 1
        withContext(writes + NonCancellable) {
            // Mark migration done only with the same synchronous preference transaction as all data.
            check(prefs.edit().putString("shelf",gson.toJson(mergedShelf)).putString("recent",gson.toJson(mergedHistory))
                .putString("marks",gson.toJson(mergedMarks)).putString("saved",gson.toJson(mergedSaved))
                .putBoolean("dark",recoveredDark).putBoolean("volume",recoveredVolume)
                .putBoolean("showPage",recoveredShowPage).putInt("mode",recoveredMode)
                .putBoolean("native3",true).commit()) { "无法保存迁移记录" }
        }
        committed=true
        shelf=mergedShelf;history=mergedHistory;saved=mergedSaved;marks=mergedMarks
        dark=recoveredDark;volume=recoveredVolume;showPage=recoveredShowPage;mode=recoveredMode
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        notify("旧版数据暂未迁移，原数据仍保留。")
    } finally {
        web.removeJavascriptInterface("Legacy")
        web.destroy()
        withContext(NonCancellable + Dispatchers.IO) {
            cache.deleteRecursively()
            if(!committed && !prefs.getBoolean("native3",false)) created.forEach { it.deleteRecursively() }
        }
    }
}
