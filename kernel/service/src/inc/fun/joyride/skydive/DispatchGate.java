package inc.fun.joyride.skydive;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Orders what reaches the phone against what is said meanwhile. A hold, a release, a stop and a grant each are one
 * atomic step on the same state: an input is either let through before a change or refused after it. No lock is held,
 * and a change never waits for an input that was let through.
 */
final class DispatchGate {
    /** How soon a wait for another thread notices that its order was overtaken. */
    private static final long LOOK_MS = 10;

    /** {@code epoch} counts the holds: a ticket is good only for the one it was taken in. */
    private record State(long epoch, int holds, boolean stopped) {}

    private final AtomicReference<State> state = new AtomicReference<>(new State(0, 0, false));

    /** Nothing goes through until as many releases, and never again for a ticket that there is by now. */
    void hold() { state.updateAndGet(s -> new State(s.epoch + 1, s.holds + 1, s.stopped)); }

    /** Ends one hold. It makes no earlier ticket good again. */
    void release() { state.updateAndGet(s -> new State(s.epoch, Math.max(0, s.holds - 1), s.stopped)); }

    /** For good. */
    void stop() { state.updateAndGet(s -> new State(s.epoch, s.holds, true)); }

    /** For one order. One that is taken while held or stopped is never good. */
    Ticket ticket() {
        State now = state.get();
        return new Ticket(this, now.holds == 0 && !now.stopped ? now.epoch : -1);
    }

    /** A queue over a post that answers false when it does not take the work, as Android's Handler does. */
    static Executor posting(Predicate<Runnable> post) {
        return work -> {
            if (!post.test(work)) throw new RejectedExecutionException("the queue did not take the work");
        };
    }

    /**
     * For an effect that no order stands behind: queues it and waits until it has run, once. What it throws is thrown
     * here, not on the thread of the queue. Not to be called on that thread.
     */
    static void runOn(Executor queue, Runnable effect) {
        AtomicBoolean taken = new AtomicBoolean();
        CompletableFuture<Void> done = new CompletableFuture<>();
        queue.execute(() -> {
            if (!taken.compareAndSet(false, true)) return;
            try {
                effect.run();
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        });
        try {
            done.join();
        } catch (CompletionException e) {
            throw failed(e.getCause());
        }
    }

    private static IllegalStateException failed(Throwable cause) {
        return new IllegalStateException("queued effect failed: " + cause, cause);
    }

    static final class Ticket {
        private final DispatchGate gate;
        private final long epoch;

        private Ticket(DispatchGate gate, long epoch) {
            this.gate = gate;
            this.epoch = epoch;
        }

        private boolean admitted(State now) { return now.epoch == epoch && now.holds == 0 && !now.stopped; }

        /** No hold since it was taken, none now and not stopped. Only advice: {@link #grant} decides. */
        boolean valid() { return admitted(gate.state.get()); }

        /**
         * Lets one input through, to be made at once and not again without another grant. An input that was let
         * through counts as sent, whatever changes before it is made.
         */
        boolean grant() {
            State now;
            do {
                now = gate.state.get();
                if (!admitted(now)) return false;
                // Writes nothing new; it fails if anything changed since the state was read.
            } while (!gate.state.compareAndSet(now, now));
            return true;
        }

        /**
         * Queues {@code effect}, which is granted only when its turn comes, and waits for that. False if it was
         * refused: then it has not run and never will. A hold or a stop ends the wait for a turn that has not come.
         * What the effect throws is thrown here, not on the thread of the queue. Not to be called on that thread.
         */
        boolean handOff(Executor queue, Runnable effect) throws InterruptedException {
            AtomicBoolean taken = new AtomicBoolean();
            CompletableFuture<Boolean> done = new CompletableFuture<>();
            queue.execute(() -> {
                if (!taken.compareAndSet(false, true)) return;
                boolean granted = grant();
                try {
                    if (granted) effect.run();
                    done.complete(granted);
                } catch (Throwable e) {
                    done.completeExceptionally(e);
                }
            });
            try {
                while (true) {
                    try {
                        return done.get(LOOK_MS, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException e) {
                        // Only a turn that has not come is given up. One that runs may have been granted.
                        if (!valid() && taken.compareAndSet(false, true)) return false;
                    } catch (ExecutionException e) {
                        throw failed(e.getCause());
                    }
                }
            } finally {
                taken.set(true);
            }
        }
    }
}
