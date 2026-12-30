package cn.mist.reader

import com.google.gson.JsonObject
import com.google.gson.JsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.io.File

class ReleaseUpdate50Test {
    private val payload="synthetic APK bytes, not an actual package".toByteArray()
    private val version=ReleaseVersion50(5,1,0)
    private val cert=releaseSha25650("test installed signing certificate".toByteArray())
    private val current=InstalledRelease50(StableUpdatePackage50,"5.0.0",23,setOf(cert))
    private val offer=ReleaseOffer50(version,stableUpdateAssetUrl50(version),payload.size.toLong(),releaseSha25650(payload))
    private val archive=ArchiveRelease50(StableUpdatePackage50,version.toString(),24,setOf(cert))
    private fun release():JsonObject=JsonObject().apply{
        addProperty("draft",false)
        addProperty("prerelease",false)
        addProperty("tag_name","v$version")
        addProperty("html_url","$ReleaseProject50/releases/tag/v$version")
        add("assets",JsonArray().apply{
            add(JsonObject().apply{
                addProperty("name",stableUpdateAssetName50(version))
                addProperty("state","uploaded")
                addProperty("size",offer.bytes)
                addProperty("digest","sha256:${offer.sha256}")
                addProperty("browser_download_url",offer.url)
            })
        })
    }
    private fun JsonObject.asset()=getAsJsonArray("assets")[0].asJsonObject
    private fun reject(block:()->Unit){try{block();fail("Expected release validation failure")}catch(_:ReleaseUpdateFailure50){}}

    @Test fun stableLatestSelectsCanonicalAssetAndNumericVersion(){
        assertEquals(offer,parseReleaseOffer50(release().toString(),current))
        assertTrue(ReleaseVersion50.parse("5.12.0")!!>ReleaseVersion50.parse("5.2.9")!!)
        assertNull(ReleaseVersion50.parse("5.0.0-preview"))
        assertNull(ReleaseVersion50.parse("99999999.0.0"))
        assertNull(parseReleaseOffer50(release().toString(),current.copy(versionName="5.1.0",versionCode=24)))
        assertNull(parseReleaseOffer50(release().toString(),current.copy(versionName="6.0.0",versionCode=25)))
        reject{parseReleaseOffer50(release().toString(),current.copy(packageName="cn.mist.reader.next.preview"))}
    }

    @Test fun draftPrereleaseUnknownRepoAndWrongAssetUrlFailClosed(){
        reject{parseReleaseOffer50(release().apply{addProperty("draft",true)}.toString(),current)}
        reject{parseReleaseOffer50(release().apply{addProperty("prerelease",true)}.toString(),current)}
        reject{parseReleaseOffer50(release().apply{addProperty("html_url","https://github.com/other/MistReader/releases/tag/v$version")}.toString(),current)}
        for(url in listOf("http://github.com/glc16828/MistReader/releases/download/v$version/MistReader-$version.apk",
            "https://github.com.evil.invalid/MistReader-$version.apk","https://github.com@evil.invalid/MistReader-$version.apk",
            offer.url+"?token=fake",offer.url+"/other")){
            reject{parseReleaseOffer50(release().apply{asset().addProperty("browser_download_url",url)}.toString(),current)}
        }
        reject{parseReleaseOffer50(release().apply{asset().addProperty("state","new")}.toString(),current)}
    }

    @Test fun invalidDigestSizeDuplicateAssetAndDuplicateJsonFieldsReject(){
        for(value in listOf("md5:abc","sha256:abc","sha256:"+"g".repeat(64),"")){
            reject{parseReleaseOffer50(release().apply{asset().addProperty("digest",value)}.toString(),current)}
        }
        reject{parseReleaseOffer50(release().apply{asset().remove("digest")}.toString(),current)}
        reject{parseReleaseOffer50(release().apply{asset().addProperty("size","123")}.toString(),current)}
        reject{parseReleaseOffer50(release().apply{asset().addProperty("size",MAX_RELEASE_APK50+1)}.toString(),current)}
        reject{parseReleaseOffer50(release().apply{getAsJsonArray("assets").add(asset().deepCopy())}.toString(),current)}
        reject{parseReleaseOffer50(release().toString().replace("\"draft\":false","\"draft\":true,\"draft\":false"),current)}
    }

    @Test fun apkIdentityRequiresExactPackageVersionIncreaseAndSignerSet(){
        validateArchiveIdentity50(offer,current,archive)
        for(bad in listOf(archive.copy(packageName="cn.mist.reader.next"),
            archive.copy(versionName="5.1.1"),archive.copy(versionCode=23),archive.copy(versionCode=22),
            archive.copy(signerDigests=emptySet()),archive.copy(signerDigests=setOf("0".repeat(64))),
            archive.copy(signerDigests=setOf(cert,"0".repeat(64))))){
            reject{validateArchiveIdentity50(offer,current,bad)}
        }
        reject{validateArchiveIdentity50(offer,current.copy(versionName="6.0.0"),archive)}
        reject{validateArchiveIdentity50(offer,current.copy(signerDigests=emptySet()),archive)}
    }

