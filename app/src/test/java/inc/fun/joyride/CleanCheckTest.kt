package inc.`fun`.joyride

import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
import android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION
import android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD
import android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM
import inc.`fun`.joyride.skydive.CleanCheck
import inc.`fun`.joyride.skydive.Nodes
import inc.`fun`.joyride.skydive.Shown
import inc.`fun`.joyride.skydive.Sight
import inc.`fun`.joyride.skydive.redraws
import inc.`fun`.joyride.skydive.sight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanCheckTest {
    private class Node(val password: Boolean = false, val visible: Boolean = true, val children: List<Node?> = listOf())

    private object Made : Nodes<Node> {
        override fun visible(node: Node) = node.visible
        override fun password(node: Node) = node.password
        override fun count(node: Node) = node.children.size
        override fun child(node: Node, index: Int) = node.children[index]
    }

    private fun window(type: Int, root: Node?, front: Boolean = false) = Shown(type, front) { root }
    private fun sees(vararg windows: Shown<Node>) = sight(windows.toList(), Made)
    private val app = window(TYPE_APPLICATION, Node(children = listOf(Node())), front = true)
    private val form = Node(children = listOf(Node(), Node(children = listOf(Node(password = true)))))

    @Test fun ordinary() {
        assertEquals(Sight.CLEAN, sees(app,
            window(TYPE_SYSTEM, null), // status bar
            window(TYPE_SYSTEM, null), // navigation bar
            window(TYPE_SYSTEM, Node(children = listOf(null))),
            window(TYPE_INPUT_METHOD, null),
            window(TYPE_ACCESSIBILITY_OVERLAY, null)))
    }

    @Test fun focused() {
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_SYSTEM, null, front = true)))
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_SYSTEM, Node(children = listOf(null)), front = true)))
        assertEquals(Sight.PASSWORD, sees(app, window(TYPE_SYSTEM, form, front = true)))
        assertEquals(Sight.PASSWORD, sees(app, window(TYPE_SYSTEM, form)))
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_INPUT_METHOD, null, front = true)))
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_ACCESSIBILITY_OVERLAY, null, front = true)))
    }

    @Test fun unreadable() {
        assertEquals(Sight.UNREADABLE, sees())
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_APPLICATION, null)))
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_APPLICATION, Node(children = listOf(Node(children = listOf(null)), Node())))))
    }

    /** A window that Android keeps from the service, password fields and all, and one drawn by hand: a bare root. */
    @Test fun aWindowWithNothingUnderItsRootIsNotRead() {
        assertEquals(Sight.UNREADABLE, sees(window(TYPE_APPLICATION, Node())))
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_APPLICATION, Node()))) // the other half of a split screen
        assertEquals(Sight.UNREADABLE, sees(app, window(TYPE_SYSTEM, Node(), front = true)))
        assertEquals(Sight.PASSWORD, sees(window(TYPE_APPLICATION, Node(password = true))))
        assertEquals(Sight.CLEAN, sees(app, window(TYPE_SYSTEM, Node()), window(TYPE_ACCESSIBILITY_OVERLAY, Node())))
    }

    @Test fun passwordFields() {
        assertEquals(Sight.PASSWORD, sees(app, window(TYPE_APPLICATION, form))) // the other half of a split screen
        assertEquals(Sight.PASSWORD, sees(window(TYPE_APPLICATION, null), window(TYPE_APPLICATION, form)))
        assertEquals(Sight.PASSWORD, sees(window(TYPE_APPLICATION, Node(children = listOf(null, Node(password = true))))))
        assertEquals(Sight.CLEAN, sees(window(TYPE_APPLICATION, Node(children = listOf(Node(password = true, visible = false))))))
        // Without the focus a keyboard is not read at all.
        assertEquals(Sight.CLEAN, sees(app, window(TYPE_INPUT_METHOD, form)))
    }

    @Test fun events() {
        assertFalse(redraws(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, 0))
        assertFalse(redraws(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, 0))
        assertFalse(redraws(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT))
        assertTrue(redraws(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, 0))
        assertTrue(redraws(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT or AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE))
        assertTrue(redraws(AccessibilityEvent.TYPE_WINDOWS_CHANGED, 0))
        assertTrue(redraws(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0))
        assertTrue(redraws(AccessibilityEvent.TYPE_VIEW_SCROLLED, 0))
    }

    private class Open(val told: List<String>, val end: () -> Unit)

    /** A phone whose clock moves, and whose thread runs, only when a test says so or a look takes time. */
    private class Phone {
        var now = 1000L
        /** What the looks find, one after another, and then [sight] from there on. */
        val first = ArrayDeque<Sight>()
        var sight = Sight.CLEAN
        var takes = 10L
        var during: () -> Unit = {}
        val looks = mutableListOf<LongRange>()
        var threads = 0
        var alive = 0
        private val posted = ArrayDeque<() -> Unit>()
        private var wake: Pair<Long, () -> Unit>? = null
        val check = CleanCheck({
            val began = now
            during()
            now += takes
            looks.add(began..now)
            first.removeFirstOrNull() ?: sight
        }, ::thread, { now })

        private fun thread(): CleanCheck.Worker {
            threads++
            alive++
            return object : CleanCheck.Worker {
                override fun post(task: () -> Unit) { posted.add(task) }
                override fun wake(ms: Long, task: () -> Unit) { wake = now + ms to task }
                override fun quit() { alive--; wake = null }
            }
        }

        fun open(): Open {
            val told = mutableListOf<String>()
            val end = check.begin { told.add(it) }
            return Open(told) { end { told.add("done") } }
        }

        fun pass(ms: Long) {
            val until = now + ms
            while (true) {
                while (posted.isNotEmpty()) posted.removeFirst()()
                val (at, task) = wake?.takeIf { it.first <= until } ?: break
                wake = null
                now = maxOf(now, at)
                task()
            }
            now = maxOf(now, until)
        }
    }

    @Test fun nothingIsDoneWithoutATrace() {
        val phone = Phone()
        phone.check.changed()
        phone.check.reading(true)
        phone.check.password()
        phone.check.reading(false)
        phone.pass(10_000)
        assertEquals(0, phone.threads)
        assertTrue(phone.looks.isEmpty())
    }

    @Test fun aCleanRequestIsLookedAtAtItsStartAndEndAndLeavesNoThread() {
        val phone = Phone()
        val request = phone.open()
        phone.pass(5000)
        assertEquals(1, phone.looks.size)
        request.end()
        phone.pass(5000)
        assertEquals(listOf("done"), request.told)
        assertEquals(2, phone.looks.size)
        assertEquals(0, phone.alive)
    }

    @Test fun missed() {
        val phone = Phone()
        phone.sight = Sight.UNREADABLE
        val request = phone.open()
        phone.pass(2000)
        assertTrue(request.told.isEmpty())
        assertTrue("an unreadable look is repeated", phone.looks.size > 2)
        phone.pass(10)
        assertEquals(listOf("unchecked"), request.told)
        val looks = phone.looks.size
        phone.check.changed()
        phone.pass(5000)
        assertEquals("a spoiled trace needs no look", looks, phone.looks.size)
        request.end()
        phone.pass(0)
        assertEquals(listOf("unchecked", "done"), request.told)
        assertEquals(0, phone.alive)
    }

    @Test fun aReadableLookInTimeMakesUpForAnUnreadableOne() {
        val phone = Phone()
        phone.sight = Sight.UNREADABLE
        val request = phone.open()
        phone.pass(1000)
        phone.sight = Sight.CLEAN
        phone.pass(5000)
        request.end()
        phone.pass(5000)
        assertEquals(listOf("done"), request.told)
    }

    @Test fun aLookThatBeganBeforeAChangeDoesNotCountForIt() {
        val phone = Phone()
        phone.takes = 100
        phone.first.add(Sight.CLEAN)
        phone.sight = Sight.UNREADABLE
        phone.during = { phone.during = {}; phone.check.changed() }
        val request = phone.open()
        phone.pass(3000)
        assertEquals(listOf("unchecked"), request.told)
    }

    @Test fun theLastLookBeginsAfterTheEnd() {
        val phone = Phone()
        phone.takes = 100
        val request = phone.open()
        var ended = 0L
        phone.during = { phone.during = {}; phone.now += 1; ended = phone.now; request.end() }
        phone.pass(5000)
        assertEquals(listOf("done"), request.told)
        assertEquals(2, phone.looks.size)
        assertTrue(phone.looks[1].first > ended)
    }

    @Test fun aLookThatEndsTooLateDoesNotCount() {
        val phone = Phone()
        phone.takes = 2001
        val request = phone.open()
        phone.pass(5000)
        assertEquals(listOf("unchecked"), request.told)
    }

    @Test fun noLookBeginsWhileTheScreenIsRead() {
        val phone = Phone()
        val request = phone.open()
        phone.pass(100)
        phone.check.changed() // a look is set for after the pause
        phone.check.reading(true)
        phone.pass(2000)
        assertEquals(1, phone.looks.size)
        assertTrue(request.told.isEmpty())
        phone.pass(10)
        assertEquals(listOf("unchecked"), request.told)
    }

    @Test fun aLookThatWaitedBeginsAsSoonAsTheReadingEnds() {
        val phone = Phone()
        phone.check.reading(true)
        val request = phone.open()
        phone.pass(1500)
        assertTrue(phone.looks.isEmpty())
        phone.check.reading(false)
        phone.pass(0)
        assertEquals(1, phone.looks.size)
        assertTrue(request.told.isEmpty())
    }

    @Test fun theEndOfAReadingIsLookedAfter() {
        val phone = Phone()
        phone.open()
        phone.pass(500)
        phone.check.reading(true)
        phone.check.reading(false)
        phone.pass(500)
        assertEquals(2, phone.looks.size)
    }

    @Test fun thePauseAfterALookIsShortHoweverLongItTook() {
        for (takes in listOf(10L, 400L)) {
            val phone = Phone()
            phone.takes = takes
            // The screen never rests.
            phone.during = { phone.check.changed() }
            val request = phone.open()
            phone.pass(3000)
            assertTrue(phone.looks.size > 2)
            phone.looks.zipWithNext { one, next -> assertEquals(250L, next.first - one.last) }
            assertTrue(request.told.isEmpty())
        }
    }

    /** A node gone under a walk, on a phone on which a walk takes long: a paused second look would end too late. */
    @Test fun anotherLookFollowsAnUnreadableOneAtOnce() {
        val phone = Phone()
        phone.takes = 900
        phone.first.add(Sight.UNREADABLE)
        val request = phone.open()
        phone.pass(3000)
        request.end()
        phone.pass(5000)
        assertEquals(listOf("done"), request.told)
    }

    @Test fun onlyTheFirstOfTheUnreadableLooksIsHurried() {
        val phone = Phone()
        phone.first.addAll(listOf(Sight.UNREADABLE, Sight.CLEAN))
        phone.sight = Sight.UNREADABLE
        phone.open()
        phone.pass(500)
        phone.check.changed()
        phone.pass(1000)
        assertEquals(listOf(0L), phone.looks.take(2).zipWithNext { one, next -> next.first - one.last })
        val pauses = phone.looks.drop(2).zipWithNext { one, next -> next.first - one.last }
        assertEquals(listOf(0L, 250L, 250L), pauses.take(3))
    }

    @Test fun theEndOfOneTraceDoesNotStopTheLooksOfAnother() {
        val phone = Phone()
        val old = phone.open()
        val new = phone.open()
        old.end()
        phone.pass(500)
        assertEquals(listOf("done"), old.told)
        assertTrue(new.told.isEmpty())
        phone.sight = Sight.PASSWORD
        phone.check.changed()
        phone.pass(500)
        assertEquals(listOf("password"), new.told)
        assertEquals(listOf("done"), old.told)
        new.end()
        phone.pass(0)
        assertEquals(listOf("password", "done"), new.told)
        assertEquals(0, phone.alive)
        phone.open()
        assertEquals(2, phone.threads)
    }

    @Test fun typingIntoAPasswordFieldSpoilsThoughItIsNewTextOnly() {
        val phone = Phone()
        val request = phone.open()
        phone.check.happened(AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED, 0, true)
        phone.pass(0)
        assertEquals(listOf("password"), request.told)
    }

    @Test fun aPasswordMetByHandsSpoilsAllOpenTracesBeforeTheyAreDone() {
        val phone = Phone()
        val old = phone.open()
        val new = phone.open()
        old.end()
        phone.check.password()
        phone.pass(5000)
        assertEquals(listOf("password", "done"), old.told)
        assertEquals(listOf("password"), new.told)
        assertTrue(phone.looks.isEmpty())
        new.end()
        phone.pass(0)
        assertEquals(listOf("password", "done"), new.told)
        assertEquals(0, phone.alive)
    }

    @Test fun thereIsNeverASecondThreadWhileALookRuns() {
        val phone = Phone()
        phone.takes = 100
        var next: Open? = null
        phone.first.add(Sight.CLEAN)
        val old = phone.open()
        old.end()
        // Spoiled and done during its last look, and the next request starts before that look returns.
        phone.during = { phone.during = {}; phone.check.password(); next = phone.open() }
        phone.sight = Sight.UNREADABLE
        phone.pass(5000)
        assertEquals(listOf("password", "done"), old.told)
        assertEquals("the old look counts for nothing in the next trace", listOf("unchecked"), next!!.told)
        assertEquals(1, phone.threads)
    }

    @Test fun theLastLookCanStillFindAPassword() {
        val phone = Phone()
        val request = phone.open()
        phone.pass(500)
        phone.sight = Sight.PASSWORD
        request.end()
        phone.pass(500)
        assertEquals(listOf("password", "done"), request.told)
    }
}
