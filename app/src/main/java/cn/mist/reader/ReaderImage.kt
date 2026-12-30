@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package cn.mist.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import coil.transform.Transformation
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Crop only fully opaque, almost-white edge lines (including all corners).
 * A single dark/colored point stops that edge scan. Retain a safety margin;
 * do not infer empty space from an average or remove black artwork borders.
 */
internal class ReaderImageTransform(
    private val trim: Boolean,
    private val rotateWide: Boolean,
    private val half: Int,
) : Transformation {
    override val cacheKey: String = "mist-page-transform-v3:$trim:$rotateWide:$half"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        var image = input
        if (trim && input.width > 60 && input.height > 60) {
            val w = input.width; val h = input.height
            // Full edge lines, not sparse samples: thin text is still detected.
            // At most 8% or 256 pixels on each edge (one reusable scan buffer).
            val row=IntArray(maxOf(w,h))
            fun pure(horizontal:Boolean,fixed:Int):Boolean{
                val length=if(horizontal)w else h
                if(horizontal)input.getPixels(row,0,w,0,fixed,w,1)
                else input.getPixels(row,0,1,fixed,0,1,h)
                for(i in 0 until length){
                    val c=row[i];val a=c ushr 24;val r=c shr 16 and 255
                    val g=c shr 8 and 255;val b=c and 255
                    if(a!=255 || minOf(r,g,b)<245 || maxOf(r,g,b)-minOf(r,g,b)>10)return false
                }
                return true
            }
            suspend fun scan(length:Int,pred:(Int)->Boolean):Int{
                val cap=min(length*8/100,256)
                var amount=0
                while(amount<cap && pred(amount)){kotlinx.coroutines.currentCoroutineContext().ensureActive();amount++}
                val safety=maxOf(3,min(24,length/100))
                return (amount-safety).coerceAtLeast(0)
            }
            val top=scan(h){pure(true,it)}
            val bottom=scan(h){pure(true,h-it-1)}
            val left=scan(w){pure(false,it)}
            val right=scan(w){pure(false,w-it-1)}
            if(left+top+right+bottom>0)
                image=Bitmap.createBitmap(input,left,top,w-left-right,h-top-bottom)
        }
        if (image.width > image.height * 1.15f) {
            if (rotateWide) {
                val m = Matrix().apply { postRotate(90f) }
                image = Bitmap.createBitmap(image, 0, 0, image.width, image.height, m, true)
            } else if (half in 1..2) {
                val split = image.width / 2
                if (half == 1) image = Bitmap.createBitmap(image, 0, 0, split, image.height)
                else image = Bitmap.createBitmap(image, split, 0, image.width - split, image.height)
            }
        }
        return image
    }
}

internal fun readerImageRequest(
    l: Library, path: String, profile: ReaderProfile, paged: Boolean,
    half: Int = 0, retry: Int = 0, prefetch: Boolean = false, forceRefresh: Boolean = false,
    cacheOnlyWarm:Boolean=false,
): ImageRequest = request(l, path, allowRollingCache = (!forceRefresh && retry == 0) || l.offlineOnly).newBuilder().apply {
    // Look-ahead warms the disk cache without keeping large decoded manga pages in memory.
    // On-screen requests retain a higher-resolution but bounded decode.
    when {
        prefetch -> size(256, 512)
        paged -> size(1440, 2560)
        else -> size(1200, 5200)
    }
    val transform = !prefetch && (profile.crop || (paged && (profile.wide == 1 || half != 0)))
    allowHardware(!transform && profile.background != 2)
    if (prefetch) memoryCachePolicy(CachePolicy.DISABLED)
    if (transform) transformations(ReaderImageTransform(profile.crop, paged && profile.wide == 1, half))
    val online = path.startsWith("/img?") && !l.offlineOnly
    // Target a single refreshed page and leave other books/chapters' cache entries intact.
    // Explicit offline reading may still use a cached network page without making a network call.
    if (retry > 0 || (forceRefresh && (online || !path.startsWith("/img?")))) {
        memoryCachePolicy(CachePolicy.WRITE_ONLY)
        diskCachePolicy(CachePolicy.WRITE_ONLY)
        if (online) addHeader("Cache-Control", "no-cache")
    }
    if (l.incognito) {
        memoryCachePolicy(CachePolicy.DISABLED)
        diskCachePolicy(CachePolicy.DISABLED)
    }
    if (l.offlineOnly || cacheOnlyWarm) networkCachePolicy(CachePolicy.DISABLED)
}.build()

