package cn.mist.reader

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemePrivacy48DeviceTest {
    @Test fun privacySwitchDoesNotUseOrdinaryOrPrivateReadAsGlobalCoverTarget(){
        ActivityScenario.launch(Main::class.java).use { scenario->
            val deadline=System.currentTimeMillis()+20_000
            var ready=false
            while(!ready&&System.currentTimeMillis()<deadline){
                scenario.onActivity{ready=it.lib.ready};Thread.sleep(50)
            }
            assertTrue(ready)
            val book=stories.first().copy(id="theme48-private-fixture",title="取色测试",local=true)
            var previousPalette=PaletteCover
            var previousPrivate=false
            var previousHistory=listOf<Spot>()
            try{
                scenario.onActivity{host->
                    val l=host.lib
                    previousPalette=host.appearance.palette;previousPrivate=l.incognito
                    previousHistory=l.history
                    l.changeIncognito(false)
                    host.appearance.selectPalette(PaletteCover)
                    l.history=listOf(Spot(book,Chapter("测试","fixture"),0,1))
                    l.go(Screen.Settings)
                }
                Thread.sleep(420)
                scenario.onActivity{host->
                    assertFalse(host.appearance.shouldSampleCover(book.id))
                    host.lib.changeIncognito(true)
                }
                Thread.sleep(420)
                scenario.onActivity{host->
                    assertFalse(host.appearance.shouldSampleCover(book.id))
                    assertTrue(host.lib.history.any{it.book.id==book.id})
                    host.appearance.selectPalette(PaletteDefault)
                    host.lib.changeIncognito(false)
                }
                Thread.sleep(300)
                scenario.onActivity{host->
                    assertFalse(host.appearance.shouldSampleCover(book.id))
                    assertEquals(PaletteDefault,host.appearance.palette)
                }
            }finally{
                scenario.onActivity{host->
                    host.lib.history=previousHistory
                    host.lib.changeIncognito(previousPrivate)
                    host.appearance.selectPalette(previousPalette)
                }
            }
        }
    }
}
