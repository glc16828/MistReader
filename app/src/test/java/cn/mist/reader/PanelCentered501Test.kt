package cn.mist.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Confirmations retain consistent insets and a usable footer at short height.
 * All the assertions go through the public centered dialog entry point. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],qualifiers="w360dp-h430dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PanelCentered501Test {
    @get:Rule val ui=createComposeRule()

    @Test fun centeredConfirmationUsesGlassWrapsTitleAndKeepsFooter(){
        val title="这是一个较长的删除确认标题，用来验证允许自动换行"
        var confirmed=false
        ui.setContent{
            MaterialTheme{
                CompositionLocalProvider(ReduceMotion provides true){
                    PanelOverlayHost{
                        var shown by remember{mutableStateOf(true)}
                        if(shown)CenteredGlassDialog50(title,{shown=false},showClose=false,footer={
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                TextButton(onClick={shown=false}){Text("取消")}
                                TextButton(onClick={confirmed=true;shown=false}){Text("确认")}
                            }
                        }){ repeat(14){Text("说明 $it",Modifier.fillMaxWidth().heightIn(min=32.dp))} }
                    }
                }
            }
        }
        ui.onNodeWithTag("centered-glass-material").assertIsDisplayed()
        val surface=ui.onNodeWithTag("panel-surface").getUnclippedBoundsInRoot()
        val heading=ui.onNodeWithText(title).getUnclippedBoundsInRoot()
        assertTrue(heading.top-surface.top>=20.dp)
        assertTrue(heading.left-surface.left>=20.dp)
        assertTrue(heading.bottom-heading.top>25.dp)
        ui.onNodeWithContentDescription("关闭窗口").assertDoesNotExist()
        ui.onNodeWithText("说明 13").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("确认").assertIsDisplayed().performClick()
        ui.runOnIdle{assertTrue(confirmed)}
        ui.onNodeWithTag("panel-surface").assertDoesNotExist()
    }

    @Test fun userDisabledGlassRetainsSolidCenteredDialogAndClose(){
        ui.setContent{
            MaterialTheme{
                CompositionLocalProvider(ReduceMotion provides true){
                    PanelOverlayHost(glassEnabled=false){
                        var shown by remember{mutableStateOf(true)}
                        if(shown)CenteredGlassDialog50("图源诊断",{shown=false}){Text("只有必要选项")}
                    }
                }
            }
        }
        ui.onNodeWithTag("centered-solid-material").assertIsDisplayed()
        ui.onNodeWithTag("centered-glass-material").assertDoesNotExist()
        ui.onNodeWithContentDescription("关闭窗口").performClick()
        ui.onNodeWithTag("panel-surface").assertDoesNotExist()
    }
}
