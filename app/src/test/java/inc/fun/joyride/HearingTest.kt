package inc.`fun`.joyride

import inc.`fun`.joyride.skydive.Heard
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

    @Test fun unfinishedInterruptReplyIsIgnoredWhileWorkingAndIdle() {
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
            assertEquals(Heard.NONE, heard)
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
}
