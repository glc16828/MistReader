package cn.mist.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
class ReaderBottomInfo501Test {
    @Test fun missingDefaultsOffEitherLegacyTrueMigratesAndExplicitFalseStaysFalse(){
        val context=ApplicationProvider.getApplicationContext<Context>()
        val prefs=context.getSharedPreferences("bottom-info-fixture",Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertFalse(readerBottomInfoPreference501(prefs))
        for(key in listOf("readerShowTime","readerShowPageNumber")){
            prefs.edit().clear().putBoolean(key,true).commit()
            assertTrue(readerBottomInfoPreference501(prefs))
            migrateReaderBottomInfo501(prefs)
            assertTrue(prefs.getBoolean(ReaderBottomInfoKey501,false))
            assertFalse(prefs.contains("readerShowTime"))
            assertFalse(prefs.contains("readerShowPageNumber"))
        }
        prefs.edit().putBoolean(ReaderBottomInfoKey501,false).putBoolean("readerShowTime",true).commit()
        migrateReaderBottomInfo501(prefs)
        assertFalse(readerBottomInfoPreference501(prefs))
    }

    @Test fun portableLegacySettingsCanonicalizedWithoutResettingUnspecifiedPreferences(){
        assertTrue(portableSettings(mapOf("readerShowTime" to JsonPrimitive(true))).getValue(ReaderBottomInfoKey501).asBoolean)
        assertTrue(portableSettings(mapOf("readerShowPageNumber" to JsonPrimitive(true))).getValue(ReaderBottomInfoKey501).asBoolean)
        assertEquals(setOf(ReaderBottomInfoKey501),portableSettings(mapOf("readerShowPageNumber" to JsonPrimitive(false))).keys)
        assertFalse(portableSettings(mapOf("readerShowPageNumber" to JsonPrimitive(true),
            ReaderBottomInfoKey501 to JsonPrimitive(false))).getValue(ReaderBottomInfoKey501).asBoolean)
        assertTrue(portableSettings(emptyMap()).isEmpty())
    }

    @Test fun uniformContentNoBackdropMixedAddsOnlyFallbackAndDeadBandPreventsFlicker(){
        assertEquals(FooterTone501(true),footerTone501(List(50){1f},false))
        assertEquals(FooterTone501(false),footerTone501(List(50){0f},true))
        assertEquals(FooterTone501(false),footerTone501(List(50){.18f},false))
        assertEquals(FooterTone501(true),footerTone501(List(50){.18f},true))
        assertTrue(footerTone501(List(24){0f}+List(26){1f},false).tinyBackdrop)
        assertEquals(FooterTone501(true),footerTone501(emptyList(),true))
    }
}