    @Test fun streamingDigestAndLengthProtectCacheAndInstallRecheck(){
        val file=File.createTempFile("release50-",".apk")
        try{
            var percent=0
            copyAndVerifyRelease50(payload.inputStream(),file,offer,progress={percent=it})
            assertEquals(100,percent)
            assertArrayEquals(payload,file.readBytes())
            recheckReleaseFile50(file,offer)
            file.writeBytes(payload.map{(it.toInt() xor 1).toByte()}.toByteArray())
            reject{recheckReleaseFile50(file,offer)}
            reject{copyAndVerifyRelease50(payload.inputStream(),file,offer.copy(sha256="0".repeat(64)))}
            assertFalse(file.exists())
            reject{copyAndVerifyRelease50((payload+byteArrayOf(1)).inputStream(),file,offer)}
            assertFalse(file.exists())
            reject{copyAndVerifyRelease50(payload.copyOf(payload.size-1).inputStream(),file,offer)}
            assertFalse(file.exists())
            try{
                copyAndVerifyRelease50(payload.inputStream(),file,offer,active={false})
                fail("Cancellation expected")
            }catch(_:java.util.concurrent.CancellationException){}
            assertFalse(file.exists())
        }finally{file.delete()}
    }

    @Test fun redirectAllowsOnlyKnownHttpsReleaseCdn(){
        val initial=offer.url.toHttpUrl()
        val valid="https://release-assets.githubusercontent.com/object?signature=synthetic".toHttpUrl()
        assertTrue(validReleaseRedirect50(initial,valid))
        assertTrue(validReleaseRedirect50(valid,"https://objects.githubusercontent.com/blob/object".toHttpUrl()))
        for(url in listOf("http://release-assets.githubusercontent.com/object",
            "https://release-assets.githubusercontent.com.evil.invalid/object",
            "https://github.com/other/repo/releases/download/v5.1.0/other.apk",
            "https://user:secret@release-assets.githubusercontent.com/object",
            "https://release-assets.githubusercontent.com:8080/object",
            "https://release-assets.githubusercontent.com/object#anchor",
            "https://127.0.0.1/object")){
            assertFalse(url,validReleaseRedirect50(initial,url.toHttpUrl()))
        }
    }

    @Test fun mockedGithubCheckAndCdnTransferOnlyUseExplicitRequests()=runBlocking{
        val calls=mutableListOf<String>()
        val client=OkHttpClient.Builder().addInterceptor { chain->
            val req=chain.request()
            calls+=req.url.toString()
            val builder=Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
            when(calls.size){
                1->{
                    assertEquals(ReleaseEndpoint50,req.url.toString())
                    assertEquals("application/vnd.github+json",req.header("Accept"))
                    builder.code(200).message("OK").body(release().toString().toResponseBody()).build()
                }
                2->{
                    assertEquals(offer.url,req.url.toString())
                    assertNull(req.header("X-GitHub-Api-Version"))
                    builder.code(302).message("Found")
                        .header("Location","https://release-assets.githubusercontent.com/fixture?signature=synthetic")
                        .body(ByteArray(0).toResponseBody()).build()
                }
                else->{
                    assertEquals("release-assets.githubusercontent.com",req.url.host)
                    assertNull(req.header("Authorization"))
                    builder.code(200).message("OK").body(payload.toResponseBody()).build()
                }
            }
        }.build()
        val transport=ReleaseTransport50(client)
        assertTrue(calls.isEmpty())
        assertEquals(offer,transport.check(current))
        val file=File.createTempFile("release50-",".apk")
        try{
            transport.download(offer,file){}
            assertArrayEquals(payload,file.readBytes())
            assertEquals(3,calls.size)
        }finally{file.delete()}
    }

    @Test fun mockedCheckFailureAndCrossHostRedirectNeverReachInstaller()=runBlocking{
        val client=OkHttpClient.Builder().addInterceptor{chain->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(404).message("Not Found").body(ByteArray(0).toResponseBody()).build()
        }.build()
        try{ReleaseTransport50(client).check(current);fail("Missing release is not up-to-date")}
        catch(_:ReleaseUpdateFailure50){}
        var count=0
        val outside=OkHttpClient.Builder().addInterceptor{chain->
            count++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(302).message("Found").header("Location","https://outside.invalid/other.apk")
                .body(ByteArray(0).toResponseBody()).build()
        }.build()
        val file=File.createTempFile("release50-",".apk")
        try{
            try{ReleaseTransport50(outside).download(offer,file){};fail("Unsafe redirect accepted")}
            catch(_:ReleaseUpdateFailure50){}
            assertEquals(1,count)
            assertEquals(0L,file.length())
        }finally{file.delete()}
    }
}
