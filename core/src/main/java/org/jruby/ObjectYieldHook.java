package org.jruby;

import org.jruby.runtime.Block;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;

public class ObjectYieldHook {
    public static void yieldOnce(ThreadContext context, IRubyObject cls, IRubyObject obj, Block block) {
        // a MethodEntry request gets filed for this so the obj will keep changing by the debugger
        if (obj.getMetaClass().getRealClass() == cls) block.yield(context, obj);
    }
}
