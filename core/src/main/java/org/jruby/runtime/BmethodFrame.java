package org.jruby.runtime;

import org.jruby.internal.runtime.methods.ProcMethod;

/**
 * With --debug, the frame that one call of a define_method method runs its block on. Like CRuby's
 * VM_FRAME_FLAG_BMETHOD, it tells the block's :b_call and :b_return to fire the method's :call and :return. A subclass,
 * so plain frames do not grow.
 */
public final class BmethodFrame extends Frame {
    public enum State { ENTERED, CALLED, RETURNED }

    private final ProcMethod method;
    private State state = State.ENTERED;

    public BmethodFrame(Frame frame, ProcMethod method) {
        super(frame);
        this.method = method;
    }

    public ProcMethod getMethod() {
        return method;
    }

    public State getState() {
        return state;
    }

    public void setState(State state) {
        this.state = state;
    }
}
