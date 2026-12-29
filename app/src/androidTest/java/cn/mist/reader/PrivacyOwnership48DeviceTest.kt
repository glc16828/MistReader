package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.request.CachePolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivacyOwnership48DeviceTest {
    private fun ready(s:ActivityScenario<Main>){
        repeat(400){
            var ok=false;s.onActivity{ok=it.lib.ready}
            if(ok)return
            Thread.sleep(50)
        }
        fail("Library startup timeout")
    }
    @Test fun commonThumbnailRequestAndStandardReaderRespectPrivacy(){
        ActivityScenario.launch(Main::class.java).use { scenario->
            ready(scenario)
            scenario.onActivity { host->
                val l=host.lib
                val saved=l.incognito
                try{
                    l.changeIncognito(true)
                    val path="/local/fixture/0"
                    val thumb=request(l,path).newBuilder().size(180,270).build()
                    val page=readerImageRequest(l,path,readerState(l).profile,false)
                    assertEquals(CachePolicy.DISABLED,thumb.memoryCachePolicy)
                    assertEquals(CachePolicy.DISABLED,thumb.diskCachePolicy)
                    assertEquals(CachePolicy.DISABLED,page.memoryCachePolicy)
                    assertEquals(CachePolicy.DISABLED,page.diskCachePolicy)
                    l.changeIncognito(false)
                    val regular=request(l,path)
                    assertEquals(CachePolicy.ENABLED,regular.memoryCachePolicy)
                    assertEquals(CachePolicy.ENABLED,regular.diskCachePolicy)
                }finally{l.changeIncognito(saved)}
            }
        }
    }
}
