package cn.mist.reader

import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceScriptSandboxTest {
    @Test fun serviceIsPrivateAndIsolated() {
        val ctx=ApplicationProvider.getApplicationContext<android.content.Context>()
        val service=ctx.packageManager.getServiceInfo(ComponentName(ctx,SourceScriptService::class.java),PackageManager.ComponentInfoFlags.of(0))
        assertFalse(service.exported)
        assertTrue((service.flags and ServiceInfo.FLAG_ISOLATED_PROCESS)!=0)
        assertTrue(service.processName.endsWith(":source_script"))
    }

    @Test fun explicitApprovalRequiredAndIpcRoundTrip()=runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<android.content.Context>()
        assertTrue(runCatching{SourceScriptSandbox.evaluate(ctx,"input.a","{\"a\":7}",false)}.isFailure)
        assertEquals("7",SourceScriptSandbox.evaluate(ctx,"input.a","{\"a\":7}",true))
        assertTrue(runCatching{SourceScriptSandbox.evaluate(ctx,"fetch('https://example.org')","null",true)}.isFailure)
    }
}
