package cn.mist.reader

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DownloadResume48Test {
    @Test fun rapidResumeWaitsForCancelledWriterAndOnlyStartsOnce()=runBlocking {
        val barrier=DownloadResumeBarrier()
        val writing=CompletableDeferred<Unit>()
        val finish=CompletableDeferred<Unit>()
        val old=launch {
            try { writing.complete(Unit); awaitCancellation() }
            finally { withContext(NonCancellable){finish.await()} }
        }
        writing.await()
        old.cancel()
        var starts=0
        repeat(10){assertTrue(barrier.awaitPrevious(this,old){starts++})}
        yield()
        assertEquals(0,starts)
        assertFalse(old.isCompleted)
        finish.complete(Unit)
        old.join()
        yield()
        assertEquals(1,starts)
        assertFalse(barrier.awaitPrevious(this,old){starts++})
    }

    @Test fun anotherPauseCancelsWaitingResumeEvenWhileOldWriterUnwinds()=runBlocking {
        val barrier=DownloadResumeBarrier()
        val writing=CompletableDeferred<Unit>()
        val finish=CompletableDeferred<Unit>()
        val old=launch {
            try{writing.complete(Unit); awaitCancellation()}
            finally{withContext(NonCancellable){finish.await()}}
        }
        writing.await()
        old.cancel()
        var starts=0
        barrier.awaitPrevious(this,old){starts++}
        barrier.cancel()
        finish.complete(Unit)
        old.join()
        yield()
        assertEquals(0,starts)
        assertFalse(barrier.awaitPrevious(this,old){starts++})
    }
}
