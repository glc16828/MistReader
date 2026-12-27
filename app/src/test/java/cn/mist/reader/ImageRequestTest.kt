package cn.mist.reader

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class ImageRequestTest {
    private val address = "https://img.invalid/page.jpg?q=1&size=2"
    private val page = "https://comic.invalid/chapter?id=1"

    @Test fun metadataRoundTripsAndLegacyReferencesSurvive() {
        val packed = imagePath(address, page, linkedMapOf(
            "user-agent" to "Mist test/1.0", "Accept" to "image/webp,image/png,*/*;q=0.8",
            "accept-language" to "zh-CN", "Sec-CH-UA-Platform" to "\"Android\"",
            "version" to "3.1.2", "Accept-Encoding" to "gzip", "Cookie" to "secret",
            "Authorization" to "private", "X-Api-Key" to "private", "Host" to "evil.invalid",
        ))
        val request = Network.imageRequest(packed)
        assertEquals(address, request.url.toString())
        assertEquals(page, request.header("Referer"))
        assertEquals("Mist test/1.0", request.header("User-Agent"))
        assertEquals("image/webp,image/png,*/*;q=0.8", request.header("Accept"))
        assertEquals("zh-CN", request.header("Accept-Language"))
        assertEquals("\"Android\"", request.header("Sec-CH-UA-Platform"))
        assertEquals("3.1.2", request.header("version"))
        assertNull(request.header("Accept-Encoding"))
        for(name in listOf("Cookie", "Authorization", "Host", "X-Api-Key")) assertNull(request.header(name))
        assertFalse(packed.contains("secret"))
        assertFalse(packed.contains("private"))

        val legacy = Network.imageRequest("/img?url=${encode(address)}&ref=${encode(page)}")
        assertEquals(address, legacy.url.toString())
        assertEquals(page, legacy.header("Referer"))
        assertNull(legacy.header("User-Agent"))
    }

    @Test fun providerImageRulesCarryTheResolvedHeaders() {
        val provider = Provider(mapOf("bookSourceUrl" to "https://comic.invalid", "httpUserAgent" to "Mist image test"))
        val path = Network.picture(provider, page, "//img.invalid/a.jpg", "img@src@Header:{Referer:thisPage,\"Accept-Language\":\"zh-CN\",Cookie:private}")
        val request = Network.imageRequest(path)
        assertEquals("https://img.invalid/a.jpg", request.url.toString())
        assertEquals(page, request.header("Referer"))
        assertEquals("Mist image test", request.header("User-Agent"))
        assertEquals("zh-CN", request.header("Accept-Language"))
        assertNull(request.header("Cookie"))
        val hostRef = Network.imageRequest(Network.picture(provider, page, address, "img@src@Header:{Referer:host}"))
        assertEquals("https://comic.invalid", hostRef.header("Referer"))
    }

    @Test fun restoredMetadataIsRevalidated() {
        val metadata = """{"referer":"http://127.0.0.1","Cookie":"c", "Host":"evil.invalid", "User-Agent":"safe", "version":"in valid", "Accept":"image/png\r\nX-Fake: bad"}"""
        val request = Network.imageRequest("/img?url=${encode(address)}&ref=${encode(page)}&headers=${encode(metadata)}")
        assertNull(request.header("Cookie"))
        assertNull(request.header("Host"))
        assertNull(request.header("Accept"))
        assertNull(request.header("version"))
        assertEquals("safe", request.header("User-Agent"))
        assertNotEquals("http://127.0.0.1", request.header("Referer"))
        val unsafeRef = Network.imageRequest(imagePath(address, "https://comic.invalid/?token=private"))
        assertNull(unsafeRef.header("Referer"))
        assertNull(Network.imageRequest(imagePath(address, "https://comic.invalid/?%74oken=secret")).header("Referer"))
        for (bad in listOf("http://127.0.0.1/x", "http://[::1]/x", "https://user:pass@test.invalid/x")) {
            assertEquals("", imagePath(bad, page))
            try {
                Network.imageRequest("/img?url=${encode(bad)}")
                fail("unsafe address was accepted")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun probingAndDownloadingBothUseTrackedViewerRequests() {
        val packed = imagePath(address, page, mapOf("User-Agent" to "Mist test/1.0"))
        val operations = listOf<() -> Unit>({ Network.testImage(packed) }, { Network.imageBytes(packed) })
        for (operation in operations) {
            var seen = false
            try {
                Network.trackCalls({ call ->
                    assertEquals("GET", call.request().method)
                    assertEquals("Mist test/1.0", call.request().header("User-Agent"))
                    assertEquals(page, call.request().header("Referer"))
                    assertNull(call.request().header("Range"))
                    seen = true
                    call.cancel()
                }, operation)
                fail("cancelled request unexpectedly completed")
            } catch (_: IOException) { assertTrue(seen) }
        }
    }

    @Test fun redirectRevalidatesTargetAndDropsOriginSensitiveHeaders() {
        val initial = Network.imageRequest(imagePath(address, page, mapOf("User-Agent" to "Mist test")))
            .newBuilder().header("If-None-Match", "opaque-origin-validator")
            .header("Origin", "https://img.invalid").header("Cookie2", "forbidden")
            .header("Authorization", "forbidden").build()
        val cdn = redirectRequest(initial, "https://cdn.invalid/p.jpg".toHttpUrl())
        assertNull(cdn.header("If-None-Match")); assertNull(cdn.header("Origin"))
        assertNull(cdn.header("Cookie2")); assertNull(cdn.header("Authorization"))
        assertEquals(page, cdn.header("Referer")); assertEquals("Mist test", cdn.header("User-Agent"))
        val sameOrigin = redirectRequest(initial, "https://img.invalid/p.jpg".toHttpUrl())
        assertEquals("opaque-origin-validator", sameOrigin.header("If-None-Match"))
        val differentPort = redirectRequest(initial, "https://img.invalid:8443/p.jpg".toHttpUrl())
        assertNull(differentPort.header("If-None-Match"))
        val downgrade = redirectRequest(initial, "http://img.invalid/p.jpg".toHttpUrl())
        assertNull(downgrade.header("Referer"))
        for (bad in listOf("http://127.0.0.1/x", "https://user:pass@test.invalid/")) {
            try {
                redirectRequest(initial, bad.toHttpUrl())
                fail("unsafe redirect unexpectedly accepted")
            } catch (_: IOException) { }
        }
    }

    @Test fun accessChallengesAreNotDefiniteBrokenImageRules() {
        try {
            checkImageProbe("<html><title>Just a moment</title>".toByteArray(), "text/html")
            fail("access challenge should not count as an image")
        } catch (e: IOException) { assertTrue(e.message.orEmpty().contains("访问验证")) }
        try {
            checkImageProbe("not an image".toByteArray(), "image/png")
            fail("declared MIME must not be sufficient")
        } catch (e: IllegalArgumentException) { assertEquals("响应不是图片", e.message) }
    }

    private fun isoBox(major: String, vararg compatible: String): ByteArray =
        ByteBuffer.allocate(16 + compatible.size * 4).apply {
            putInt(capacity()); put("ftyp".toByteArray()); put(major.toByteArray()); putInt(0)
            compatible.forEach { put(it.toByteArray()) }
        }.array()

    @Test fun readHandlesPartialStreamAndSniffsActualRasterFormats() {
        val webp = "RIFF0123WEBPVP8X".toByteArray()
        val fragmented = object : ByteArrayInputStream(webp) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1))
        }
        assertArrayEquals(webp, readImagePrefix(fragmented))
        assertEquals(256, readImagePrefix(ByteArrayInputStream(ByteArray(300))).size)
        assertTrue(supportedImageHeader(webp))
        assertTrue(supportedImageHeader(byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte())))
        assertTrue(supportedImageHeader(byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)))
        assertTrue(supportedImageHeader("GIF89a".toByteArray()))
        assertTrue(supportedImageHeader(isoBox("avif", "mif1")))
        assertTrue(supportedImageHeader(isoBox("mif1", "heic")))
        assertTrue(supportedImageHeader(isoBox("isom", "avif")))
        for (bad in listOf("RIFF0123WAVEfmt ".toByteArray(), "GIF000".toByteArray(),
            "<html>forbidden".toByteArray(), "not an image".toByteArray(), isoBox("mp42", "isom"),
            byteArrayOf(0x89.toByte(),0x50,0x4e,0x47), ByteArray(0))) {
            assertFalse(supportedImageHeader(bad))
        }
    }
}
