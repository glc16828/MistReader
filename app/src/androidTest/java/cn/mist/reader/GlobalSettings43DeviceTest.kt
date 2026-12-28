package cn.mist.reader

import android.view.WindowInsets
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlobalSettings43DeviceTest {
    private fun waitFor(scenario:ActivityScenario<Main>, condition:(Main)->Boolean) {
        val deadline=System.currentTimeMillis()+15_000L
        do {
            var pass=false
            scenario.onActivity{pass=condition(it)}
            if(pass)return
            Thread.sleep(70)
        }while(System.currentTimeMillis()<deadline)
        fail("global reading preference did not take effect")
    }
    @Test fun readingStatusBarAndAwakeRespectGlobalSwitchesAndPersist(){
        ActivityScenario.launch(Main::class.java).use { scenario->
            waitFor(scenario){it.lib.ready}
            var oldStatus=true
            var oldAwake=false
            try{
                scenario.onActivity{host->
                    oldStatus=host.lib.readerShowStatusBar
                    oldAwake=host.lib.readerAlwaysOn
                    host.lib.screen=Screen.Reader
                    host.lib.changeReadingPreference("readerShowStatusBar",false)
                    host.lib.changeReadingPreference("readerAlwaysOn",true)
                }
                waitFor(scenario){host->
                    val insets=host.window.decorView.rootWindowInsets
                    insets!=null&&!insets.isVisible(WindowInsets.Type.statusBars())&&
                        (host.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)!=0
                }
                scenario.onActivity{host->
                    host.lib.changeReadingPreference("readerShowStatusBar",true)
                    host.lib.changeReadingPreference("readerAlwaysOn",false)
                }
                waitFor(scenario){host->
                    host.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars())==true&&
                        (host.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)==0
                }
                scenario.onActivity{host->
                    host.lib.screen=Screen.Home
                    host.lib.changeReadingPreference("readerShowStatusBar",false)
                    host.lib.changeReadingPreference("readerAlwaysOn",true)
                }
                waitFor(scenario){host->
                    host.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.statusBars())==true&&
                        (host.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)==0
                }
                scenario.recreate()
                waitFor(scenario){host->host.lib.ready&&!host.lib.readerShowStatusBar&&host.lib.readerAlwaysOn}
            } finally{
                scenario.onActivity{host->
                    host.lib.screen=Screen.Home
                    host.lib.changeReadingPreference("readerShowStatusBar",oldStatus)
                    host.lib.changeReadingPreference("readerAlwaysOn",oldAwake)
                }
            }
        }
    }
}
