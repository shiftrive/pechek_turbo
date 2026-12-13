package pechek.turbo.receipt

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class FortuneSequenceTest {
    @Test fun fiveRoundsOfTheActualNewYearFileStayUniqueAcrossRestarts() {
        val lines = FortuneBank.newYear.lines
        assertEquals(500, lines.size)
        val random = Random(2027)
        var deck = FortuneSequence(lines)
        var state: ByteArray? = null
        var last: String? = null
        repeat(5) {
            val seen = mutableSetOf<String>()
            repeat(500) { index ->
                if (index % 97 == 0) deck = FortuneSequence(lines)
                val draw = requireNotNull(deck.draw(state, random = random))
                assertNotEquals(last, draw.text)
                assertTrue(seen.add(draw.text))
                state = draw.state
                last = draw.text
            }
            assertEquals(lines.toSet(), seen)
        }
    }

    @Test fun twoChoicesAlternateEvenWithDuplicatesAndVariableSpaces() {
        val deck = FortuneSequence(listOf("За чаем", "За  чаем", "за Чаем", "В пути"))
        assertEquals(2, deck.choices.size)
        var state: ByteArray? = null
        var last: String? = null
        repeat(16) {
            val draw = requireNotNull(deck.draw(state))
            assertNotEquals(last, draw.text)
            state = draw.state
            last = draw.text
        }
    }

    @Test fun changingTheFileResetsProgressAndAvoidsTheMostRecentLine() {
        val old = requireNotNull(FortuneSequence(listOf("Первое", "Второе")).draw(null))
        val deck = FortuneSequence(listOf(old.text, "Новое"))
        val next = requireNotNull(deck.draw(old.state, old.text))
        assertEquals("Новое", next.text)
        assertEquals(old.text, deck.draw(next.state)?.text)
        assertNull(FortuneSequence(emptyList()).draw(null))
        assertEquals("Только одно", FortuneSequence(listOf("Только одно")).draw(next.state)?.text)
    }
}
