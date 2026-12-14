/***** BEGIN LICENSE BLOCK *****
 * Version: EPL 2.0/GPL 2.0/LGPL 2.1
 *
 * The contents of this file are subject to the Eclipse Public
 * License Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of
 * the License at http://www.eclipse.org/legal/epl-v20.html
 *
 * Software distributed under the License is distributed on an "AS
 * IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing
 * rights and limitations under the License.
 *
 * Copyright (C) 2002 Anders Bengtsson <ndrsbngtssn@yahoo.se>
 * Copyright (C) 2002-2004 Jan Arne Petersen <jpetersen@uni-bonn.de>
 * Copyright (C) 2004-2005 Thomas E Enebo <enebo@acm.org>
 * Copyright (C) 2007 Miguel Covarrubias <mlcovarrubias@gmail.com>
 * 
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"),
 * or the GNU Lesser General Public License Version 2.1 or later (the "LGPL"),
 * in which case the provisions of the GPL or the LGPL are applicable instead
 * of those above. If you wish to allow use of your version of this file only
 * under the terms of either the GPL or the LGPL, and not to allow others to
 * use your version of this file under the terms of the EPL, indicate your
 * decision by deleting the provisions above and replace them with the notice
 * and other provisions required by the GPL or the LGPL. If you do not delete
 * the provisions above, a recipient may use your version of this file under
 * the terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/

package org.jruby.internal.runtime.methods;

import org.jruby.RubyInstanceConfig;
import org.jruby.RubyModule;
import org.jruby.RubyProc;
import org.jruby.anno.CRuby;
import org.jruby.ir.IRClosure;
import org.jruby.ir.runtime.IRRuntimeHelpers;
import org.jruby.runtime.ArgumentDescriptor;
import org.jruby.runtime.Arity;
import org.jruby.runtime.Block;
import org.jruby.runtime.BlockBody;
import org.jruby.runtime.BmethodFrame;
import org.jruby.runtime.Frame;
import org.jruby.runtime.Helpers;
import org.jruby.runtime.IRBlockBody;
import org.jruby.runtime.PositionAware;
import org.jruby.runtime.RubyEvent;
import org.jruby.runtime.Signature;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.Visibility;
import org.jruby.runtime.builtin.IRubyObject;

public class ProcMethod extends DynamicMethod implements PositionAware, IRMethodArgs {
    private final RubyProc proc;
    // The block's code, or null for a proc with no Ruby code of its own
    private final IRClosure closure;

    /**
     * Constructor for ProcMethod.
     * @param visibility
     */
    public ProcMethod(RubyModule implementationClass, RubyProc proc, Visibility visibility, String name) {
        // FIXME: set up a call configuration for this
        super(implementationClass, visibility, name);
        this.proc = proc;
        this.closure = IRBlockBody.closureOf(proc.getBlock());
    }

    public IRubyObject call(ThreadContext context, IRubyObject self, RubyModule klazz, String name, IRubyObject[] args, Block block) {
        if (RubyInstanceConfig.FULL_TRACE_ENABLED && closure != null) {
            return callTraced(context, self, klazz, args, block);
        }

        return callProc(context, proc.bindBlock(self, klazz), args, block);
    }

    /**
     * As in CRuby, a define_method method fires :call and :return around its block's :b_call and :b_return. Like
     * CRuby's VM_FRAME_FLAG_BMETHOD, the block runs on a {@link BmethodFrame} for this call, and the block fires them
     * from that frame (traceCall and traceReturn), so hooks see the method's self and binding.
     */
    private IRubyObject callTraced(ThreadContext context, IRubyObject self, RubyModule klazz, IRubyObject[] args, Block block) {
        // If hooks are off at entry, the block's :b_call passes without them, so it fires no :call
        BmethodFrame frame = context.traceEvents.hasEventHooks() && self != null && klazz != null ?
                new BmethodFrame(proc.getBlock().getFrame(), this) : null;
        Block body = frame == null ? proc.bindBlock(self, klazz) : proc.bindBlock(self, klazz, frame);

        IRubyObject value = context.nil;
        try {
            value = callProc(context, body, args, block);
            return value;
        } finally {
            // A block that failed its positional arity check never started, so it fires no :return either.
            // Otherwise, the block left without :b_return (break or an exception), or hooks were enabled during the call.
            boolean started = frame == null || frame.getState() != BmethodFrame.State.ENTERED;
            boolean returned = frame != null && frame.getState() == BmethodFrame.State.RETURNED;
            if (started && !returned && context.traceEvents.hasEventHooks()) {
                traceReturnAfterBlock(context, body, value);
            }
        }
    }

    // The block's frame is gone by now. Push it again, so hooks see the method's self. Its local variables are gone,
    // so unlike in CRuby the binding is not the method's, and the line is the block's last line, not the raise.
    private void traceReturnAfterBlock(ThreadContext context, Block body, IRubyObject value) {
        Frame prevFrame = context.preYieldNoScope(body);
        try {
            trace(context, RubyEvent.RETURN, value, closure.getFile(), closure.getEndLine() + 1);
        } finally {
            context.postYieldNoScope(prevFrame);
        }
    }

    /**
     * Before a block fires :b_call: if it is the block of a define_method method being called, fire the method's
     * :call from the block's frame.
     */
    public static void traceCall(ThreadContext context, String file, int line, String blockName) {
        if (!(context.getCurrentFrame() instanceof BmethodFrame frame)) return;
        ProcMethod method = frame.getMethod();
        if (frame.getState() != BmethodFrame.State.ENTERED || !method.isBlock(file, blockName)) return;

        frame.setState(BmethodFrame.State.CALLED);
        method.trace(context, RubyEvent.CALL, context.nil, file, line);
    }

    /**
     * After a block fires :b_return: if it is the block of a define_method method being called, fire the method's
     * :return from the block's frame.
     */
    public static void traceReturn(ThreadContext context, String file, int line, String blockName, IRubyObject value) {
        if (!(context.getCurrentFrame() instanceof BmethodFrame frame)) return;
        ProcMethod method = frame.getMethod();
        // Blocks created in the method share its frame, so check the block too
        if (frame.getState() != BmethodFrame.State.CALLED || !method.isBlock(file, blockName)) return;

        frame.setState(BmethodFrame.State.RETURNED);
        method.trace(context, RubyEvent.RETURN, value, file, line);
    }

    // The interpreter passes no block to trace hooks, so the block is told apart by its file and name
    private boolean isBlock(String file, String blockName) {
        return closure.getFile().equals(file) && closure.getTraceName().equals(blockName);
    }

    private void trace(ThreadContext context, RubyEvent event, IRubyObject value, String file, int line) {
        IRRuntimeHelpers.callTrace(context, getImplementationClass(), value, event, getName(), file, line);
    }

    private IRubyObject callProc(ThreadContext context, Block body, IRubyObject[] args, Block block) {
        if (methodCoverage == null) return body.call(context, args, block);

        // A def checks arity inside its body, after ReceiveMethodCoverageInstr has taken the counter. A lambda checks
        // arity in Java, before the body runs. If that check fails, the counter must not stay pending on the thread.
        // Otherwise the next run of this block, such as a plain call of the proc, would take it.
        prepareMethodCoverage(context);
        try {
            return body.call(context, args, block);
        } finally {
            context.setPendingMethodCoverage(null);
        }
    }
    
    public DynamicMethod dup() {
        return new ProcMethod(getImplementationClass(), proc, getVisibility(), name);
    }

    // TODO: Push isSame up to DynamicMethod to simplify general equality
    public boolean isSame(DynamicMethod method) {
        if (!(method instanceof ProcMethod)) return false;

        return ((ProcMethod) method).proc == proc;
    }

    public String getFile() {
        return proc.getBlock().getBody().getFile();
    }

    public int getLine() {
        return proc.getBlock().getBody().getLine();
    }

    @Override
    public Signature getSignature() {
        return proc.getBlock().getBody().getSignature();
    }

    @Override
    @CRuby(value = "method_def_min_max_arity", file = "proc.c", note = "VM_METHOD_TYPE_BMETHOD case")
    public Signature getAritySignature() {
        return proc.getBlock().getBody().getAritySignature();
    }

    @Override
    public ArgumentDescriptor[] getArgumentDescriptors() {
        return proc.getBlock().getBody().getArgumentDescriptors();
    }

    @Override
    public void setRuby2Keywords() {
        BlockBody body = proc.getBlock().getBody();
        if (body.isRubyBlock()) {
            ((IRBlockBody) body).getScope().setRuby2Keywords();
        }
    }

    public RubyProc getProc() {
        return proc;
    }

    /**
     * @return the block's code, or null for a proc with no Ruby code of its own (Method#to_proc, Symbol#to_proc)
     */
    public IRClosure getClosure() {
        return closure;
    }

    /**
     * The line of this method's :call, the first line of its block. Only for a block with Ruby code
     * ({@link #getClosure()} is not null).
     *
     * @return the 1-based line (IR lines are 0-based)
     */
    public int traceCallLine() {
        return closure.getLine() + 1;
    }
}
