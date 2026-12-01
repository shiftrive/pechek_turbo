package pechek.turbo.camera

import kotlin.math.abs

internal data class Finger(val id: Int, val x: Float, val y: Float)

internal class SettingsGesture(private val density: Float) {
    private var startAt = 0L
    private var history = emptyMap<Int, Finger>()
    private var anchors = emptyList<Finger>()
    private var rejected = true

    fun start(time: Long, first: Finger) {
        startAt = time
        history = mapOf(first.id to first)
        anchors = emptyList()
        rejected = false
    }

    fun add(time: Long, fingers: List<Finger>) {
        if (rejected) return
        if (fingers.size > 3 || time - startAt > 180 || !initialPositionValid(fingers)) {
            cancel()
            return
        }
        history = history + fingers.filter { it.id !in history }.associateBy(Finger::id)
        if (fingers.size == 3) anchors = fingers
    }

    fun move(time: Long, fingers: List<Finger>): Boolean {
        if (rejected) return false
        if (anchors.isEmpty()) {
            if (!initialPositionValid(fingers)) cancel()
            return false
        }
        if (time - startAt > 850 || fingers.size != 3) {
            cancel()
            return false
        }
        val shifts = anchors.map { anchor ->
            val finger = fingers.find { it.id == anchor.id } ?: return false
            (finger.x - anchor.x) to (finger.y - anchor.y)
        }
        if (shifts.any { (x, y) -> y < -16 * density || abs(x) > 46 * density }) {
            cancel()
            return false
        }
        val matched = shifts.all { (x, y) -> y >= 64 * density && abs(x) * 1.7f <= y } &&
            shifts.maxOf { it.second } - shifts.minOf { it.second } <= 48 * density
        if (matched) cancel()
        return matched
    }

    fun cancel() {
        rejected = true
        anchors = emptyList()
        history = emptyMap()
    }

    private fun initialPositionValid(fingers: List<Finger>) = fingers.all { finger ->
        val origin = history[finger.id] ?: return@all true
        abs(origin.x - finger.x) <= 16 * density && abs(origin.y - finger.y) <= 16 * density
    }
}
