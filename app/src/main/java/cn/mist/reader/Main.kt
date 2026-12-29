@file:OptIn(coil.annotation.ExperimentalCoilApi::class, ExperimentalFoundationApi::class)

package cn.mist.reader

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.database.ContentObserver
import android.provider.Settings
import android.content.Context
import android.net.ConnectivityManager
import android.os.*
import android.view.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import coil.request.ImageRequest
import coil.request.SuccessResult
import androidx.core.view.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import coil.ImageLoader
import coil.decode.*
import coil.disk.DiskCache
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow

/** UI feedback and reduced motion are app preferences constrained by system accessibility. */
val FeedbackEnabled=staticCompositionLocalOf{true}

/** Only presentation preferences; reader and library use their existing persistence. */
class Appearance(context:Context) {
    private val prefs=context.getSharedPreferences("display",Context.MODE_PRIVATE)
    // 0 uses the existing dark flag, 1 follows system, 2 pure black.
    var theme by mutableIntStateOf(prefs.getInt("appearance_theme",1).coerceIn(0,2))
        private set
    // 0 = optical + blur, 1 = blur only, 2 = static tint.
    var quality by mutableIntStateOf(prefs.getInt("appearance_quality",0).coerceIn(0,2))
        private set
    private fun readPalette()=paletteSelection(prefs.getInt("appearance_palette",PaletteDefault),prefs.getInt("appearance_customColor",DefaultCustomColor))
    var palette by mutableIntStateOf(readPalette().first)
        private set
    var customColor by mutableIntStateOf(readPalette().second)
        private set
    var compactDock by mutableStateOf(prefs.getBoolean("appearance_compact",true))
        private set
    // The original compact preference is retained so existing installations
    // keep their chosen scroll behavior. Independent search style is new.
    var mergedSearch by mutableStateOf(prefs.getBoolean("appearance_search_merged",false))
        private set
    fun selectMergedSearch(v:Boolean){mergedSearch=v;prefs.edit().putBoolean("appearance_search_merged",v).apply()}
    fun selectTheme(v:Int) { theme=v.coerceIn(0,2);prefs.edit().putInt("appearance_theme",theme).apply() }
    fun selectQuality(v:Int) {quality=v.coerceIn(0,2);prefs.edit().putInt("appearance_quality",quality).apply()}
    fun selectPalette(v:Int) {val normalized=paletteSelection(v,customColor);palette=normalized.first;customColor=normalized.second;prefs.edit().putInt("appearance_palette",palette).putInt("appearance_customColor",customColor).apply()}
    fun selectCustomColor(color:Int) {customColor=color or 0xff000000.toInt();palette=PaletteCustom;prefs.edit().putInt("appearance_palette",palette).putInt("appearance_customColor",customColor).apply()}
    fun selectCompact(v:Boolean){compactDock=v;prefs.edit().putBoolean("appearance_compact",v).apply()}
    fun reload(){
        theme=prefs.getInt("appearance_theme",1).coerceIn(0,2)
        quality=prefs.getInt("appearance_quality",0).coerceIn(0,2)
        readPalette().let{palette=it.first;customColor=it.second}
        compactDock=prefs.getBoolean("appearance_compact",true)
        mergedSearch=prefs.getBoolean("appearance_search_merged",false)
    }
    private val sampled=linkedMapOf<String,String>()
    // Compose observes only the tone of the active book, not a separate image request.
    private val tones=mutableStateMapOf<String,CoverTone>()
    // Only the theme's active target may mutate observable tones; scrolling
    // through unrelated cover thumbnails must not recompose the root palette.
    private var coverTarget:String?=null
    fun setCoverTarget(bookId:String?){coverTarget=bookId}
    fun shouldSampleCover(bookId:String)=palette==PaletteCover&&bookId==coverTarget
    fun hasCoverSample(bookId:String,model:String):Boolean = sampled[bookId]==model
    fun recordCover(bookId:String,model:String,drawable:Drawable) {
        if(!shouldSampleCover(bookId) || model.isBlank() || sampled[bookId]==model)return
        val bitmap=(drawable as? BitmapDrawable)?.bitmap ?: return
        if(bitmap.width<2 || bitmap.height<2 || bitmap.config==Bitmap.Config.HARDWARE)return
        // 16x16 samples from a decoded drawable; no duplicate request, downscale,
        // disk write, or iteration over the full cover pixels.
        val pixels=runCatching {
            IntArray(256){i->bitmap.getPixel((bitmap.width-1)*(i%16)/15,(bitmap.height-1)*(i/16)/15)}
        }.getOrNull()?:return
        val tone=sampledCoverTone(pixels)
        sampled.remove(bookId)
        sampled[bookId]=model
        if(tone==null)tones.remove(bookId) else tones[bookId]=tone
        if(sampled.size>160){
            val old=sampled.keys.firstOrNull{it!=bookId}
            if(old!=null){sampled.remove(old);tones.remove(old)}
        }
    }
    fun primary(dark:Boolean,bookId:String?=null):Color = when(palette){
        PaletteCover -> bookId?.let{tones[it]}?.let{Color(coverAccent(it,dark))}
            ?: if(dark) Color(0xffffa6a3) else Color(0xffa33b4d)
        PaletteCustom -> Color(accessibleAccent(customColor,dark))
        else -> if(dark) Color(0xffe4e4e4) else Color(0xff242424)
    }
    /** Controls on dark reader glass need the light counterpart even in light app mode. */
    fun readerAccent(bookId:String):Color = primary(true,bookId)
}