/** Decode one already-warmed lead image using the exact on-screen request size,
 * transform and data key. Coil can reuse it at the chapter boundary; do not
 * retain another bitmap or trigger a network request on an eviction race.
 * This is speculative only: never updates reading history or source health. */
internal suspend fun warmDecodedReaderLead(l:Library,path:String,profile:ReaderProfile,paged:Boolean){
    if(l.incognito || rollingChapterCache(l).imageFile(path)==null)return
    try {
        val result=l.host.images.execute(readerImageRequest(l,path,profile,paged,cacheOnlyWarm=true))
        if(result is SuccessResult && !paged && !l.incognito){
            val drawable=result.drawable
            if(drawable.intrinsicWidth>0 && drawable.intrinsicHeight>0)
                storeReaderImageRatio(l,path,profile.crop,
                    drawable.intrinsicWidth.toFloat()/drawable.intrinsicHeight)
        }
    } catch(e:CancellationException){throw e}
      catch(_:Exception){ /* Cache misses or failed speculative decodes stay non-blocking. */ }
}

/** Two bounded automatic attempts; after that the reader exposes an explicit manual retry. */
internal fun readerRetryDelay(attempt: Int): Long? = when (attempt) {
    0 -> 650L
    1 -> 1500L
    else -> null
}

internal fun readerWifiConnected(l: Library): Boolean =
    runCatching {
        val service = l.host.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        service.getNetworkCapabilities(service.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(false)

/** Data Saver blocks speculative work on a metered connection, not explicitly opened pages. */
internal fun readerPrefetchPolicy(wifiOnly:Boolean, wifi:Boolean, online:Boolean,
    metered:Boolean, dataSaver:Boolean):Boolean =
    online && (!wifiOnly || wifi) && !(metered && dataSaver)

internal fun readerPrefetchAllowed(l: Library, wifiOnly:Boolean):Boolean = runCatching {
    val manager = l.host.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return@runCatching false
    readerPrefetchPolicy(wifiOnly,capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        manager.isActiveNetworkMetered,
        manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
}.getOrDefault(false)

/** A deliberate forward swipe at the boundary, not a diagonal, tap, or reverse swipe. */
/** A completed dominant-axis single-finger gesture on the artwork, never a tap. */
internal fun readerBodyDrag(dx:Float,dy:Float,paged:Boolean,mode:Int,threshold:Float):Boolean {
    val main = if (!paged || mode==7) abs(dy) else abs(dx)
    val cross = if (!paged || mode==7) abs(dx) else abs(dy)
    return main >= threshold && main > cross
}

internal fun readerEndSwipe(dx:Float,dy:Float,paged:Boolean,rtl:Boolean,threshold:Float):Boolean {
    if (!dx.isFinite() || !dy.isFinite() || !threshold.isFinite() || threshold<=0f)return false
    return if(paged) abs(dx)>abs(dy)*1.35f && (if(rtl)dx else -dx)>=threshold
    else abs(dy)>abs(dx)*1.35f && -dy>=threshold
}

private fun pageFilter(mode: Int): ColorFilter? = when (mode) {
    1 -> ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        1f,0f,0f,0f,0f, 0f,.91f,0f,0f,4f, 0f,0f,.74f,0f,7f, 0f,0f,0f,1f,0f
    )))
    2 -> ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    3 -> ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        .27f,.87f,.10f,0f,-24f, .27f,.87f,.10f,0f,-24f, .27f,.87f,.10f,0f,-24f, 0f,0f,0f,1f,0f
    )))
    else -> null
}

