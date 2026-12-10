package org.jruby.ir.targets.indy;

import com.headius.invokebinder.Binder;
import org.jruby.Ruby;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.opto.Invalidator;
import org.jruby.util.cli.Options;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.SwitchPoint;

import static java.lang.invoke.MethodHandles.lookup;
import static java.lang.invoke.MethodType.methodType;
import static org.jruby.util.CodegenUtils.p;

public class CheckpointSite extends MutableCallSite {
    public static final Handle CHECKPOINT_BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            p(CheckpointSite.class),
            "checkpointBootstrap",
            Bootstrap.BOOTSTRAP_BARE_SIG,
            false);

    private static final MethodHandles.Lookup LOOKUP = lookup();
    private static final MethodHandle SWITCHPOINT_FALLBACK = Binder.from(void.class, CheckpointSite.class, ThreadContext.class).invokeVirtualQuiet(LOOKUP, "switchpointFallback");
    private static final MethodHandle POLL_FALLBACK = Binder.from(void.class, CheckpointSite.class, ThreadContext.class).invokeVirtualQuiet(LOOKUP, "pollFallback");

    public CheckpointSite(MethodType type) {
        super(type);
    }

    public static CallSite checkpointBootstrap(MethodHandles.Lookup lookup, String name, MethodType type) throws Throwable {
        CheckpointSite site = new CheckpointSite(type);
        MethodHandle fallback = switch (Options.COMPILE_CHECKPOINT_MODE.load()) {
            case POLL -> POLL_FALLBACK;
            case SWITCHPOINT -> SWITCHPOINT_FALLBACK;
        };
        MethodHandle handle = fallback.bindTo(site);
        site.setTarget(handle);

        return site;
    }

    /**
     * Check for thread interrupts passively, using a SwitchPoint to trigger
     * invalidation and a poll for thread events. This mechanism eliminates
     * most of the overhead of polling for interrupts, but may cause invalidated
     * code to be thrown out and recompiled.
     *
     * @param context the current context
     */
    public void switchpointFallback(ThreadContext context) {
        Ruby runtime = context.runtime;

        // get switchpoint immediately to avoid missing invalidations
        SwitchPoint invalidator = (SwitchPoint) runtime.getCheckpointInvalidator().getData();

        MethodHandle target = Binder
                .from(void.class, ThreadContext.class)
                .nop();
        MethodHandle fallback = SWITCHPOINT_FALLBACK.bindTo(this);

        target = invalidator.guardWithTest(target, fallback);

        this.setTarget(target);

        // poll for events once since we've ended up back in fallback
        ThreadContext.pollThreadEvents(context);
    }

    /**
     * Check for thread interrupts by polling a thread-local value.
     *
     * @param context the current context
     */
    public void pollFallback(ThreadContext context) {
        ThreadContext.callThreadPoll(context);
    }
}
