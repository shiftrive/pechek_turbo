package pechek.turbo.camera

import android.graphics.Color
import android.content.pm.ActivityInfo
import android.Manifest
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import pechek.turbo.MainActivity
import pechek.turbo.TurboApplication
import pechek.turbo.printer.PrinterCapabilities
import pechek.turbo.printer.PrinterProfile
import pechek.turbo.settings.PhotoAspect
import pechek.turbo.settings.forVisitor
import pechek.turbo.settings.Generator
import pechek.turbo.settings.RotationMode
import pechek.turbo.ui.BoothViewModel
import androidx.lifecycle.ViewModelProvider
import pechek.turbo.settings.AppTheme
import pechek.turbo.settings.AppLanguage
import java.net.InetAddress
import java.net.ServerSocket

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class CameraFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as TurboApplication

    @Test fun reviewAndRetakeSendNothingUntilConfirmation(): Unit = runBlocking {
        val cameras = requireNotNull(app.getSystemService(CameraManager::class.java))
        assumeTrue(cameras.cameraIdList.any {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        })
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val prior = app.settings.settings.first()
        try {
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 120_000
                val profile = PrinterProfile(name = "Test printer", address = "127.0.0.1", port = server.localPort,
                    feedMm = 0, capabilities = PrinterCapabilities(pauseMs = 0))
                app.settings.update { it.saveProfile(profile).copy(activeId = profile.id, language = AppLanguage.ENGLISH) }
                val capture = async(Dispatchers.IO) { runCatching { readPrint(server) } }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    waitFor("Take photo", clickable = true)
                    swipeDown(2)
                    assertTrue(find("Settings") == null)
                    swipeDown(3)
                    waitFor("Settings")
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    click("Take photo")
                    waitFor("Confirm and print", clickable = true)
                    assertFalse(capture.isCompleted)

                    swipeDown(3)
                    waitFor("Settings")
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    click("Take photo")
                    click("Retake")
                    assertFalse(capture.isCompleted)

                    click("Take photo")
                    click("Confirm and print")
                    val output = capture.await().getOrThrow()
                    assertArrayEquals(byteArrayOf(27, 64, 29, 118, 48, 0), output.copyOf(6))
                    waitFor("Take photo", clickable = true)
                }
            }
        } finally {
            app.settings.update { prior }
        }
    }

    @Test fun squareLivePrintPreviewAndReviewHaveTheSameBlackSurround(): Unit = runBlocking {
        val cameras = requireNotNull(app.getSystemService(CameraManager::class.java))
        assumeTrue(cameras.cameraIdList.any {
            cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        })
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val prior = app.settings.settings.first()
        try {
            val profile = PrinterProfile(name = "Frame test", address = "127.0.0.1",
                sideMm = 0, topMm = 0, bottomMm = 0)
            app.settings.update {
                it.saveProfile(profile).copy(activeId = profile.id, language = AppLanguage.ENGLISH,
                    theme = AppTheme.ORIGINAL, camera = it.camera.copy(aspect = PhotoAspect.SQUARE, printPreview = true))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                waitFor("Take photo", clickable = true)
                checkBlackSurround()
                click("Take photo")
                waitFor("Confirm and print", clickable = true)
                checkBlackSurround()
                click("Retake")
                waitFor("Take photo", clickable = true)
            }
        } finally { app.settings.update { prior } }
    }

    @Test fun generatesAndSavesCombinationFromSettings(): Unit = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val prior = app.settings.settings.first()
        try {
            app.settings.update { pechek.turbo.settings.BoothSettings(language = AppLanguage.ENGLISH) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor("Take photo", clickable = true)
                scenario.onActivity { activity -> swipeDown(3, activity) }
                waitFor("Settings")
                fun press(label: String) {
                    var node = waitFor(label)
                    while (!node.isClickable) node = requireNotNull(node.parent)
                    assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }
                press("Generator")
                press("Generate")
                val generated = kotlinx.coroutines.withTimeout(30_000) {
                    app.settings.settings.first { it.style.recipe.second != null }
                }
                assertTrue(generated.style.recipe.steps.size == 2)
                waitFor("Effects · 2")
                press("Save to 1")
                val saved = kotlinx.coroutines.withTimeout(30_000) {
                    app.settings.settings.first { it.activeSlot == 1 }
                }
                assertTrue(saved.slots[1]?.style == generated.style)
                press("Effects · 2")
                waitFor("Add effect")
            }
        } finally { app.settings.update { prior } }
    }

    @Test fun opensReceiptBuilderAndDisplaysFullTicket(): Unit = runBlocking {
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val prior = app.settings.settings.first()
        try {
            app.settings.update { it.copy(language = AppLanguage.ENGLISH,
                receipt = pechek.turbo.receipt.ReceiptLayout(enabled = true, logo = pechek.turbo.receipt.TicketLogo.PENNY),
                fortunes = pechek.turbo.receipt.FortuneBank("winter.txt", listOf("В новом году вас ждёт путешествие!"))) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor("Take photo", clickable = true)
                scenario.onActivity { activity -> swipeDown(3, activity) }
                waitFor("Settings")
                fun press(label: String) {
                    var node = waitFor(label)
                    while (!node.isClickable) node = requireNotNull(node.parent)
                    assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }
                press("Receipt builder")
                waitFor("Customize receipt")
                press("Enlarge preview")
                // Android 9 can keep the dismissed dialog in the accessibility cache.
                // Verify the actual transfer of focus back to the builder window.
                fun waitForActivityFocus(expected: Boolean) {
                    val deadline = SystemClock.uptimeMillis() + 30_000
                    while (SystemClock.uptimeMillis() < deadline) {
                        var focused = false
                        scenario.onActivity { focused = it.hasWindowFocus() }
                        if (focused == expected) return
                        SystemClock.sleep(125)
                    }
                    error("Expected activity focus: $expected")
                }
                waitFor("Close")
                waitForActivityFocus(false)
                press("Close")
                waitForActivityFocus(true)
            }
        } finally { app.settings.update { prior } }
    }

    private fun checkBlackSurround() {
        val shot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val gap = (shot.height - shot.width) / 2
            assumeTrue(gap > 10)
            assertTrue("Unexpected color above square frame", shot.getPixel(shot.width / 2, gap / 2) == Color.BLACK)
        } finally { shot.recycle() }
    }

    @Test fun landscapeCaptureSurvivesBothRotationsAndKeepsSettings(): Unit = runBlocking {
        val automation = instrumentation.uiAutomation
        automation.grantRuntimePermission(app.packageName, Manifest.permission.CAMERA)
        val prior = app.settings.settings.first()
        try {
            app.settings.update { it.copy(language = AppLanguage.ENGLISH, camera = it.camera.copy(aspect = PhotoAspect.WIDE),
                generator = Generator(mode = RotationMode.GENERATE)).saveSlot(12) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                fun rotate(rotation: Int) {
                    // A sensor-driven activity ignores Android's user rotation lock.
                    scenario.onActivity { activity ->
                        activity.requestedOrientation = when (rotation) {
                            1 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                            3 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                    }
                    val deadline = SystemClock.uptimeMillis() + 60_000
                    while (SystemClock.uptimeMillis() < deadline) {
                        if (app.getSystemService(android.hardware.display.DisplayManager::class.java)
                            ?.getDisplay(0)?.rotation == rotation) {
                            instrumentation.waitForIdleSync()
                            return
                        }
                        SystemClock.sleep(150)
                    }
                    error("Rotation timed out")
                }
                fun currentStyle(): pechek.turbo.settings.StyleSettings {
                    lateinit var current: pechek.turbo.settings.StyleSettings
                    scenario.onActivity {
                        val model = ViewModelProvider(it)[BoothViewModel::class.java]
                        current = requireNotNull(model.settings.value).forVisitor(model.turn.value).style
                    }
                    return current
                }
                waitFor("Take photo", clickable = true)
                val expected = currentStyle()
                assertTrue(expected.recipe.second != null)
                rotate(1)
                assertTrue(currentStyle() == expected)
                click("Take photo")
                waitFor("Confirm and print", clickable = true)
                val file = app.drafts.listFiles()!!.single()
                val bytes = file.readBytes()
                for (rotation in listOf(3, 0)) {
                    rotate(rotation)
                    waitFor("Confirm and print", clickable = true)
                    assertArrayEquals(bytes, file.readBytes())
                    assertTrue(currentStyle() == expected)
                }
                click("Retake")
                waitFor("Take photo", clickable = true)
                assertTrue(currentStyle() == expected)
                scenario.onActivity { activity -> swipeDown(3, activity) }
                waitFor("Settings")
                rotate(3)
                waitFor("Settings")
                val after = app.settings.settings.first()
                assertTrue(after.camera.aspect == PhotoAspect.WIDE && after.activeSlot == 12)
            }
        } finally {
            app.settings.update { prior }
        }
    }

    private fun readPrint(server: ServerSocket): ByteArray {
        // An optional startup probe accepts and closes the first connection without a print payload.
        repeat(4) {
            val data = server.accept().use { connection ->
                connection.soTimeout = 10_000
                connection.getInputStream().readBytes()
            }
            if (data.isNotEmpty()) return data
        }
        error("No print data")
    }

    private fun click(label: String) {
        assertTrue(waitFor(label, clickable = true).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun waitFor(label: String, clickable: Boolean = false): AccessibilityNodeInfo {
        val deadline = SystemClock.uptimeMillis() + 80_000
        while (SystemClock.uptimeMillis() < deadline) {
            val node = find(label)
            if (node != null && (!clickable || (node.isClickable && node.isEnabled))) return node
            SystemClock.sleep(125)
        }
        error("UI element unavailable: $label")
    }

    private fun find(label: String): AccessibilityNodeInfo? {
        fun walk(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.text?.toString() == label || node.contentDescription?.toString() == label) return node
            for (index in 0 until node.childCount) {
                val match = node.getChild(index)?.let(::walk)
                if (match != null) return match
            }
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::walk)
    }

    private fun swipeDown(count: Int, activity: MainActivity? = null) {
        val width = app.resources.displayMetrics.widthPixels
        val density = app.resources.displayMetrics.density
        val down = SystemClock.uptimeMillis()
        val pointers = Array(count) { index ->
            MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(count) { index ->
            MotionEvent.PointerCoords().apply {
                x = width * (.27f + .19f * index)
                y = 125 * density
                pressure = 1f
                size = 0.05f
            }
        }
        var sampleTime = down
        fun inject(action: Int, size: Int) {
            SystemClock.sleep((sampleTime - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val event = MotionEvent.obtain(down, sampleTime, action, size,
                pointers.copyOfRange(0, size), coords.copyOfRange(0, size), 0, 0, 1f, 1f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                if (activity == null) assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true))
                else activity.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
            sampleTime += 18
        }
        inject(MotionEvent.ACTION_DOWN, 1)
        for (index in 1 until count) {
            inject(MotionEvent.ACTION_POINTER_DOWN or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), index + 1)
        }
        repeat(5) {
            SystemClock.sleep(18)
            coords.forEach { it.y += 20 * density }
            inject(MotionEvent.ACTION_MOVE, count)
        }
        for (index in count - 1 downTo 1) {
            inject(MotionEvent.ACTION_POINTER_UP or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), index + 1)
        }
        inject(MotionEvent.ACTION_UP, 1)
    }
}
