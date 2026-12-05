package org.jruby.ext.socket;

import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.collections.ConcurrentWeakHashMap;


/**
 * Per-context state around a blocking native socket call, like CRuby's rb_thread_io_blocking_region: the fd being
 * waited on, and the errno the call left. Kept per ThreadContext, not in a ThreadLocal, because a fiber can move
 * between threads.
 *
 * @author Troy Mallory (CufeHaco) - JEP-380/FFM unix socket support (jruby/jruby#9040)
 */
public final class UnixDomainContext {
    public static final Object KEY = new Object();

    public static final class Frame {
        public int waitingFd = -1;
        public int lastErrno;
        public String lastOp;
        public int lastRc;
        public long enteredNanos;
    }

    // Weak keys, so a dead context's frame goes away; lock-free reads.
    private static final ConcurrentWeakHashMap<ThreadContext, Frame> FRAMES = new ConcurrentWeakHashMap<>();

    private UnixDomainContext() {}

    public static Frame current(ThreadContext context) {
        // not computeIfAbsent: ConcurrentWeakHashMap inherits Map's non-atomic default for it
        Frame frame = FRAMES.get(context);
        if (frame != null) return frame;
        Frame created = new Frame();
        Frame existing = FRAMES.putIfAbsent(context, created);
        return existing != null ? existing : created;
    }

    public static <T> T blocking(ThreadContext context, int fd, String op, Call<T> body) throws Exception {
        Frame frame = current(context);
        int prevFd = frame.waitingFd;
        String prevOp = frame.lastOp;
        frame.waitingFd = fd;
        frame.lastOp = op;
        frame.enteredNanos = System.nanoTime();
        try {
            T value = body.get();
            frame.lastErrno = 0;
            return value;
        } catch (Exception e) {
            // prefer the errno captured as the call returned; a later read may see it overwritten
            frame.lastErrno = (e instanceof UnixDomainNative.NativeException ne && ne.errno != 0)
                    ? ne.errno : captureErrno();
            frame.lastRc = -1;
            throw e;
        } finally {
            frame.waitingFd = prevFd;
            frame.lastOp = prevOp;
            context.pollThreadEvents();
        }
    }

    public static int lastErrno(ThreadContext context) {
        return current(context).lastErrno;
    }

    public static int waitingFd(ThreadContext context) {
        return current(context).waitingFd;
    }

    public static IRubyObject lastErrnoAsFixnum(ThreadContext context) {
        return context.runtime.newFixnum(current(context).lastErrno);
    }

    public static int captureErrno() {
        return UnixDomainNative.lastErrno();
    }

    public static void record(ThreadContext context, String op, int rc) {
        Frame frame = current(context);
        frame.lastOp = op;
        frame.lastRc = rc;
        frame.lastErrno = rc < 0 ? captureErrno() : 0;
    }

    @FunctionalInterface
    public interface Call<T> {
        T get() throws Exception;
    }
}
