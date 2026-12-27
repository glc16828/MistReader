package cn.mist.reader

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.min
import kotlin.math.roundToInt

private val imageExtensions = setOf("png","jpg","jpeg","webp","avif","gif","bmp")
private const val MAX_PAGES=3000
private const val MAX_PAGE=32_000_000L
private const val MAX_TOTAL=1_100_000_000L
private fun isImage(name:String)=name.substringAfterLast('.', "").lowercase() in imageExtensions

private fun displayName(cr:ContentResolver, uri:Uri):String =
    cr.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
        if(it.moveToFirst()) it.getString(0) else null
    } ?: "本地漫画"

private fun cleanZipPath(path:String): String? {
    if(path.startsWith("/") || path.indexOf('\\')>=0 || path.indexOf('\u0000')>=0) return null
    val out=mutableListOf<String>()
    for(part in path.split('/')) when(part) {
        "", "." -> Unit
        ".." -> if(out.isEmpty()) return null else out.removeAt(out.lastIndex)
        else -> out+=part
    }
    return out.joinToString("/")
}

/** Read image folders using SAF, no broad storage permissions or path traversal. */
fun treeImages(cr:ContentResolver, tree:Uri): List<Pair<String,Uri>> {
    val root=DocumentsContract.getTreeDocumentId(tree)
    val rows=mutableListOf<Pair<String,Uri>>()
    val visited=mutableSetOf<String>()
    var total=0
    fun scan(id:String, prefix:String, depth:Int) {
        require(depth<=16 && visited.add(id)) { "文件夹层级过深或重复" }
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id)
        val columns=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE)
        cr.query(children,columns,null,null,null)?.use { cursor ->
            while(cursor.moveToNext()) {
                require(++total<=MAX_PAGES*3) { "文件夹过大，请按卷导入" }
                val child=cursor.getString(0); val name=cursor.getString(1) ?: "图片"; val mime=cursor.getString(2)
                val path=if(prefix.isBlank()) name else "$prefix/$name"
                if(mime==DocumentsContract.Document.MIME_TYPE_DIR) scan(child,path,depth+1)
                else if(isImage(name) || mime?.startsWith("image/")==true) {
                    require(rows.size<MAX_PAGES) { "请按卷拆分漫画" }
                    rows.add(path to DocumentsContract.buildDocumentUriUsingTree(tree,child))
                }
            }
        }
    }
    scan(root,"",0)
    return rows.sortedBy { natural(it.first) }
}

