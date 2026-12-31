package io.github.jeroenzzx.libratua

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

private fun ComponentActivity.show(content: @Composable () -> Unit) {
    val bars = SystemBarStyle.dark(Color.TRANSPARENT)
    enableEdgeToEdge(bars, bars)
    setContent { FoldTheme(content) }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideFromRecents(app.settings.lock)
        show { Screens() }
    }

    override fun onStart() {
        super.onStart()
        Lock.back()
        app.refresh()
    }

    override fun onStop() {
        super.onStop()
        Lock.left()
    }
}

class PrivacyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show {
            Shell(emptyList(), 0, {}) {
                Page(stringResource(R.string.app_name)) { Panel { Text(stringResource(R.string.privacy)) } }
            }
        }
    }
}

val Tabs = listOf(
    Tab(R.string.today, Icons.Heart),
    Tab(R.string.weight, Icons.Scale),
    Tab(R.string.sleep, Icons.Moon),
    Tab(R.string.trends, Icons.Bars),
    Tab(R.string.settings, Icons.Sliders),
)

private const val SETTINGS = 4

@Composable
private fun Screens() {
    val app = LocalContext.current.app
    if (app.settings.lock && !Lock.open) return LockScreen()
    var welcomed by remember { mutableStateOf(app.settings.welcomed) }
    if (!welcomed) return Shell(emptyList(), 0, {}) {
        WelcomeScreen {
            app.settings.welcomed = true
            welcomed = true
        }
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var chapter by rememberSaveable { mutableStateOf<Chapter?>(null) }
    fun open(which: Chapter?) {
        tab = SETTINGS
        chapter = which
    }
    BackHandler(enabled = tab != 0 || chapter != null) { if (chapter != null) chapter = null else tab = 0 }
    Shell(Tabs, tab, {
        tab = it
        chapter = null
    }, side = if (tab == SETTINGS) ({ SettingsMenu(chapter, ::open) }) else null) {
        key(tab, chapter) {
            when (tab) {
                0 -> HomeScreen(::open)
                1 -> WeighScreen { open(Chapter.PROFILE) }
                2 -> SleepScreen()
                3 -> TrendScreen()
                else -> SettingsScreen(chapter, ::open)
            }
        }
    }
}