class Main : ComponentActivity() {
    lateinit var lib: Library
    lateinit var appearance: Appearance
    val keys = MutableSharedFlow<Int>(extraBufferCapacity = 5)
    lateinit var images: ImageLoader
    private var displayDark=false
    private var readerBarsLight: Boolean? = null
    private var lastBarVisibility: Boolean? = null
    private var lastStatusVisibility: Boolean? = null
    private var lastBarLight: Boolean? = null
    private var lastKeepAwake: Boolean? = null
    private var systemReducedMotion by mutableStateOf(!ValueAnimator.areAnimatorsEnabled())
    private val motionObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            systemReducedMotion = !ValueAnimator.areAnimatorsEnabled()
        }
    }
    private val capturedVolumeKeys = mutableSetOf<Int>()

    // Local crash receipt deliberately excludes messages, URLs, provider data and
    // user content; only exception types and our own stack locations are kept.
    fun diagnosticFile() = File(filesDir,"last-crash.txt")
    private fun installDiagnostics() {
        val previous=Thread.getDefaultUncaughtExceptionHandler()
        if(previous is MistCrashHandler)return
        Thread.setDefaultUncaughtExceptionHandler(MistCrashHandler(diagnosticFile(),previous))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isStatusBarContrastEnforced=false
        window.statusBarColor=android.graphics.Color.TRANSPARENT
        installDiagnostics()
        appearance=Appearance(this)
        val appContext=applicationContext
        configureNat64Prefix {
            val manager=appContext.getSystemService(ConnectivityManager::class.java)
            val prefix=manager?.let { cm -> cm.activeNetwork?.let { cm.getLinkProperties(it)?.nat64Prefix } }
            prefix?.takeIf { it.prefixLength==96 && it.address.address.size==16 }
                ?.address?.address?.copyOfRange(0,12)
        }
        images =
            ImageLoader.Builder(this)
                .okHttpClient(Network.client)
                .diskCache {
                    val mb=getSharedPreferences("display",Context.MODE_PRIVATE).getInt("cacheLimitMb",256).coerceIn(64,2048)
                    DiskCache.Builder().directory(cacheDir.resolve("image_cache"))
                        .maxSizeBytes((mb-rollingChapterBudgetMb(mb)).toLong()*1024L*1024L).build()
                }
                .components {
                    if (Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory())
                    else add(GifDecoder.Factory())
                }
                .build()
        lib = Library(this, lifecycleScope, savedInstanceState==null)
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, motionObserver)
        systemReducedMotion = !ValueAnimator.areAnimatorsEnabled()
        lib.reduce=systemReducedMotion||lib.reduceMotionPreference
        setContent {
            val d=when(appearance.theme){1->isSystemInDarkTheme();2->true;else->lib.dark}
            val pure=appearance.theme==2
            val reduced=systemReducedMotion||lib.reduceMotionPreference
            // The default/custom palette must not subscribe to recommendations,
            // history, or every loaded cover. Cover mode reuses the prepared hero
            // (stable for a selected source while that book remains available).
            val tintBook=if(appearance.palette==PaletteCover){
                val active=if(lib.screen==Screen.Detail||lib.screen==Screen.Reader)
                    lib.current.takeIf{lib.nativeResultAvailable(it)} else null
                val recent=lib.dockSpot?.book?.takeIf{!lib.incognito&&it.cover.isNotBlank()}
                active?.takeIf{it.cover.isNotBlank()||customCoverFile(lib,it.id)!=null}
                    ?:recent?:lib.discoveryPresentation.hero
            }else null
            // Decode a single selected cover, only if it is not already sampled.
            // No remote request in incognito, and never fetch artwork for a removed source.
            if(appearance.palette==PaletteCover){
                val tintPath=tintBook?.cover.orEmpty()
                val tintCustom=tintBook?.let{customCoverFile(lib,it.id)}
                LaunchedEffect(appearance.palette,tintBook?.id,tintPath,tintCustom,lib.ready,lib.incognito) {
                    val b=tintBook ?: return@LaunchedEffect
                    val model=tintCustom?.name?:tintPath
                    if(appearance.palette!=PaletteCover || !lib.ready||lib.incognito||appearance.hasCoverSample(b.id,model))return@LaunchedEffect
                    if(tintCustom==null&&!tintPath.startsWith("/img?")&&!tintPath.startsWith("/local/"))return@LaunchedEffect
                    if(tintCustom==null&&tintPath.startsWith("/img?")&&b.sid.isNotBlank()&&lib.providers.none{it.id==b.sid&&it.active})return@LaunchedEffect
                    val req=if(tintCustom!=null)ImageRequest.Builder(this@Main).data(tintCustom).allowHardware(false).size(96,96).build()
                        else request(lib,tintPath,allowRollingCache=false).newBuilder().size(96,96).build()
                    val result=images.execute(req) as? SuccessResult
                    if(result!=null)appearance.recordCover(b.id,model,result.drawable)
                }
            }
            val targetPrimary=appearance.primary(d,tintBook?.id)
            val primary by animateColorAsState(targetPrimary,if(reduced)snap()else tween(240),label="主题色")
            val softWhite = Color(0xfff8f8f8)
            val darkBase = if(pure) Color.Black else Color(0xff141414)
            val colors = remember(d,pure,primary){
                if (d)
                    darkColorScheme(
                        primary = primary, onPrimary = Color(0xff1b1b1b),
                        primaryContainer = lerp(darkBase,primary,.23f), onPrimaryContainer = primary,
                        secondary = primary, onSecondary = Color(0xff1b1b1b),
                        secondaryContainer = lerp(darkBase,primary,.17f), onSecondaryContainer = primary,
                        tertiary = lerp(primary,Color.White,.2f), tertiaryContainer = lerp(darkBase,primary,.15f),
                        background = darkBase,
                        surface = if(pure) Color(0xff131313) else Color(0xff212121),
                        surfaceVariant = Color(0xff303030),
                        surfaceContainerLowest=if(pure)Color.Black else Color(0xff151515),
                        surfaceContainerLow=Color(0xff1c1c1c), surfaceContainer=Color(0xff222222),
                        surfaceContainerHigh=Color(0xff2b2b2b), surfaceContainerHighest=Color(0xff343434),
                        surfaceTint=Color.Transparent,
                        onSurface = Color(0xfff0f0f0),
                        onBackground = Color(0xfff0f0f0),
                        onSurfaceVariant = Color(0xffbdbdbd),
                        outline=Color(0xff757575), outlineVariant=Color(0xff404040),
                    )
                else
                    lightColorScheme(
                        primary = primary, onPrimary = Color.White,
                        primaryContainer=lerp(softWhite,primary,.14f), onPrimaryContainer=primary,
                        secondary=primary, onSecondary=Color.White,
                        secondaryContainer=lerp(softWhite,primary,.1f), onSecondaryContainer=primary,
                        tertiary=lerp(primary,Color(0xff515151),.2f), tertiaryContainer=lerp(softWhite,primary,.08f),
                        background = softWhite,
                        surface = Color.White,
                        surfaceVariant = Color(0xffeeeeef),
                        surfaceContainerLowest=Color.White, surfaceContainerLow=Color(0xfff9f9f9),
                        surfaceContainer=Color(0xfff5f5f5), surfaceContainerHigh=Color(0xffefefef),
                        surfaceContainerHighest=Color(0xffe8e8e8), surfaceTint=Color.Transparent,
                        onSurface = Color(0xff212121),
                        onBackground=Color(0xff212121),
                        onSurfaceVariant = Color(0xff646464),
                        outline=Color(0xff929292), outlineVariant=Color(0xffdddddd),
                    )
            }
            val composeView=LocalView.current
            SideEffect {
                appearance.setCoverTarget(tintBook?.id)
                composeView.isHapticFeedbackEnabled=lib.touch
                if(lib.reduce!=reduced) lib.reduce=reduced
                window.decorView.isHapticFeedbackEnabled=lib.touch
                // Standard feedback never bypasses the OS setting.
                if(displayDark!=d) {displayDark=d;bars()}
                if(appearance.theme!=0 && lib.dark!=d) lib.dark=d
            }
            // Android's default stretch effect can redraw captured glass layers on every
            // edge frame. Keep ordinary page/navigation motion, but remove edge stretch.
            CompositionLocalProvider(ReduceMotion provides reduced, FeedbackEnabled provides lib.touch, LocalOverscrollConfiguration provides null) {
                MaterialTheme(colorScheme = colors) { Root(lib) }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.action == KeyEvent.ACTION_UP && capturedVolumeKeys.remove(key)) return true
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (key in capturedVolumeKeys) return true
                if (::lib.isInitialized && lib.screen == Screen.Reader && lib.readerVolumePaging &&
                    lib.sheet.isEmpty() && !lib.busy && lib.error.isEmpty() &&
                    lib.pages.isNotEmpty() && keys.subscriptionCount.value > 0 &&
                    event.repeatCount == 0 &&
                    keys.tryEmit(if (key == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)) {
                    capturedVolumeKeys.add(key)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    fun setReaderBarsLight(light: Boolean?) {
        if (readerBarsLight == light) return
        readerBarsLight = light
        if (::lib.isInitialized && lib.screen == Screen.Reader) bars()
    }

    /**
     * Update system chrome only when its desired state actually changes.
     * Rewriting the Window attributes on every route/reader brightness event
     * forces a relayout and can expose an intermediate decor background.
     */
    fun bars(force:Boolean=false) {
        if (!::lib.isInitialized) return
        val read = lib.screen == Screen.Reader
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (!read) readerBarsLight = null
        // Reader sets its contrast directly from the painted page; the
        // initial value uses its configured background, not the previous tab.
        val lightIconsBackground = if (read) readerBarsLight ?: (readerState(lib).profile.background == 1) else !displayDark
        if (force || lastBarLight != lightIconsBackground) {
            controller.isAppearanceLightStatusBars = lightIconsBackground
            controller.isAppearanceLightNavigationBars = lightIconsBackground
            lastBarLight = lightIconsBackground
        }
        val hide = read
        val statusVisible=!read||lib.readerShowStatusBar
        if (force || lastBarVisibility != hide || lastStatusVisibility != statusVisible) {
            // Reader stays edge-to-edge but keeps the real status bar (time, signal, battery).
            if (hide) {
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if(statusVisible)controller.show(WindowInsetsCompat.Type.statusBars())
                else controller.hide(WindowInsetsCompat.Type.statusBars())
                controller.hide(WindowInsetsCompat.Type.navigationBars())
            } else {
                // Leave transient immersive behavior before restoring both system bars.
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                controller.show(WindowInsetsCompat.Type.systemBars())
                // A reader disposal and the Home draw can occur in one frame. Reassert on
                // the next decor frame only if the destination still isn't the reader.
                window.decorView.postOnAnimation {
                    if (::lib.isInitialized && lib.screen != Screen.Reader && window.decorView.isAttachedToWindow) {
                        // API 34+; explicitly refresh decor insets after the reader's edge-to-edge frame.
                        window.insetsController?.show(WindowInsets.Type.systemBars())
                        window.decorView.requestApplyInsets()
                    }
                }
            }
            lastBarVisibility = hide
            lastStatusVisibility = statusVisible
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val attrs = window.attributes
            val cutout = if (Build.VERSION.SDK_INT >= 30) 3 else 1
            if (attrs.layoutInDisplayCutoutMode != cutout) {
                attrs.layoutInDisplayCutoutMode = cutout
                window.attributes = attrs
            }
        }
        val keep = read && lib.readerAlwaysOn
        if (force || lastKeepAwake != keep) {
            if (keep) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            lastKeepAwake = keep
        }
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && ::lib.isInitialized) {
            systemReducedMotion = !ValueAnimator.areAnimatorsEnabled()
            bars(force=true)
        }
    }

    override fun onStop() {
        if (::lib.isInitialized) {
            flushReaderProgress(lib)
            lib.flushHistory()
            if(isFinishing)lib.endReadingSession()
        }
        super.onStop()
    }

    override fun onDestroy() {
        runCatching { contentResolver.unregisterContentObserver(motionObserver) }
        if (::images.isInitialized) images.shutdown()
        super.onDestroy()
    }
}

private class MistCrashHandler(val file:File,val previous:Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread:Thread,error:Throwable){
        runCatching{
            val text=buildString {
                append("MistReader · ").append(System.currentTimeMillis()).append('\n')
                var cause:Throwable?=error
                repeat(5){
                    val e=cause?:return@repeat
                    append(e.javaClass.name).append('\n')
                    e.stackTrace.filter{it.className.startsWith("cn.mist.reader.")}.take(24).forEach{
                        append(it.className).append('.').append(it.methodName).append(':').append(it.lineNumber).append('\n')
                    }
                    cause=e.cause?.takeIf{it!==e}
                }
            }
            file.writeText(text)
        }
        previous?.uncaughtException(thread,error)
    }
}

@Composable
fun SystemDisplay(l: Library) {
    val reader = l.screen == Screen.Reader
    // Commit chrome with the same Composition transaction as the visible
    // screen, rather than launching a delayed show/hide on a later frame.
    SideEffect { l.host.bars() }
    val window = l.host.window
    var resumed by remember(l.host) {
        mutableStateOf(l.host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    fun setLevel(level: Float) {
        val attrs = window.attributes
        if (attrs.screenBrightness != level) {
            attrs.screenBrightness = level
            window.attributes = attrs
        }
    }
    DisposableEffect(l.host) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    resumed = false
                    setLevel(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
                }
                else -> Unit
            }
        }
        l.host.lifecycle.addObserver(observer)
        onDispose {
            l.host.lifecycle.removeObserver(observer)
            setLevel(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
        }
    }
    // Slider changes update the same window directly; no reset to system brightness
    // between values, and no hardware light listener.
    val brightness = if (reader && resumed && l.light == 2) l.manual.coerceIn(0.01f, 1f)
        else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
    SideEffect { setLevel(brightness) }
}
