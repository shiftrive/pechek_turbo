package pechek.turbo.receipt

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.BitSet
import kotlin.random.Random

/** Draw uniformly without replacement. Only a digest, the last index and used bits go to disk. */
internal class FortuneSequence(lines: List<String>) {
    private val spaces = Regex("\\s+")
    private fun key(value: String) = value.trim().lowercase().replace(spaces, " ")
    val choices = lines.distinctBy(::key)
    private val keys = choices.map(::key)
    private val digest = MessageDigest.getInstance("SHA-256").digest(keys.joinToString("\n").toByteArray())
    private val headerSize = digest.size + Int.SIZE_BYTES

    data class Draw(val text: String, val state: ByteArray)

    fun draw(state: ByteArray?, recent: String? = null, random: Random = Random.Default): Draw? {
        val count = choices.size
        if (count == 0) return null
        val used = BitSet(count)
        var last = -1
        if (state != null && state.size in headerSize..(headerSize + (count + 7) / 8) &&
            state.copyOf(digest.size).contentEquals(digest)) {
            last = ByteBuffer.wrap(state).getInt(digest.size)
            val bits = BitSet.valueOf(state.copyOfRange(headerSize, state.size))
            if (bits.length() <= count && bits.cardinality() < count) used.or(bits)
        }

        // Avoid the previous round's final line, including after an app restart.
        val avoid = if (last in choices.indices) last else recent?.let { keys.indexOf(key(it)) } ?: -1
        val remaining = count - used.cardinality()
        val skip = remaining > 1 && avoid in choices.indices && !used[avoid]
        var offset = random.nextInt(if (skip) remaining - 1 else remaining)
        var index = used.nextClearBit(0)
        while ((skip && index == avoid) || offset-- > 0) index = used.nextClearBit(index + 1)
        used.set(index)
        val bits = used.toByteArray()
        val next = ByteBuffer.allocate(headerSize + bits.size).put(digest).putInt(index).put(bits).array()
        return Draw(choices[index], next)
    }
}
