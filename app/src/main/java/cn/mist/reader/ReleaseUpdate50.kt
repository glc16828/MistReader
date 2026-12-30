package cn.mist.reader

import com.google.gson.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val StableUpdatePackage50 = "cn.mist.reader.next.preview.stable"
internal const val ReleaseEndpoint50 = "https://api.github.com/repos/glc16828/MistReader/releases/latest"
internal const val ReleaseProject50 = "https://github.com/glc16828/MistReader"
private const val MAX_RELEASE_JSON = 1_000_000
internal const val MAX_RELEASE_APK50 = 128L * 1024 * 1024
private val releaseDigestPattern = Regex("^[0-9a-f]{64}$")
private val releaseIntegerPattern = Regex("^(0|[1-9][0-9]{0,9})$")
private val releaseVersionPattern = Regex("^(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})\\.(0|[1-9][0-9]{0,4})$")
private val releaseCdnHosts = setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com")

internal data class ReleaseVersion50(val major: Int, val minor: Int, val patch: Int): Comparable<ReleaseVersion50> {
    override fun compareTo(other: ReleaseVersion50): Int =
        compareValuesBy(this, other, {it.major}, {it.minor}, {it.patch})
    override fun toString()="$major.$minor.$patch"
    companion object {
        fun parse(text: String?): ReleaseVersion50? {
            val match=releaseVersionPattern.matchEntire(text.orEmpty())?:return null
            return ReleaseVersion50(match.groupValues[1].toInt(),match.groupValues[2].toInt(),match.groupValues[3].toInt())
        }
    }
}

internal data class ReleaseOffer50(
    val version: ReleaseVersion50, val url: String, val bytes: Long, val sha256: String
)

internal data class InstalledRelease50(
    val packageName: String, val versionName: String, val versionCode: Long, val signerDigests: Set<String>
)

internal data class ArchiveRelease50(
    val packageName: String, val versionName: String, val versionCode: Long, val signerDigests: Set<String>
)

internal class ReleaseUpdateFailure50(message: String): IOException(message)
private fun rejectUpdate(message:String):Nothing=throw ReleaseUpdateFailure50(message)

private fun JsonObject.releaseString(name:String): String? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
private fun JsonObject.releaseBool(name:String): Boolean? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
private fun JsonObject.releaseInt(name:String): Long? =
    get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.takeIf { releaseIntegerPattern.matches(it) }?.toLongOrNull()

internal fun stableUpdateAssetName50(version:ReleaseVersion50)="MistReader-${version}.apk"
internal fun stableUpdateAssetUrl50(version:ReleaseVersion50)="$ReleaseProject50/releases/download/v$version/${stableUpdateAssetName50(version)}"

private fun requireUpdateChannel(installed:InstalledRelease50){
    if(installed.packageName!=StableUpdatePackage50)rejectUpdate("当前为独立测试包，不支持正式版覆盖更新")
    if(ReleaseVersion50.parse(installed.versionName)==null||installed.versionCode<1||installed.signerDigests.isEmpty()||
        installed.signerDigests.any{!releaseDigestPattern.matches(it)})rejectUpdate("无法验证当前安装版本和签名")
}

/** GitHub-generated HTTPS metadata for exactly this repository's latest stable Release.
 * A missing/invalid release or an absent digest is NOT an up-to-date result. */
internal fun parseReleaseOffer50(json: String, installed:InstalledRelease50):ReleaseOffer50? {
    requireUpdateChannel(installed)
    if(json.length !in 2..MAX_RELEASE_JSON)rejectUpdate("发行版元数据超出限制")
    val raw=boundedStrictJson(json)?.takeIf{it.isJsonObject}?.asJsonObject?:rejectUpdate("发行版元数据无效")
    if(raw.releaseBool("draft")!=false||raw.releaseBool("prerelease")!=false)
        rejectUpdate("未找到正式发行版")
    val version=raw.releaseString("tag_name")?.takeIf{it.startsWith("v")}?.removePrefix("v")
        ?.let(ReleaseVersion50::parse)?:rejectUpdate("发行版版本号无效")
    if(raw.releaseString("html_url")!="$ReleaseProject50/releases/tag/v$version")
        rejectUpdate("发行版仓库不匹配")
    val current=ReleaseVersion50.parse(installed.versionName)!!
    if(version<=current)return null
    val all=raw.get("assets")?.takeIf{it.isJsonArray}?.asJsonArray?:rejectUpdate("发行版缺少安装包")
    val names=all.mapNotNull{it.takeIf { item->item.isJsonObject }?.asJsonObject}
        .filter{it.releaseString("name")==stableUpdateAssetName50(version)}
    val asset=names.singleOrNull()?:rejectUpdate("未找到唯一官方安装包")
    if(asset.releaseString("state")!="uploaded")rejectUpdate("安装包尚未发布")
    val size=asset.releaseInt("size")?.takeIf{it in 1..MAX_RELEASE_APK50}?:rejectUpdate("安装包大小无效")
    val digest=asset.releaseString("digest")?.takeIf{it.startsWith("sha256:")}?.removePrefix("sha256:")
        ?.takeIf(releaseDigestPattern::matches)?:rejectUpdate("安装包缺少有效的 SHA-256 校验")
    val url=asset.releaseString("browser_download_url")?.takeIf{it==stableUpdateAssetUrl50(version)}
        ?:rejectUpdate("安装包地址不匹配")
    return ReleaseOffer50(version,url,size,digest)
}

