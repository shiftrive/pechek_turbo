package pechek.turbo

import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import pechek.turbo.settings.forVisitor
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pechek.turbo.camera.CameraScreen
import pechek.turbo.camera.Finger
import pechek.turbo.camera.SettingsGesture
import pechek.turbo.settings.AppLanguage
import pechek.turbo.settings.AppTheme
import pechek.turbo.ui.BoothScreen
import pechek.turbo.ui.BoothViewModel
import pechek.turbo.ui.LocalRussian
import pechek.turbo.ui.PechekTheme
import pechek.turbo.ui.PrintingScreen
import pechek.turbo.ui.ReviewScreen
import pechek.turbo.ui.SettingsScreen

class MainActivity : ComponentActivity() {
    private val model: BoothViewModel by viewModels()
    private val gesture by lazy { SettingsGesture(resources.displayMetrics.density) }
    private var tracking = false
    private var consumedTouches = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            val screen by model.screen.collectAsStateWithLifecycle()
            val turn by model.turn.collectAsStateWithLifecycle()
            val config = settings
            val visitor = remember(config, turn) { config?.forVisitor(turn) }
            val russian = when (config?.language) {
                AppLanguage.ENGLISH -> false
                AppLanguage.RUSSIAN -> true
                else -> LocalConfiguration.current.locales[0].language == "ru"
            }
            val light = config?.theme == AppTheme.LIGHT || (config?.theme == AppTheme.SYSTEM && !isSystemInDarkTheme())
            CompositionLocalProvider(LocalRussian provides russian) {
                PechekTheme(light = light) {
                    Surface(Modifier.fillMaxSize()) {
                        if (config == null || visitor == null) Box(Modifier.fillMaxSize())
                        else when (val page = screen) {
                            BoothScreen.Camera -> CameraScreen(visitor, model)
                            is BoothScreen.Review -> ReviewScreen(page, visitor, model)
                            is BoothScreen.Printing -> PrintingScreen(page.state)
                            BoothScreen.Settings -> SettingsScreen(config, model)
                        }
                    }
                    BackHandler(enabled = screen != BoothScreen.Camera) {
                        if (screen !is BoothScreen.Printing) model.camera()
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    model.pollCable()
                    delay(2000)
                }
            }
        }
        enterImmersiveMode()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveMode()
    }

    private fun enterImmersiveMode() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            consumedTouches = false
            tracking = model.permitsGesture()
            if (tracking) gesture.start(event.eventTime, Finger(event.getPointerId(0), event.x, event.y))
        }
        if (!tracking) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!consumedTouches) {
                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                    consumedTouches = true
                }
                gesture.add(event.eventTime, event.fingers())
            }
            MotionEvent.ACTION_MOVE -> if (gesture.move(event.eventTime, event.fingers())) model.openSettings()
            MotionEvent.ACTION_POINTER_UP -> gesture.cancel()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                gesture.cancel()
            }
        }
        return consumedTouches || super.dispatchTouchEvent(event)
    }

    private fun MotionEvent.fingers() = (0 until pointerCount).map {
        Finger(getPointerId(it), getX(it), getY(it))
    }
}
