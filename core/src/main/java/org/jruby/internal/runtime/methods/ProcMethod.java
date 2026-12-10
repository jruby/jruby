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
            return callTraced(context, closure, self, klazz, args, block);
        }

        return callProc(context, self, klazz, args, block);
    }

    /**
     * A call of a define_method method, while its block runs. As in CRuby, the method fires :call and :return around
     * its block's :b_call and :b_return. The block fires them from its own frame (traceCall and traceReturn), so
     * hooks see the method's self and binding.
     */
    public static final class Call {
        private final ProcMethod method;
        private final IRClosure scope;
        private final Call caller;
        // Whether hooks were on when the call began. If not, its block's :b_call has passed, so it fires no :call.
        private final boolean hooksAtEntry;
        // The block's frame, once it fired :call
        private Frame frame;
        private boolean returned;

        private Call(ProcMethod method, IRClosure scope, Call caller, boolean hooksAtEntry) {
            this.method = method;
            this.scope = scope;
            this.caller = caller;
            this.hooksAtEntry = hooksAtEntry;
        }

        // The interpreter passes no block to trace hooks, so the block is told apart by its file and name
        private boolean isBlock(String file, String blockName) {
            return scope.getFile().equals(file) && scope.getTraceName().equals(blockName);
        }

        private void trace(ThreadContext context, RubyEvent event, IRubyObject value, String file, int line) {
            IRRuntimeHelpers.callTrace(context, method.getImplementationClass(), value, event, method.getName(), file, line);
        }
    }

    private IRubyObject callTraced(ThreadContext context, IRClosure scope, IRubyObject self, RubyModule klazz, IRubyObject[] args, Block block) {
        Call call = new Call(this, scope, context.getProcMethodCall(), context.traceEvents.hasEventHooks());
        context.setProcMethodCall(call);

        IRubyObject value = context.nil;
        try {
            value = callProc(context, self, klazz, args, block);
            return value;
        } finally {
            context.setProcMethodCall(call.caller);

            // A block that failed its positional arity check never started, so it fires no :return either
            boolean started = call.frame != null || !call.hooksAtEntry;
            // The block left without :b_return (return, break or an exception), or hooks were enabled during the call.
            if (started && !call.returned) {
                call.trace(context, RubyEvent.RETURN, value, scope.getFile(), traceReturnLine());
            }
        }
    }

    /**
     * Before a block fires :b_call: if it is the block of the define_method method being called, fire the method's
     * :call from the block's frame.
     */
    public static void traceCall(ThreadContext context, String file, int line, String blockName) {
        Call call = context.getProcMethodCall();
        // Once hooks are enabled during the call, a later run of the same block is a plain call of the proc
        if (call == null || !call.hooksAtEntry || call.frame != null || !call.isBlock(file, blockName)) return;

        call.frame = context.getCurrentFrame();
        call.trace(context, RubyEvent.CALL, context.nil, file, line);
    }

    /**
     * After a block fires :b_return: if it is the block of the define_method method being called, fire the method's
     * :return from the block's frame.
     */
    public static void traceReturn(ThreadContext context, String file, int line, String blockName, IRubyObject value) {
        Call call = context.getProcMethodCall();
        // Blocks created in the method share its frame, so check the block too
        if (call == null || call.returned || call.frame != context.getCurrentFrame() || !call.isBlock(file, blockName)) return;

        call.returned = true;
        call.trace(context, RubyEvent.RETURN, value, file, line);
    }

    private IRubyObject callProc(ThreadContext context, IRubyObject self, RubyModule klazz, IRubyObject[] args, Block block) {
        if (methodCoverage == null) return proc.call(context, args, self, klazz, block);

        // A def checks arity inside its body, after ReceiveMethodCoverageInstr has taken the counter. A lambda checks
        // arity in Java, before the body runs. If that check fails, the counter must not stay pending on the thread.
        // Otherwise the next run of this block, such as a plain call of the proc, would take it.
        prepareMethodCoverage(context);
        try {
            return proc.call(context, args, self, klazz, block);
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

    /**
     * The line of this method's :return when its block fires no :b_return, the last line of its block. Only for a
     * block with Ruby code ({@link #getClosure()} is not null).
     *
     * @return the 1-based line (IR lines are 0-based)
     */
    public int traceReturnLine() {
        return closure.getEndLine() + 1;
    }
}
