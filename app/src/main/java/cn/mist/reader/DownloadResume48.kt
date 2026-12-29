package cn.mist.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Main-thread-only control gate. Cancellation does not imply the previous writer has
 * terminated: wait for its children, blocking IO and finally blocks before starting one new run.
 * A later pause invalidates a deferred resume request. */
internal class DownloadResumeBarrier {
    private var waiting:Job?=null
    private var generation=0L
    fun cancel() {
        generation++
        waiting?.cancel()
        waiting=null
    }
    fun awaitPrevious(scope:CoroutineScope,previous:Job?,resume:()->Unit):Boolean {
        if(previous==null || previous.isCompleted)return false
        if(previous.isActive)return true
        if(waiting?.isActive==true)return true
        val epoch=++generation
        waiting=scope.launch {
            previous.join()
            if(epoch==generation) {
                waiting=null
                resume()
            }
        }
        return true
    }
}