/** Import into numeric page files, never extract archive names as filesystem paths. */
suspend fun importLocalBook(cr:ContentResolver, uris:List<Uri>, archive:Boolean, dir:File,
    folder:Uri? = null): Book {
    require(dir.mkdir()) { "无法创建漫画目录" }
    val id=dir.name
    val images=mutableListOf<Pair<String,Int>>()
    val metadata=mutableMapOf<String,String>()
    var size=0L
    var entryCount=0
    suspend fun copy(input:InputStream, out:File?, limit:Long=MAX_PAGE):Long {
        var local=0L
        out?.outputStream().use { os ->
            val buf=ByteArray(32768)
            while(true) {
                currentCoroutineContext().ensureActive()
                val n=input.read(buf); if(n<0) break
                local+=n;size+=n
                require(size<=MAX_TOTAL && local<=limit) { "请拆分文件或压缩图片" }
                os?.write(buf,0,n)
            }
        }
        return local
    }
    suspend fun image(name:String,input:InputStream, force:Boolean=false) {
        require(images.size<MAX_PAGES) { "请按卷拆分漫画" }
        if(!force && !isImage(name)) { copy(input,null); return }
        val n=images.size
        val f=File(dir,"$n")
        copy(input,f)
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(f.path,opts)
        if(opts.outWidth>0 && opts.outHeight>0) images+=name to n else f.delete()
    }
    val first=uris.firstOrNull()
    val original=if(folder!=null) displayName(cr,DocumentsContract.buildDocumentUriUsingTree(folder,DocumentsContract.getTreeDocumentId(folder))) else first?.let { displayName(cr,it) } ?: "本地漫画"
    val ext=original.substringAfterLast('.', "").lowercase()
    val mime=first?.let { cr.getType(it) }.orEmpty()
    var order:List<Int>?=null
    when {
        folder!=null -> for((name,uri) in treeImages(cr,folder)) {
            requireNotNull(cr.openInputStream(uri)).use { image(name,it,true) }
        }
        first!=null && (ext=="pdf" || mime=="application/pdf") -> {
            // Copy once because a SAF provider may not offer a seekable descriptor.
            val tmp=File(dir,"input.pdf")
            requireNotNull(cr.openInputStream(first)).use { copy(it,tmp,MAX_TOTAL) }
            try {
                ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        require(renderer.pageCount in 1..MAX_PAGES) { "请按卷拆分 PDF" }
                        for(i in 0 until renderer.pageCount) {
                            currentCoroutineContext().ensureActive()
                            renderer.openPage(i).use { page ->
                                val scale=min(2f, 2160f/maxOf(page.width,page.height).coerceAtLeast(1))
                                val bitmap=Bitmap.createBitmap((page.width*scale).roundToInt().coerceAtLeast(1),
                                    (page.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                                try {
                                    bitmap.eraseColor(Color.WHITE)
                                    page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    val out=File(dir,"$i")
                                    out.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS,100,it)) }
                                    size+=out.length()
                                    require(size<=MAX_TOTAL) { "PDF 转图超出导入容量" }
                                    images+="p$i" to i
                                } finally { bitmap.recycle() }
                            }
                        }
                    }
                }
                order=images.map { it.second }
            } finally { tmp.delete() }
        }
        first!=null && (archive || ext in setOf("zip","cbz","epub") || mime=="application/epub+zip") -> {
            val epub=ext=="epub" || mime=="application/epub+zip"
            // UTF-8 is mandated for EPUB archives; CBZ legacy archives may use GB18030.
            val charset=if(epub) Charsets.UTF_8 else charset("GB18030")
            ZipInputStream(requireNotNull(cr.openInputStream(first)).buffered(),charset).use { zip ->
                while(true) {
                    currentCoroutineContext().ensureActive()
                    val entry=zip.nextEntry ?: break
                    require(++entryCount<=MAX_PAGES*5) { "压缩包条目过多" }
                    val name=cleanZipPath(entry.name)
                    if(entry.isDirectory) continue
                    when {
                        name==null || name.startsWith("__MACOSX") -> copy(zip,null)
                        isImage(name) -> image(name,zip)
                        epub && (name.endsWith(".opf",true) || name.endsWith(".xml",true) ||
                            name.endsWith(".html",true) || name.endsWith(".xhtml",true) || name.endsWith(".htm",true)) -> {
                            require(metadata.size<MAX_PAGES*2) { "EPUB 内容过多" }
                            val bytes=readLimit(zip, 1_000_000)
                            size+=bytes.size
                            require(size<=MAX_TOTAL) { "EPUB 容量过大" }
                            metadata[name]=String(bytes,Charsets.UTF_8)
                        }
                        else -> copy(zip,null)
                    }
                }
            }
            if(epub) {
                fun resolve(base:String,href:String):String? {
                    val target=Uri.decode(href.substringBefore('#').substringBefore('?'))
                    if(target.isBlank() || target.contains(':') || target.startsWith('/')) return null
                    return cleanZipPath(base.substringBeforeLast('/',"").let { if(it.isBlank()) target else "$it/$target" })
                }
                val container=metadata["META-INF/container.xml"]
                val opfPath=container?.let {
                    Jsoup.parse(it,"",Parser.xmlParser()).selectFirst("rootfile")?.attr("full-path")
                } ?: metadata.keys.firstOrNull { it.endsWith(".opf",true) }
                val opf=opfPath?.let { metadata[it] }
                val map=images.toMap()
                val spine=mutableListOf<Int>()
                if(opfPath!=null && opf!=null) {
                    val doc=Jsoup.parse(opf,"",Parser.xmlParser())
                    val manifest=doc.select("manifest item").associate { it.attr("id") to it.attr("href") }
                    for(ref in doc.select("spine itemref")) {
                        val href=manifest[ref.attr("idref")] ?: continue
                        val path=resolve(opfPath,href) ?: continue
                        if(map[path]!=null) spine+=map.getValue(path)
                        else metadata[path]?.let { text ->
                            val page=Jsoup.parse(text,"",Parser.xmlParser())
                            for(element in page.select("img, image")) {
                                val src=element.attr("src").ifBlank { element.attr("xlink:href").ifBlank { element.attr("href") } }
                                resolve(path,src)?.let { map[it] }?.let { spine+=it }
                            }
                        }
                    }
                }
                require(spine.isNotEmpty()) { "EPUB 未找到图片型阅读页（文本 EPUB 暂不支持）" }
                order=spine
            }
        }
        else -> for(uri in uris) requireNotNull(cr.openInputStream(uri)).use {
            image(displayName(cr,uri),it,true)
        }
    }
    require(images.isNotEmpty()) { "没有找到有效图片" }
    val indices=order ?: images.sortedBy { natural(it.first) }.map { it.second }
    require(indices.isNotEmpty()) { "没有可读画页" }
    val paths=indices.map { "/local/$id/" + it }
    val title=if(folder!=null) original else if(uris.size==1) original.substringBeforeLast('.', original) else "相册 · ${paths.size} 页"
    return Book(id,title,"本地",paths.first(),paths,local=true)
}