private fun averageEdge(drawable: android.graphics.drawable.Drawable): Color? {
    val b = (drawable as? BitmapDrawable)?.bitmap ?: return null
    if (b.width <= 0 || b.height <= 0) return null
    var r = 0; var g = 0; var blue = 0; var n = 0
    return runCatching {
        for (i in 0..7) for (j in listOf(0, 7)) {
            val x = (b.width - 1)*i/7; val y = (b.height - 1)*j/7
            val c = b.getPixel(x,y)
            r += c shr 16 and 255; g += c shr 8 and 255; blue += c and 255; n++
        }
        Color(r/n, g/n, blue/n)
    }.getOrNull()
}

@Composable
internal fun ReaderPage(
    l: Library, path: String, profile: ReaderProfile, paged: Boolean,
    modifier: Modifier = Modifier, foreground: Boolean = true, forceRefresh: Boolean = false,
    onTap: (Float, Float) -> Unit, onPalette: (Color) -> Unit = {}, onFresh: () -> Unit = {},
    onSwitchSource: (() -> Unit)? = null, onEndSwipe: (() -> Unit)? = null,
    onStartSwipe: (() -> Unit)? = null, activeChapter:Boolean=true,
    onBodyDrag: () -> Unit = {}, onDecode: (Boolean) -> Unit = {},
) {
    var ratio by remember(path, profile.crop, profile.wide) {
        mutableFloatStateOf(if (paged) .73f else readerImageRatio(l, path, profile.crop))
    }
    var oldWide by remember(path, profile.crop, profile.wide) { mutableStateOf(false) }
    var half by remember(path, profile.wide) { mutableIntStateOf(0) }
    var zoom by remember(path, profile.fit, profile.wide) { mutableFloatStateOf(1f) }
    var offset by remember(path, profile.fit, profile.wide) { mutableStateOf(Offset.Zero) }
    var retry by remember(path, profile.crop, profile.wide, half) { mutableIntStateOf(0) }
    var autoAttempt by remember(path, profile.crop, profile.wide, half) { mutableIntStateOf(0) }
    var failed by remember(path, profile.crop, profile.wide, half) { mutableStateOf(false) }
    var terminalError by remember(path, profile.crop, profile.wide, half) { mutableStateOf<Throwable?>(null) }
    var loading by remember(path, profile.crop, profile.wide, half, retry) { mutableStateOf(true) }
    val effect = remember(profile.filter) { pageFilter(profile.filter) }
    // A successful forced mount writes fresh cache data. Keep that mount's policy stable and let
    // a later mount use the newly warmed cache rather than repeatedly refetching the same page.
    val freshMount = remember(path, l.readerWindowRevision) { forceRefresh }
    val mountedRevision=remember(path,l.readerWindowRevision){l.readerWindowRevision}
    val mountedBook=remember(path,l.readerWindowRevision){l.current.id}
    val checkProof = if(activeChapter) l.readerSourceProofFor(path) else null
    val latestDecoded by rememberUpdatedState(onDecode)
    val model = remember(path, profile.crop, profile.wide, profile.background, paged, half, retry, l.incognito, l.offlineOnly, freshMount) {
        readerImageRequest(l, path, profile, paged, half, retry, forceRefresh = freshMount)
    }
    val scope = rememberCoroutineScope()
    val onlinePage = path.startsWith("/img?") && !l.offlineOnly
    val pendingRetry = failed && onlinePage && terminalError?.let(::smartSwitchFailureAllowed)!=false && readerRetryDelay(autoAttempt) != null
    LaunchedEffect(failed, autoAttempt, onlinePage, foreground, path, half,terminalError) {
        if (pendingRetry && foreground) {
            val pause = readerRetryDelay(autoAttempt) ?: return@LaunchedEffect
            delay(pause)
            // A cached local file that failed decoding must never be served again on a retry.
            if (retry == 0 && !l.incognito) rollingChapterCache(l).invalidateImage(path)
            autoAttempt++
            retry++
            failed = false
        }
    }
    LaunchedEffect(failed,pendingRetry,foreground,terminalError,mountedRevision,mountedBook,path,activeChapter,l.requestId) {
        if(failed && !pendingRetry && foreground && activeChapter && l.readerWindowRevision==mountedRevision) {
            if(onlinePage)terminalError?.let { l.readerPageTerminalFailure(l.requestId,mountedBook,path,it) }
            else if(path.startsWith("/local/"))l.reportCachedPageFailure501(path)
        }
    }
    val zoomMotion = remember(path) { arrayOfNulls<Job>(1) }
    val tap by rememberUpdatedState(onTap)
    val color by rememberUpdatedState(onPalette)
    val latestEndSwipe by rememberUpdatedState(onEndSwipe)
    val latestStartSwipe by rememberUpdatedState(onStartSwipe)
    val latestBodyDrag by rememberUpdatedState(onBodyDrag)
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier.then(if (paged) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ratio))
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        val vw = maxWidth.value
        val vh = maxHeight.value.takeIf { it.isFinite() && it > 0f } ?: vw / ratio
        val frameRatio = vw / vh.coerceAtLeast(1f)
        val fitWidth = when (profile.fit) {
            1 -> true
            2 -> false
            3 -> ratio < frameRatio
            else -> ratio >= frameRatio
        }
        val iw = if (!paged || fitWidth) vw else vh * ratio
        val ih = if (!paged || fitWidth) vw / ratio else vh
        val w = iw.coerceIn(1f, 30000f)
        val h = ih.coerceIn(1f, 30000f)
        fun bounded(o: Offset, scale: Float): Offset {
            val dx = ((w * scale - vw).coerceAtLeast(0f)/2f)*density.density
            val dy = ((h * scale - vh).coerceAtLeast(0f)/2f)*density.density
            return Offset(o.x.coerceIn(-dx,dx),o.y.coerceIn(-dy,dy))
        }
        val transform = rememberTransformableState { z, pan, _ ->
            zoomMotion[0]?.cancel()
            zoom = (zoom * z).coerceIn(1f, 4f)
            offset = bounded(offset + pan, zoom)
        }
        Box(
            Modifier.fillMaxSize()
                .transformable(transform, canPan = { pan ->
                    zoom > 1.01f || (paged && (
                        (w > vw + 1 && abs(pan.x) >= abs(pan.y)) ||
                        (h > vh + 1 && abs(pan.y) >= abs(pan.x))
                    ))
                })
                // Observe, never consume, a one-finger forward swipe at the final page.
                // Let the actual pager/strip process motion and never turn a zoom/pan into a chapter change.
                .pointerInput(path,paged,profile.mode,onEndSwipe!=null,onStartSwipe!=null,w,h,vw,vh) {
                    
                    awaitEachGesture {
                        val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                        var point=down.position
                        var multiple=false
                        val zoomAtStart=zoom
                        do {
                            val event=awaitPointerEvent(PointerEventPass.Final)
                            if(event.changes.count{it.pressed || it.previousPressed}>1)multiple=true
                            event.changes.firstOrNull{it.id==down.id}?.let{point=it.position}
                        } while(event.changes.any{it.pressed})
                        val delta=point-down.position
                        if(!multiple && zoomAtStart<=1.01f && zoom<=1.01f &&
                            (!paged || if(profile.mode==7) h<=vh+1f else w<=vw+1f) &&
                            readerBodyDrag(delta.x,delta.y,paged,profile.mode,viewConfiguration.touchSlop))
                            latestBodyDrag()
                        val threshold=((if(paged)size.width else size.height)*.16f).coerceAtMost(88.dp.toPx())
                        if(!multiple && zoomAtStart<=1.01f && zoom<=1.01f && (!paged || w<=vw+1f)) {
                            val limit=threshold.coerceAtLeast(32.dp.toPx())
                            if(readerEndSwipe(delta.x,delta.y,paged,readerRtl(profile.mode),limit))
                                latestEndSwipe?.invoke()
                            else if(readerEndSwipe(-delta.x,-delta.y,paged,readerRtl(profile.mode),limit))
                                latestStartSwipe?.invoke()
                        }
                    }
                }
                .pointerInput(path, profile.doubleTap, l.reduce, w, h, vw, vh) {
                    detectTapGestures(
                        onTap = { p ->
                            tap(p.x / size.width.coerceAtLeast(1), p.y / size.height.coerceAtLeast(1))
                        },
                        onDoubleTap = if (!profile.doubleTap) null else { p ->
                            val target = if (zoom > 1.1f) 1f else 2.4f
                            val begin = zoom
                            val startOffset = offset
                            val destination = if (target == 1f) Offset.Zero else bounded(
                                Offset(size.width/2f-p.x,size.height/2f-p.y)*(target-1f),target
                            )
                            zoomMotion[0]?.cancel()
                            zoomMotion[0] = scope.launch {
                                if (l.reduce) {
                                    zoom = target; offset = bounded(destination, target)
                                } else animate(0f, 1f, animationSpec = spring(dampingRatio = .98f, stiffness = 550f)) { t, _ ->
                                    zoom = (begin + (target-begin)*t).coerceIn(1f,4f)
                                    offset = bounded(startOffset + (destination-startOffset)*t,zoom)
                                }
                            }
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            if (failed) {
                if (pendingRetry) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(25.dp),color=if(profile.background==1)Color.Black else Color.White)
                        Text(if (foreground) "画页加载失败，自动重试中…" else "返回阅读后继续重试",
                            color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                } else {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Button(onClick = {
                            scope.launch {
                                if (onlinePage && !l.incognito) rollingChapterCache(l).invalidateImage(path)
                                autoAttempt = 0
                                retry++
                                failed = false
                            }
                        }) { Text("此页加载失败 · 重试") }
                        l.damagedSavedForPath501(path)?.let{row->
                            Link("缓存不完整 · 修复本话"){l.repairCachedChapter501(row)}
                        }
                        if(l.repairedReaderPath501(path))Link("读取修复章节"){l.retryReaderLoad()}
                        if(onlinePage && l.current.sid.isNotBlank() && !l.busy) Link("换源") {
                            if(onSwitchSource!=null)onSwitchSource() else {
                                l.sheet="alternatives"
                                l.findAlternatives(l.current)
                            }
                        }
                    }
                }
            } else {
                AsyncImage(
                    model, "漫画画页", imageLoader = l.host.images,
                    modifier = Modifier.requiredSize(w.dp,h.dp)
                        .graphicsLayer {
                            scaleX = zoom; scaleY = zoom
                            translationX = offset.x; translationY = offset.y
                        },
                    contentScale = ContentScale.Fit,
                    colorFilter = effect,
                    onLoading = { loading = true; latestDecoded(false) },
                    onSuccess = {
                        loading = false
                        autoAttempt = 0
                        if(l.screen==Screen.Reader&&l.readerWindowRevision==mountedRevision&&l.current.id==mountedBook)
                            l.reportCachedPageSuccess502(path)
                        if(l.screen==Screen.Reader && l.readerWindowRevision==mountedRevision && l.current.id==mountedBook)latestDecoded(true)
                        checkProof?.let { (sourceId,fingerprint)->
                            l.markSourcePageDecoded(sourceId,fingerprint,
                                fromNetwork=it.result.dataSource==coil.decode.DataSource.NETWORK,
                                width=it.result.drawable.intrinsicWidth,height=it.result.drawable.intrinsicHeight)
                        }
                        if (freshMount) onFresh()
                        val d = it.result.drawable
                        val r = if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0)
                            (d.intrinsicWidth.toFloat()/d.intrinsicHeight).coerceIn(.035f,12f) else ratio
                        ratio = r
                        if (!paged) storeReaderImageRatio(l, path, profile.crop, r)
                        if (paged && profile.wide == 2 && half == 0 && r > 1.15f) {
                            oldWide = true
                            half = if (readerRtl(profile.mode)) 2 else 1
                        }
                        averageEdge(d)?.let(color)
                    },
                    onError = { latestDecoded(false); loading = false; terminalError=it.result.throwable; failed = true }
                )
                if (loading) CircularProgressIndicator(Modifier.size(28.dp),color=if(profile.background==1)Color.Black else Color.White)
            }
            if (oldWide && profile.wide == 2 && paged) {
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = .9f)
                ) {
                    Row(Modifier.padding(4.dp)) {
                        TextButton(onClick = { half = 1; zoom = 1f; offset = Offset.Zero }) {
                            Text(if (half == 1) "● 左半" else "左半")
                        }
                        TextButton(onClick = { half = 2; zoom = 1f; offset = Offset.Zero }) {
                            Text(if (half == 2) "● 右半" else "右半")
                        }
                    }
                }
            }
        }
    }
}
