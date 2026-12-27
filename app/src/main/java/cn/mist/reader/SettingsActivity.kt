package cn.mist.reader

import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = intent.getBooleanExtra("dark", false)
        val accent = if (dark) Color(0xFFFF5576) else Color(0xFFE32953)
        val bg = if (dark) Color(0xFF101115) else Color(0xFFF6F6FA)
        window.statusBarColor = bg.toArgb()
        window.navigationBarColor = bg.toArgb()
        if (!dark) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val prefs = getSharedPreferences("display", MODE_PRIVATE)
        val colors = if (dark) darkColorScheme(primary = accent, surface = Color(0xFF24252B))
                     else lightColorScheme(primary = accent, surface = Color.White)
        setContent {
            MaterialTheme(colorScheme = colors) {
                Surface(color = bg, contentColor = colors.onSurface) {
                    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        listOf(bg, accent.copy(alpha = .075f), bg)
                    )).verticalScroll(rememberScrollState()).padding(20.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("偏好设置", Modifier.weight(1f), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            TextButton(onClick = { finish() }) { Text("完成", fontSize = 17.sp) }
                        }
                        Group("阅读") {
                            Preference(prefs, "immersive", true, "沉浸阅读", "进入阅读器后隐藏状态栏和导航栏")
                            Preference(prefs, "awake", false, "屏幕常亮", "仅在阅读时生效，开启会增加耗电")
                        }
                        Group("交互与显示") {
                            Preference(prefs, "lens", true, "玻璃折射",
                                if (Build.VERSION.SDK_INT >= 33) "在导航高光边缘折射画面，卡顿时可关闭"
                                else "当前系统使用半透明高光，折射需要 Android 13 或更高版本",
                                Build.VERSION.SDK_INT >= 33)
                            Preference(prefs, "touch", false, "轻触反馈", "切换底部标签时使用系统触感")
                            Preference(prefs, "reduce", false, "减少动态效果", "简化页面切换和底栏回弹，停用玻璃折射")
                        }
                        Spacer(Modifier.height(28.dp))
                        Text("雾漫  ·  2.0.0", color = colors.onSurfaceVariant)
                        Text("GPL-3.0  ·  glc16828/MistReader", color = colors.onSurfaceVariant, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(start = 8.dp, top = 24.dp, bottom = 10.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
        .background(MaterialTheme.colorScheme.surface.copy(alpha = .88f)).padding(16.dp, 4.dp),
        content = content)
}

@Composable
private fun Preference(prefs: SharedPreferences, key: String, initial: Boolean,
                       title: String, note: String, enabled: Boolean = true) {
    var value by remember(key) { mutableStateOf(prefs.getBoolean(key, initial)) }
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(4.dp))
            Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
        }
        Switch(checked = enabled && value, enabled = enabled, onCheckedChange = {
            value = it
            prefs.edit().putBoolean(key, it).apply()
        })
    }
}
