package cn.mist.reader

import kotlin.math.*

internal const val PaletteCover = 8
internal const val PaletteMonet = 9
internal const val PaletteCustom = 10
internal const val PaletteDefault = 7
internal val DefaultCustomColor=0xffa33b4d.toInt()

/** Old named presets become editable custom colors, not unrelated reset colors. */
internal fun paletteSelection(raw:Int,stored:Int=DefaultCustomColor):Pair<Int,Int> {
    val former=listOf(0xffa33b4d,0xff3a63b7,0xff477d65,0xff7154b4,0xff925621,0xff216f77,0xff9b476b)
    return when(raw){
        in 0..6 -> PaletteCustom to former[raw].toInt()
        PaletteCover -> PaletteCover to stored
        PaletteCustom -> PaletteCustom to (stored or 0xff000000.toInt())
        else -> PaletteDefault to stored
    }
}
internal fun parseCustomAccent(value:String):Int? = value.trim().removePrefix("#")
    .takeIf{it.matches(Regex("[0-9a-fA-F]{6}"))}?.toIntOrNull(16)?.or(0xff000000.toInt())

internal data class CoverTone(val hue:Float,val saturation:Float)

private data class HueVotes(var weight:Double=0.0,var sin:Double=0.0,var cos:Double=0.0,var saturation:Double=0.0)

/** Prefer a representative *colored* region over black ink and white gutters.
 * Input is a small uniform grid from an already-decoded cover, not a new network request. */
internal fun sampledCoverTone(pixels:IntArray):CoverTone? {
    val bins=List(18){HueVotes()}
    for(pixel in pixels) {
        if((pixel ushr 24)<220)continue
        val r=(pixel shr 16 and 255)/255f;val g=(pixel shr 8 and 255)/255f;val b=(pixel and 255)/255f
        val high=maxOf(r,g,b); val low=minOf(r,g,b);val range=high-low
        if(high<.19f || range<.11f)continue
        val s=range/high
        val hue=((60f*when(high){r->(g-b)/range;g->(b-r)/range+2f;else->(r-g)/range+4f})+360f)%360f
        val bin=bins[(hue/20).toInt().coerceIn(0,bins.lastIndex)]
        val w=(.35+.65*s)*(.55+.45*high)
        val radians=Math.toRadians(hue.toDouble())
        bin.weight+=w;bin.sin+=kotlin.math.sin(radians)*w;bin.cos+=kotlin.math.cos(radians)*w;bin.saturation+=s*w
    }
    val best=bins.indices.maxByOrNull { index ->
        bins[index].weight+.5*(bins[(index+1)%bins.size].weight+bins[(index+bins.size-1)%bins.size].weight)
    } ?: return null
    val cluster=listOf(bins[(best+bins.size-1)%bins.size],bins[best],bins[(best+1)%bins.size])
    val w=cluster.sumOf{it.weight}
    if(w<maxOf(2.0,pixels.size*.018))return null
    val angle=(Math.toDegrees(atan2(cluster.sumOf{it.sin},cluster.sumOf{it.cos}))+360.0)%360.0
    return CoverTone(angle.toFloat(),(cluster.sumOf{it.saturation}/w).toFloat().coerceIn(0f,1f))
}

private fun hsl(h:Float,s:Float,l:Float):Int {
    val c=(1f-abs(2f*l-1f))*s
    val x=c*(1f-abs((h/60f)%2f-1f))
    val m=l-c/2f
    val (r,g,b)=when((h/60).toInt().coerceIn(0,5)) {
        0->Triple(c,x,0f);1->Triple(x,c,0f);2->Triple(0f,c,x)
        3->Triple(0f,x,c);4->Triple(x,0f,c);else->Triple(c,0f,x)
    }
    fun byte(v:Float)=((v+m)*255).roundToInt().coerceIn(0,255)
    return 0xff000000.toInt() or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
}

private fun rgbMix(a:Int,b:Int,p:Float):Int {
    fun c(shift:Int):Int = (((a shr shift and 255)*(1-p))+(b shr shift and 255)*p).roundToInt()
    return 0xff000000.toInt() or (c(16) shl 16) or (c(8) shl 8) or c(0)
}
internal fun contrastRatio(a:Int,b:Int):Double {
    fun luminance(c:Int):Double {
        fun line(v:Int):Double { val s=v/255.0;return if(s<=.04045)s/12.92 else ((s+.055)/1.055).pow(2.4) }
        return .2126*line(c shr 16 and 255)+.7152*line(c shr 8 and 255)+.0722*line(c and 255)
    }
    val x=luminance(a);val y=luminance(b)
    return (maxOf(x,y)+.05)/(minOf(x,y)+.05)
}

/** Keep accent labels readable over neutral and tinted glass, in both modes. */
internal fun accessibleAccent(color:Int,dark:Boolean):Int {
    val backdrop=if(dark)0xff303030.toInt() else 0xfff8f8f8.toInt()
    val text=if(dark)0xff1b1b1b.toInt() else 0xffffffff.toInt()
    val target=if(dark)0xffffffff.toInt() else 0xff000000.toInt()
    var result=color
    repeat(21){step->
        result=rgbMix(color,target,step/20f)
        val tinted=rgbMix(backdrop,result,if(dark).17f else .14f)
        if(contrastRatio(result,backdrop)>=4.5 && contrastRatio(result,text)>=4.5 &&
            contrastRatio(result,tinted)>=4.5)return result
    }
    return result
}

internal fun coverAccent(tone:CoverTone,dark:Boolean):Int =
    accessibleAccent(hsl(tone.hue,(.29f+.46f*tone.saturation).coerceIn(.40f,.70f),if(dark).74f else .39f),dark)
