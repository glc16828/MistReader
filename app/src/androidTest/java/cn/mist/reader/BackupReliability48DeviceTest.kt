package cn.mist.reader

import android.util.AtomicFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupReliability48DeviceTest {
    @Test fun oversizedAtomicReplacementNeverTouchesLastReadableFile() {
        val host=ApplicationProvider.getApplicationContext<Context>()
        val file=File(host.cacheDir,"atomic-backup-limit-test.json")
        val limit=64
        val exact="雾"+"x".repeat(limit-5)
        try {
            writeAtomic(AtomicFile(file),exact.dropLast(1),limit)
            assertEquals(limit-1,file.length().toInt())
            writeAtomic(AtomicFile(file),exact,limit)
            assertEquals(limit,file.length().toInt())
            val before=AtomicFile(file).readFully()
            assertTrue(runCatching{writeAtomic(AtomicFile(file),exact+"x",limit)}.isFailure)
            assertArrayEquals(before,AtomicFile(file).readFully())
            assertEquals(exact,gson.fromJson(String(AtomicFile(file).readFully(),Charsets.UTF_8),String::class.java))
        } finally { AtomicFile(file).delete() }
    }
}
