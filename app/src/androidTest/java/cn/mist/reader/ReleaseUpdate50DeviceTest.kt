package cn.mist.reader

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.content.FileProvider
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ReleaseUpdate50DeviceTest {
    @Test fun packageArchiveIdentityComesFromPlatformSignatureParser(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val current=installedRelease50(context)
        val archive=archiveRelease50(context,File(context.applicationInfo.sourceDir))
        assertEquals(current.packageName,archive.packageName)
        assertEquals(current.versionName,archive.versionName)
        assertEquals(current.versionCode,archive.versionCode)
        assertTrue(current.signerDigests.isNotEmpty())
        assertEquals(current.signerDigests,archive.signerDigests)
        val bad=File.createTempFile("invalid-apk-",".apk",context.cacheDir)
        try{
            bad.writeText("not an Android package")
            try{archiveRelease50(context,bad);fail("invalid package accepted")}
            catch(_:ReleaseUpdateFailure50){}
        }finally{bad.delete()}
    }

    @Test fun updateUriProviderIsPrivateAndSeparatelyScoped(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val authority=context.packageName+".app_updates"
        val provider=context.packageManager.resolveContentProvider(authority,PackageManager.ComponentInfoFlags.of(0))!!
        assertFalse(provider.exported)
        assertTrue(provider.grantUriPermissions)
        val dir=File(context.cacheDir,"app_updates").apply{mkdirs()}
        val inside=File.createTempFile("installer-", ".apk",dir)
        val outside=File.createTempFile("private-", ".txt",context.filesDir)
        try{
            val uri=FileProvider.getUriForFile(context,authority,inside)
            assertEquals("content",uri.scheme)
            assertEquals(authority,uri.authority)
            assertTrue(uri.path.orEmpty().startsWith("/verified_release/"))
            try{FileProvider.getUriForFile(context,authority,outside);fail("Private app files must not be exposable")}
            catch(_:IllegalArgumentException){}
        }finally{inside.delete();outside.delete()}
    }
}
