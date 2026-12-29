package inc.`fun`.joyride.skydive

import org.junit.Test
import org.junit.Assert.*

class ReplyNoticeTest {

    private class Task(val delayMs: Long, val block: () -> Unit) {
        var removed = false
    }

    private class FakeScheduler {
        val tasks = mutableListOf<Task>()
        fun schedule(delayMs: Long, block: () -> Unit): () -> Unit {
            val task = Task(delayMs, block)
            tasks += task
            return { task.removed = true }
        }
        fun fire(task: Task) = task.block()
    }

    private class Fixture {
        val scheduler = FakeScheduler()
        val effects = mutableListOf<Boolean>()
        var current: Any? = null
        val notice = ReplyNotice(scheduler::schedule, { it === current }, { effects += it })
    }

    @Test fun beginSchedulesOneCheckDuplicateIsIdempotent() {
        val f = Fixture()
        val rev = Any()
        f.current = rev
        f.notice.begin(rev)
        assertEquals(1, f.scheduler.tasks.size)
        assertEquals(1200L, f.scheduler.tasks[0].delayMs)
        assertTrue(f.effects.isEmpty())
        f.notice.begin(rev)
        assertEquals(1, f.scheduler.tasks.size)
        val t = f.scheduler.tasks[0]
        f.scheduler.fire(t)
        assertEquals(listOf(true), f.effects)
        f.scheduler.fire(t)
        assertEquals(listOf(true), f.effects)
    }

    @Test fun finishBeforeTimerCancelsAndLateFireIgnored() {
        val f = Fixture()
        val rev = Any()
        f.current = rev
        f.notice.begin(rev)
        val t = f.scheduler.tasks[0]
        f.notice.finish(rev)
        assertTrue(t.removed)
        assertTrue(f.effects.isEmpty())
        f.scheduler.fire(t)
        assertTrue(f.effects.isEmpty())
        f.notice.finish(rev)
        f.notice.cancel()
        assertTrue(f.effects.isEmpty())
        assertEquals(1, f.scheduler.tasks.size)
    }

    @Test fun reusedRevisionObjectGetsNewCycleStaleCallbackIgnored() {
        val f = Fixture()
        val rev = Any()
        f.current = rev
        f.notice.begin(rev)
        val old = f.scheduler.tasks[0]
        f.notice.finish(rev)
        assertTrue(old.removed)
        f.notice.begin(rev)
        assertEquals(2, f.scheduler.tasks.size)
        val fresh = f.scheduler.tasks[1]
        f.scheduler.fire(old)
        assertTrue(f.effects.isEmpty())
        f.scheduler.fire(fresh)
        assertEquals(listOf(true), f.effects)
        f.scheduler.fire(old)
        assertEquals(listOf(true), f.effects)
    }

    @Test fun replacementUsesIdentityNotEquality() {
        val f = Fixture()
        val a1 = StringBuilder("rev").toString()
        val a2 = StringBuilder("rev").toString()
        assertEquals(a1, a2)
        assertTrue(a1 !== a2)
        f.current = a1
        f.notice.begin(a1)
        val t1 = f.scheduler.tasks[0]
        f.current = a2
        f.notice.begin(a2)
        assertTrue(t1.removed)
        assertEquals(2, f.scheduler.tasks.size)
        f.scheduler.fire(t1)
        assertTrue(f.effects.isEmpty())
        f.notice.finish(a1)
        f.scheduler.fire(f.scheduler.tasks[1])
        assertEquals(listOf(true), f.effects)
        f.notice.finish(a2)
        assertEquals(listOf(true, false), f.effects)
    }

    @Test fun currentRecheckedAtFireBeginIgnoredWhenNotCurrent() {
        val f = Fixture()
        val a = Any()
        val b = Any()
        f.current = a
        f.notice.begin(a)
        val ta = f.scheduler.tasks[0]
        f.current = null
        f.scheduler.fire(ta)
        assertTrue(f.effects.isEmpty())
        f.current = b
        f.notice.begin(b)
        assertEquals(2, f.scheduler.tasks.size)
        val tb = f.scheduler.tasks[1]
        f.current = null
        f.notice.begin(a)
        assertEquals(2, f.scheduler.tasks.size)
        assertFalse(tb.removed)
        f.current = b
        f.scheduler.fire(tb)
        assertEquals(listOf(true), f.effects)
    }

    @Test fun anOldFinishCannotClearANewerVisibleNotice() {
        val f = Fixture()
        val old = Any()
        val new = Any()
        f.current = old
        f.notice.begin(old)
        f.scheduler.fire(f.scheduler.tasks.single())
        f.current = new
        f.notice.begin(new)
        f.scheduler.fire(f.scheduler.tasks.last())
        f.notice.finish(old)
        assertEquals(listOf(true, false, true), f.effects)
        f.notice.cancel()
        assertEquals(listOf(true, false, true, false), f.effects)
    }

    @Test fun visibleCleanupHidesOnceIdempotent() {
        val f = Fixture()
        val rev = Any()
        f.current = rev
        f.notice.begin(rev)
        f.scheduler.fire(f.scheduler.tasks[0])
        assertEquals(listOf(true), f.effects)
        f.notice.finish(rev)
        assertEquals(listOf(true, false), f.effects)
        f.notice.finish(rev)
        f.notice.cancel()
        assertEquals(listOf(true, false), f.effects)
        f.notice.begin(rev)
        assertEquals(2, f.scheduler.tasks.size)
        f.scheduler.fire(f.scheduler.tasks[1])
        assertEquals(listOf(true, false, true), f.effects)
        f.notice.cancel()
        assertEquals(listOf(true, false, true, false), f.effects)
        f.notice.cancel()
        assertEquals(listOf(true, false, true, false), f.effects)
    }
}
