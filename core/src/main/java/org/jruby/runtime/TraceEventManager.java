package org.jruby.runtime;

import com.headius.invokebinder.Binder;
import org.jruby.MetaClass;
import org.jruby.Ruby;
import org.jruby.RubyBinding;
import org.jruby.RubyInstanceConfig;
import org.jruby.RubyModule;
import org.jruby.RubyProc;
import org.jruby.api.Convert;
import org.jruby.internal.runtime.methods.ProcMethod;
import org.jruby.ir.runtime.IRRuntimeHelpers;
import org.jruby.runtime.builtin.IRubyObject;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MutableCallSite;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;

import static org.jruby.api.Convert.asFixnum;
import static org.jruby.api.Create.newString;
import static org.jruby.api.Warn.warn;

public class TraceEventManager {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    public static final MethodHandle TRACE_ON = Binder
            .from(void.class, ThreadContext.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .invokeStaticQuiet(LOOKUP, IRRuntimeHelpers.class, "callTrace");
    public static final MethodHandle TRACE_OFF = Binder
            .from(void.class, ThreadContext.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .drop(1, 5)
            .identity();
    public static final MethodHandle B_TRACE_ON = Binder
            .from(void.class, ThreadContext.class, Block.class, RubyEvent.class, String.class, String.class, int.class)
            .invokeStaticQuiet(LOOKUP, IRRuntimeHelpers.class, "callTrace");
    public static final MethodHandle B_TRACE_OFF = Binder
            .from(void.class, ThreadContext.class, Block.class, RubyEvent.class, String.class, String.class, int.class)
            .drop(1, 5)
            .identity();

    public static final MethodHandle VALUE_TRACE_ON = Binder
            .from(void.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .invokeStaticQuiet(LOOKUP, IRRuntimeHelpers.class, "callTrace");
    public static final MethodHandle VALUE_TRACE_OFF = Binder
            .from(void.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .drop(1, 6)
            .identity();
    public static final MethodHandle B_VALUE_TRACE_ON = Binder
            .from(void.class, ThreadContext.class, Block.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .invokeStaticQuiet(LOOKUP, IRRuntimeHelpers.class, "callTrace");
    public static final MethodHandle B_VALUE_TRACE_OFF = Binder
            .from(void.class, ThreadContext.class, Block.class, IRubyObject.class, RubyEvent.class, String.class, String.class, int.class)
            .drop(1, 6)
            .identity();

    private static final EventHook[] EMPTY_HOOKS = new EventHook[0];

    private final Ruby runtime;
    private volatile EventHook[] eventHooks = EMPTY_HOOKS;
    private boolean hasEventHooks;
    private final CallTraceFuncHook callTraceFuncHook = new CallTraceFuncHook(null);

    private final MutableCallSite callTrace = new MutableCallSite(TRACE_OFF);
    private final MutableCallSite bcallTrace = new MutableCallSite(B_TRACE_OFF);
    private final MutableCallSite returnValueTrace = new MutableCallSite(VALUE_TRACE_OFF);
    private final MutableCallSite bReturnValueTrace = new MutableCallSite(B_VALUE_TRACE_OFF);

    public TraceEventManager(Ruby runtime) {
        this.runtime = runtime;
    }

    private static final EnumSet<RubyEvent> interest =
            EnumSet.of(
                    RubyEvent.C_CALL,
                    RubyEvent.C_RETURN,
                    RubyEvent.CALL,
                    RubyEvent.CLASS,
                    RubyEvent.END,
                    RubyEvent.LINE,
                    RubyEvent.RAISE,
                    RubyEvent.RETURN
            );

    @Deprecated(since = "10.0.0.0")
    public synchronized void addEventHook(EventHook hook) {
        addEventHook(runtime.getCurrentContext(), hook);
    }

    public synchronized void addEventHook(ThreadContext context, EventHook hook) {
        if (!RubyInstanceConfig.FULL_TRACE_ENABLED && hook.needsDebug()) {
            // without full tracing, many events will not fire
            warn(context, "tracing (e.g. set_trace_func) will not capture all events without --debug flag");
        }

        EventHook[] hooks = eventHooks;
        EventHook[] newHooks = Arrays.copyOf(hooks, hooks.length + 1);
        newHooks[hooks.length] = hook;
        eventHooks = newHooks;

        hasEventHooks = true;

        enableTraceSites(hook);
    }

    public synchronized void removeEventHook(EventHook hook) {
        EventHook[] hooks = eventHooks;

        if (hooks.length == 0) return;

        int pivot = -1;
        for (int i = 0; i < hooks.length; i++) {
            if (hooks[i].equals(hook)) {
                pivot = i;
                break;
            }
        }

        if (pivot == -1) return; // No such hook found.

        EventHook[] newHooks = new EventHook[hooks.length - 1];
        // copy before and after pivot into the new array but don't bother
        // to arraycopy if pivot is first/last element of the old list.
        if (pivot != 0) System.arraycopy(hooks, 0, newHooks, 0, pivot);
        if (pivot != hooks.length - 1) System.arraycopy(hooks, pivot + 1, newHooks, pivot, hooks.length - (pivot + 1));

        eventHooks = newHooks;
        if (newHooks.length == 0) {
            hasEventHooks = false;

            disableTraceSites();
        }
    }

    // Compiled trace sites bind to these call sites after their first run (CallTraceSite.traceBootstrap).
    // The event to site mapping follows JVMVisitor#TraceInstr: CALL, CLASS, END and LINE share callTrace,
    // RETURN uses returnValueTrace, B_CALL uses bcallTrace and B_RETURN uses bReturnValueTrace.
    private void enableTraceSites(EventHook hook) {
        if (hook.isInterestedInEvent(RubyEvent.CALL) || hook.isInterestedInEvent(RubyEvent.CLASS) ||
                hook.isInterestedInEvent(RubyEvent.END) || hook.isInterestedInEvent(RubyEvent.LINE)) {
            callTrace.setTarget(TRACE_ON);
        }

        if (hook.isInterestedInEvent(RubyEvent.RETURN)) {
            returnValueTrace.setTarget(VALUE_TRACE_ON);
        }

        // Always, like the interpreter: a define_method method fires :call from its block's :b_call site and marks
        // the block's frame there, so its :return can fire from :b_return. A :call or :return hook added during the
        // call, while another hook was already on, relies on that.
        bcallTrace.setTarget(B_TRACE_ON);

        if (hook.isInterestedInEvent(RubyEvent.B_RETURN) || hook.isInterestedInEvent(RubyEvent.RETURN)) {
            bReturnValueTrace.setTarget(B_VALUE_TRACE_ON);
        }
    }

    private void disableTraceSites() {
        callTrace.setTarget(TRACE_OFF);
        returnValueTrace.setTarget(VALUE_TRACE_OFF);

        bcallTrace.setTarget(B_TRACE_OFF);
        bReturnValueTrace.setTarget(B_VALUE_TRACE_OFF);
    }

    public void setTraceFunction(RubyProc traceFunction) {
        setTraceFunction(callTraceFuncHook, traceFunction);
    }

    public void setTraceFunction(CallTraceFuncHook hook, RubyProc traceFunction) {
        removeEventHook(hook);

        if (traceFunction == null) return;

        hook.setTraceFunc(traceFunction);
        addEventHook(runtime.getCurrentContext(), hook);
    }

    /**
     * Remove all event hooks which are associated with a particular thread.
     *
     * @param context the context of the ruby thread we are interested in.
     */
    public void removeAllCallEventHooksFor(ThreadContext context) {
        if (eventHooks.length == 0) return;

        int size = eventHooks.length;
        List<EventHook> hooks = new ArrayList<>(Arrays.asList(eventHooks));

        hooks = hooks.stream().filter(hook ->
                !(hook instanceof CallTraceFuncHook ctfHook && ctfHook.getThread().equals(context))
        ).collect(Collectors.toList());

        EventHook[] newHooks = new EventHook[hooks.size()];
        eventHooks = hooks.toArray(newHooks);
        if (hooks.isEmpty()) {
            hasEventHooks = false;

            disableTraceSites();
        }
    }

    public void callEventHooks(ThreadContext context, RubyEvent event, String file, int line, String name, IRubyObject type) {
        callEventHooks(context, event, file, line, name, type, context.nil);
    }

    /**
     * Call all interested event hooks, passing along a value associated with the event (for example the
     * return value for :return and :b_return events).
     */
    public void callEventHooks(ThreadContext context, RubyEvent event, String file, int line, String name, IRubyObject type, IRubyObject value) {
        if (context.isEventHooksEnabled()) {
            EventHook hooks[] = eventHooks;

            // The class the method is defined in, without include/prepend wrappers. Code outside a method (top
            // level, class bodies) has no name and no defined class, except :rescue events, which still carry the
            // scope's name.
            IRubyObject klass = name != null && type instanceof RubyModule module ? module.getDelegate() : context.nil;

            // A define_method method fires :call and :return from its block
            if (event == RubyEvent.B_CALL) ProcMethod.traceCall(context, file, line, name);

            for (EventHook eventHook : hooks) {
                if (eventHook.isInterestedInEvent(event)) {
                    eventHook.event(context, event, file, line, name, klass, value);
                }
            }

            if (event == RubyEvent.B_RETURN) ProcMethod.traceReturn(context, file, line, name, value);
        }
    }

    public MutableCallSite getCallReturnSite() {
        return callTrace;
    }

    public MutableCallSite getBCallBReturnSite() {
        return bcallTrace;
    }

    public MutableCallSite getReturnValueSite() {
        return returnValueTrace;
    }

    public MutableCallSite getBReturnValueSite() {
        return bReturnValueTrace;
    }

    public boolean hasEventHooks() {
        return hasEventHooks;
    }

    public int[] eventHookStats() {
        return new int[] {eventHooks.length, 0};
    }

    public static class CallTraceFuncHook extends EventHook {
        private RubyProc traceFunc;
        private final ThreadContext thread; // if non-null only call traceFunc if it is from this thread.

        public CallTraceFuncHook(ThreadContext context) {
            this.thread = context;
        }

        public void setTraceFunc(RubyProc traceFunc) {
            this.traceFunc = traceFunc;
        }

        public void eventHandler(ThreadContext context, String eventName, String file, int line, String name, IRubyObject type) {
            if (context.isWithinTrace()) return;
            if (thread != null && thread != context) return;

            if (file == null) file = "(ruby)";
            if (type == null) type = context.nil;
            // set_trace_func reports a singleton method's object, where TracePoint#defined_class gives its singleton class
            if (type instanceof MetaClass metaClass) type = metaClass.getAttached();

            RubyBinding binding = RubyBinding.newBinding(context.runtime, context.currentBinding());

            // FIXME: Ultimately we should be getting proper string for this event type
            switch (eventName) {
                case "c_return":
                    eventName = "c-return";
                    break;
                case "c_call":
                    eventName = "c-call";
                    break;
            }

            context.preTrace();
            try {
                traceFunc.call(context, new IRubyObject[]{
                        newString(context, eventName), // event name
                        newString(context, file), // filename
                        asFixnum(context, line), // line numbers should be 1-based
                        name != null ? Convert.asSymbol(context, name) : context.nil,
                        binding,
                        type
                });
            } finally {
                context.postTrace();
            }
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof CallTraceFuncHook)) return false;

            return traceFunc == ((CallTraceFuncHook) other).traceFunc && thread == ((CallTraceFuncHook) other).thread;
        }

        @Override
        public int hashCode() {
            return 13 * traceFunc.hashCode() + 5 * (thread == null ? 0 : thread.hashCode());
        }

        @Override
        public boolean isInterestedInEvent(RubyEvent event) {
            return interest.contains(event);
        }

        public ThreadContext getThread() {
            return thread;
        }

        @Override
        public EnumSet<RubyEvent> eventSet() {
            return interest;
        }
    }
}
