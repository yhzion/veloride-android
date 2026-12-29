package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.Asked
import inc.`fun`.joyride.skydive.Heard
import inc.`fun`.joyride.skydive.changed
import inc.`fun`.joyride.skydive.followUp
import inc.`fun`.joyride.skydive.sort
import org.junit.Assert.*
import org.junit.Test

class HearingTest {
    @Test fun unfinishedFirstReplyIsIgnoredWhileWorkingAndIdle() {
        for ((working, request) in listOf(
            true to "check a sample list",
            false to "check a sample list",
            false to null,
        )) {
            var calls = 0
            val heard = sort("ambient background talk", request, working) {
                calls++
                throw UnfinishedReply()
            }
            assertEquals(Heard.NONE, heard)
            assertEquals(1, calls)
        }
    }

    @Test fun unfinishedInterruptReplyKeepsOnlyAStopWhileWorking() {
        for ((working, request, first) in listOf(
            Triple(true, "check a sample list", "NEW"),
            Triple(true, "check a sample list", "STOP"),
            Triple(false, "check a sample list", "STOP"),
            Triple(false, null, "STOP"),
        )) {
            var calls = 0
            val heard = sort("ambient background talk", request, working) {
                calls++
                if (calls == 1) first else throw UnfinishedReply()
            }
            assertEquals(if (working && first == "STOP") Heard.STOP else Heard.NONE, heard)
            assertEquals(2, calls)
        }
    }

    @Test fun plainServerFailureStillPropagates() {
        for (error in listOf(
            ServerFailure("The server answered with an error (HTTP 500).", 500),
            ServerFailure("The model server gave an answer that can’t be read."),
            ServerFailure("Another server failure.", 200),
        )) {
            for ((working, request) in listOf(
                true to "check a sample list",
                false to "check a sample list",
            )) {
                val thrown = try {
                    sort("ambient background talk", request, working) { throw error }
                    throw AssertionError("Expected ServerFailure")
                } catch (e: ServerFailure) {
                    e
                }
                assertSame(error, thrown)
            }
            for ((working, first) in listOf(
                true to "NEW",
                true to "STOP",
                false to "STOP",
            )) {
                var calls = 0
                val thrown = try {
                    sort("ambient background talk", "check a sample list", working) {
                        calls++
                        if (calls == 1) first else throw error
                    }
                    throw AssertionError("Expected ServerFailure")
                } catch (e: ServerFailure) {
                    e
                }
                assertSame(error, thrown)
                assertEquals(2, calls)
            }
        }
    }

    @Test fun unfinishedChangedReturnsNullAndLeavesRevisionUntouched() {
        val initial = Asked("check a sample list", rawSpeech = "check a sample list")
        val revised = Asked("check a sample list", rawSpeech = "check a sample list").apply {
            change("only the first two", "check the first two items in a sample list")
        }
        for (asked in listOf(initial, revised)) {
            val before = asked.revision
            val beforeWords = asked.words
            val beforeSaid = asked.said
            val beforeOriginals = before.originals
            var calls = 0
            val whole = changed("make it shorter", asked) {
                calls++
                throw UnfinishedReply()
            }
            assertNull(whole)
            assertEquals(1, calls)
            assertSame(before, asked.revision)
            assertEquals(beforeWords, asked.words)
            assertEquals(beforeSaid, asked.said)
            assertEquals(beforeOriginals, asked.revision.originals)
        }
    }

    @Test fun unfinishedFollowUpReturnsNullAndLeavesRevisionUntouched() {
        val doneSilently = Asked("check a sample list", rawSpeech = "check a sample list").apply { end(null) }
        val doneWithReply = Asked("check a sample list", rawSpeech = "check a sample list").apply {
            end("finished the sample task")
        }
        for (asked in listOf(doneSilently, doneWithReply)) {
            val before = asked.revision
            val beforeWords = asked.words
            val beforeSaid = asked.said
            val beforeOriginals = before.originals
            val beforeReply = asked.reply
            var calls = 0
            val next = followUp("check one more item", asked) {
                calls++
                throw UnfinishedReply()
            }
            assertNull(next)
            assertEquals(1, calls)
            assertSame(before, asked.revision)
            assertEquals(beforeWords, asked.words)
            assertEquals(beforeSaid, asked.said)
            assertEquals(beforeOriginals, asked.revision.originals)
            assertTrue(asked.ended)
            assertEquals(beforeReply, asked.reply)
        }
    }

    @Test fun plainServerFailureStillPropagatesFromChangedAndFollowUp() {
        for (error in listOf(
            ServerFailure("The server answered with an error (HTTP 500).", 500),
            ServerFailure("The model server gave an answer that can’t be read."),
            ServerFailure("Another server failure.", 200),
        )) {
            val active = Asked("check a sample list")
            val beforeActive = active.revision
            val changedError = try {
                changed("make it shorter", active) { throw error }
                throw AssertionError("Expected ServerFailure")
            } catch (e: ServerFailure) {
                e
            }
            assertSame(error, changedError)
            assertSame(beforeActive, active.revision)

            val finished = Asked("check a sample list").apply { end(null) }
            val beforeFinished = finished.revision
            val followUpError = try {
                followUp("check one more item", finished) { throw error }
                throw AssertionError("Expected ServerFailure")
            } catch (e: ServerFailure) {
                e
            }
            assertSame(error, followUpError)
            assertSame(beforeFinished, finished.revision)
        }
    }

    @Test fun blankChangedAndFollowUpBehaveAsBefore() {
        val active = Asked("check a sample list")
        val beforeActive = active.revision
        val whole = changed("make it shorter", active) { "   " }
        assertEquals("", whole)
        assertSame(beforeActive, active.revision)

        val finished = Asked("check a sample list").apply { end(null) }
        val beforeFinished = finished.revision
        val next = followUp("check one more item", finished) { "   " }
        assertNotNull(next)
        assertEquals("check one more item", next!!.words)
        assertEquals(listOf("check a sample list", "check one more item"), next.revision.originals)
        assertSame(beforeFinished, finished.revision)
    }
}
