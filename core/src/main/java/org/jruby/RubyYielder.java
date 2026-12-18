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

package org.jruby;

import org.jruby.anno.CRuby;
import org.jruby.anno.JRubyClass;
import org.jruby.anno.JRubyMethod;
import org.jruby.runtime.Block;
import org.jruby.runtime.BlockCallback;
import org.jruby.runtime.CallBlock19;
import org.jruby.runtime.ClassIndex;
import org.jruby.runtime.Signature;
import org.jruby.runtime.ThreadContext;

import static org.jruby.api.Error.argumentError;
import static org.jruby.runtime.Visibility.*;
import org.jruby.runtime.builtin.IRubyObject;

@JRubyClass(name = "Enumerator::Yielder")
public class RubyYielder extends RubyObject {
    private Block block;

    public static RubyClass createYielderClass(ThreadContext context, RubyClass Object, RubyClass Enumerator) {
        return Enumerator.defineClassUnder(context, "Yielder", Object, RubyYielder::new).
                kindOf(new RubyModule.JavaClassKindOf(RubyYielder.class)).
                classIndex(ClassIndex.YIELDER).
                defineMethods(context, RubyYielder.class);
    }

    public RubyYielder(Ruby runtime, RubyClass klass) {
        super(runtime, klass);
    }

    public RubyYielder(Ruby runtime) {
        super(runtime, runtime.getYielder());
    }

    public static RubyYielder newYielder(ThreadContext context, final Block block) {
        Ruby runtime = context.runtime;
        RubyYielder yielder = new RubyYielder(runtime, runtime.getYielder());

        if (!block.isGiven()) {
            throw context.runtime.newLocalJumpError(RubyLocalJumpError.Reason.NOREASON, context.nil, "no block given");
        }

        yielder.initialize(context, CallBlock19.newCallClosure(
                yielder,
                yielder.metaClass,
                Signature.NO_ARGUMENTS,
                new BlockCallbackImpl(RubyProc.newProc(context.runtime, block, block.type == Block.Type.NORMAL ? Block.Type.PROC : block.type)),
                context));

        return yielder;
    }

    private static class BlockCallbackImpl implements BlockCallback {

        private final RubyProc proc;

        BlockCallbackImpl(RubyProc proc) {
            this.proc = proc;
        }

        public IRubyObject call(ThreadContext context, IRubyObject[] args, Block inner) {
            return proc.call(context, args, inner);
        }

        @Override
        public IRubyObject call(ThreadContext context, IRubyObject arg, Block inner) {
            return proc.call(context, arg, inner);
        }

    }

    @JRubyMethod(visibility = PRIVATE)
    public IRubyObject initialize(ThreadContext context, Block block) {
        Ruby runtime = context.runtime;
        if (!block.isGiven()) throw runtime.newLocalJumpErrorNoBlock();
        this.block = block;
        return this;
    }

    @JRubyMethod(rest = true, keywords = true)
    public IRubyObject yield(ThreadContext context, IRubyObject[] args) {
        if (block == null) throw argumentError(context, "uninitialized yielder");
        return block.yieldValues(context, args);
    }

    @CRuby(value = "yielder_yield_push", file = "enumerator.c")
    @JRubyMethod(name = "<<")
    public IRubyObject op_lshift(ThreadContext context, IRubyObject arg) {
        this.yield(context, new IRubyObject[] { arg });
        return this;
    }

    @Deprecated(since = "10.0.9.0")
    public IRubyObject op_lshift(ThreadContext context, IRubyObject[] args) {
        this.yield(context, args);
        return this;
    }

    @JRubyMethod(name = "to_proc")
    public IRubyObject to_proc(ThreadContext context) {
        return RubyProc.newProc(context.runtime, CallBlock19.newCallClosure(this, this.getMetaClass(), Signature.OPTIONAL, new BlockCallback() {
            @Override
            public IRubyObject call(ThreadContext context, IRubyObject[] args, Block block) {
                return RubyYielder.this.yield(context, args);
            }
        }, context), Block.Type.PROC);
    }
}
