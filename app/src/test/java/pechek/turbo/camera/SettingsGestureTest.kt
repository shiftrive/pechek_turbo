package pechek.turbo.camera

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsGestureTest {
    private val fingers = listOf(Finger(1, 50f, 100f), Finger(2, 100f, 100f), Finger(3, 150f, 100f))

    @Test fun simultaneousDownwardSwipeIsAcceptedOnlyOnce() {
        val gesture = SettingsGesture(2f)
        gesture.start(0, fingers.first())
        gesture.add(45, fingers.take(2))
        gesture.add(90, fingers)
        assertFalse(gesture.move(150, shift(y = 110f)))
        assertTrue(gesture.move(220, shift(y = 140f)))
        assertFalse(gesture.move(240, shift(y = 160f)))
    }

    @Test fun fewerFingersAndLateThirdFingerDoNotOpenSettings() {
        val gesture = SettingsGesture(1f)
        gesture.start(0, fingers.first())
        assertFalse(gesture.move(100, shift(y = 180f).take(1)))
        gesture.start(120, fingers.first())
        gesture.add(160, fingers.take(2))
        assertFalse(gesture.move(180, shift(y = 80f).take(2)))
        gesture.add(320, fingers)
        assertFalse(gesture.move(410, shift(y = 80f)))
    }

    @Test fun upwardDiagonalAsymmetricAndFourFingerMovementIsRejected() {
        for ((x, y) in listOf(0f to -80f, 60f to 80f)) {
            val gesture = SettingsGesture(1f)
            gesture.start(0, fingers.first())
            gesture.add(100, fingers)
            assertFalse(gesture.move(300, shift(x, y)))
        }
        val gesture = SettingsGesture(1f)
        gesture.start(0, fingers.first())
        gesture.add(70, fingers)
        assertFalse(gesture.move(200, shift(y = 70f).dropLast(1) + fingers.last()))
        gesture.add(130, fingers + Finger(4, 200f, 100f))
        assertFalse(gesture.move(250, shift(y = 80f)))
    }

    private fun shift(x: Float = 0f, y: Float) = fingers.map { it.copy(x = it.x + x, y = it.y + y) }
}