private fun validOffer50(offer:ReleaseOffer50)=offer.url==stableUpdateAssetUrl50(offer.version)&&
    offer.bytes in 1..MAX_RELEASE_APK50&&releaseDigestPattern.matches(offer.sha256)

internal fun validateArchiveIdentity50(offer:ReleaseOffer50, current:InstalledRelease50, incoming:ArchiveRelease50) {
    requireUpdateChannel(current)
    if(!validOffer50(offer)||offer.version<=ReleaseVersion50.parse(current.versionName)!!)
        rejectUpdate("安装包不是较新的正式发行版")
    if(incoming.packageName!=current.packageName||incoming.packageName!=StableUpdatePackage50)
        rejectUpdate("安装包与当前应用包名不一致")
    if(incoming.versionName!=offer.version.toString()||incoming.versionCode<=current.versionCode)
        rejectUpdate("安装包版本不匹配或不允许降级")
    if(incoming.signerDigests.isEmpty()||incoming.signerDigests!=current.signerDigests)
        rejectUpdate("安装包签名与当前应用不一致")
}

internal fun releaseSha25650(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString(""){ "%02x".format(it.toInt() and 0xff) }

private fun MessageDigest.releaseHex():String=digest().joinToString(""){"%02x".format(it.toInt() and 0xff)}

/** Reject DNS/IP literal URLs, credentials, non-default port, fragments, arbitrary redirects.
 * CDN signed query strings are acceptable only after observing an HTTPS redirect from the
 * canonical Release asset URL. Never forward API headers/credentials to any redirect. */
internal fun validReleaseRedirect50(from: HttpUrl, target:HttpUrl):Boolean =
    from.scheme=="https"&&(from.host=="github.com"||from.host in releaseCdnHosts)&&
    target.scheme=="https"&&target.host in releaseCdnHosts&&target.port==443&&
    target.username.isEmpty()&&target.password.isEmpty()&&target.fragment==null

internal fun copyAndVerifyRelease50(input:InputStream, out:File, offer:ReleaseOffer50,
                                    active:()->Boolean={true}, progress:(Int)->Unit={}) {
    if(!validOffer50(offer))rejectUpdate("安装包元数据无效")
    val digest=MessageDigest.getInstance("SHA-256")
    var count=0L
    var last=-1
    val buf=ByteArray(64*1024)
    try{
        FileOutputStream(out).use { output ->
            while(true){
                if(!active())throw java.util.concurrent.CancellationException("更新已取消")
                val read=input.read(buf)
                if(read<0)break
                if(read==0)continue
                count+=read
                if(count>offer.bytes||count>MAX_RELEASE_APK50)rejectUpdate("安装包大小校验失败")
                digest.update(buf,0,read)
                output.write(buf,0,read)
                val pct=(count*100/offer.bytes).toInt().coerceAtMost(99)
                if(last!=pct){last=pct;progress(pct)}
            }
            output.fd.sync()
        }
        if(count!=offer.bytes||digest.releaseHex()!=offer.sha256)rejectUpdate("安装包完整性校验失败")
        if(!active())throw java.util.concurrent.CancellationException("更新已取消")
        progress(100)
    }catch(e:Exception){out.delete();throw e}
}

/** Recheck integrity just before PackageInstaller sees the private content URI. */
internal fun recheckReleaseFile50(file:File,offer:ReleaseOffer50,active:()->Boolean={true}){
    if(!validOffer50(offer)||!file.isFile||file.length()!=offer.bytes)rejectUpdate("已缓存的安装包缺失或大小不匹配")
    val digest=MessageDigest.getInstance("SHA-256")
    var count=0L
    file.inputStream().use{ input->
        val buf=ByteArray(64*1024)
        while(true){
            if(!active())throw java.util.concurrent.CancellationException("更新已取消")
            val n=input.read(buf)
            if(n<0)break
            count+=n
            if(count>offer.bytes)rejectUpdate("安装包完整性校验失败")
            digest.update(buf,0,n)
        }
    }
    if(count!=offer.bytes||digest.releaseHex()!=offer.sha256)rejectUpdate("安装包完整性校验失败")
}

private fun fetchReleaseText50(response:Response):String {
    val body=response.body?:rejectUpdate("发行版响应为空")
    if(body.contentLength()>MAX_RELEASE_JSON)rejectUpdate("发行版响应超出限制")
    val bytes=body.byteStream().use { input->
        val result=java.io.ByteArrayOutputStream()
        val buffer=ByteArray(8192)
        while(true){
            val n=input.read(buffer)
            if(n<0)break
            if(n+result.size()>MAX_RELEASE_JSON)rejectUpdate("发行版响应超出限制")
            result.write(buffer,0,n)
        }
        result.toByteArray()
    }
    return try{Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()}
    catch(_:Exception){rejectUpdate("发行版响应编码无效")}
}

/** Dedicated release-only client. Callback lifetime tied to the user-visible operation.
 * Never reuse source headers/cookies, never permit automatic redirect/downgrade. */
internal class ReleaseTransport50(baseClient:OkHttpClient=OkHttpClient()) {
    private val client=baseClient.newBuilder().followRedirects(false).followSslRedirects(false)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES).authenticator(okhttp3.Authenticator.NONE)
        .proxyAuthenticator(okhttp3.Authenticator.NONE).connectTimeout(15,TimeUnit.SECONDS)
        .readTimeout(30,TimeUnit.SECONDS).callTimeout(180,TimeUnit.SECONDS).build()

    private suspend fun <T> request(request:Request, consume:(Response,()->Boolean)->T):T =
        suspendCancellableCoroutine { continuation->
            val call=client.newCall(request)
            continuation.invokeOnCancellation{call.cancel()}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException){
                    if(continuation.isActive)continuation.resumeWithException(e)
                }
                override fun onResponse(call:Call,response:Response){
                    try{
                        response.use{
                            if(!continuation.isActive)return
                            val value=consume(it){continuation.isActive}
                            if(continuation.isActive)continuation.resume(value)
                        }
                    }catch(e:Exception){if(continuation.isActive)continuation.resumeWithException(e)}
                }
            })
        }

    suspend fun check(installed:InstalledRelease50):ReleaseOffer50? {
        requireUpdateChannel(installed)
        return request(Request.Builder().url(ReleaseEndpoint50)
            .header("Accept","application/vnd.github+json").header("X-GitHub-Api-Version","2022-11-28")
            .header("User-Agent","MistReader-updater").build()) { response,_->
            when(response.code){
                404->rejectUpdate("暂未发布正式版本")
                403,429->rejectUpdate("GitHub 访问受限或请求过多，请稍后重试")
                200->parseReleaseOffer50(fetchReleaseText50(response),installed)
                else->rejectUpdate("检查更新失败（HTTP ${response.code}）")
            }
        }
    }

    suspend fun download(offer:ReleaseOffer50, file:File, progress:(Int)->Unit) {
        if(!validOffer50(offer))rejectUpdate("安装包元数据无效")
        var url=offer.url.toHttpUrl()
        val seen=mutableSetOf<HttpUrl>()
        repeat(5){
            if(!seen.add(url))rejectUpdate("安装包下载发生循环跳转")
            val next=request(Request.Builder().url(url)
                .header("User-Agent","MistReader-updater").header("Accept-Encoding","identity").build()){response,active->
                when(response.code){
                    301,302,303,307,308->{
                        val redirect=response.header("Location")?.let(response.request.url::resolve)
                            ?:rejectUpdate("安装包跳转地址无效")
                        if(!validReleaseRedirect50(url,redirect))rejectUpdate("安装包跳转地址不受信任")
                        redirect
                    }
                    200->{
                        val body=response.body?:rejectUpdate("安装包响应为空")
                        if(body.contentLength()>=0&&body.contentLength()!=offer.bytes)rejectUpdate("安装包大小校验失败")
                        body.byteStream().use{copyAndVerifyRelease50(it,file,offer,active,progress)}
                        null
                    }
                    else->rejectUpdate("安装包下载失败（HTTP ${response.code}）")
                }
            }
            if(next==null)return
            url=next
        }
        rejectUpdate("安装包跳转次数过多")
    }
}
