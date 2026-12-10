package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.internal.runtime.methods.DynamicMethod;
import org.jruby.ir.IRScope;
import org.jruby.parser.StaticScope;
import org.jruby.runtime.Block;
import org.jruby.runtime.CallType;
import org.jruby.runtime.Helpers;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.Visibility;
import org.jruby.runtime.builtin.IRubyObject;

public class RefinedCachingCallSite extends CachingCallSite {
    private final StaticScope scope;
    private RefinedEntry refinedCache = RefinedEntry.EMPTY;

    // one object, so the entry and its generation are read together
    private record RefinedEntry(CacheEntry entry, int refinementGeneration) {
        static final RefinedEntry EMPTY = new RefinedEntry(CacheEntry.NULL_CACHE, -1);
    }

    public RefinedCachingCallSite(String methodName, StaticScope scope, CallType callType) {
        super(methodName, callType);

        this.scope = scope;
    }

    public RefinedCachingCallSite(String methodName, IRScope scope, CallType callType) {
        this(methodName, scope.getStaticScope(), callType);
    }

    @Override
    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject... args) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, args);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject[] args, Block block) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, args, block);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, Block block) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, block);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0, Block block) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0, block);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0, IRubyObject arg1) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0, arg1);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0, IRubyObject arg1, Block block) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0, arg1, block);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0, IRubyObject arg1, IRubyObject arg2) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0, arg1, arg2);
    }

    public IRubyObject call(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg0, IRubyObject arg1, IRubyObject arg2, Block block) {
        CacheEntry entry = refinedEntry(context, caller, getClass(self));

        return entry.method.call(context, self, entry.sourceModule, methodName, arg0, arg1, arg2, block);
    }

    private CacheEntry refinedEntry(ThreadContext context, IRubyObject caller, RubyClass selfType) {
        RefinedEntry cached = refinedCache;
        int refinementGeneration = context.runtime.getRefinementGeneration();

        if (cached.entry.typeOk(selfType) && cached.refinementGeneration == refinementGeneration) {
            return cached.entry;
        }

        return refinedEntryMiss(context, caller, selfType, refinementGeneration);
    }

    private CacheEntry refinedEntryMiss(ThreadContext context, IRubyObject caller, RubyClass selfType,
                                        int refinementGeneration) {
        // read before searching, so a concurrent change is not missed
        int token = selfType.getGeneration();
        CacheEntry entry = selfType.searchWithRefinements(methodName, scope);
        DynamicMethod method = entry.method;
        // protected access depends on the caller
        boolean callerDependent = method.getVisibility() == Visibility.PROTECTED;

        if (methodMissing(method, caller)) {
            method = Helpers.selectMethodMissing(context, selfType, method.getVisibility(), methodName, callType);
        }

        if (callerDependent) {
            return method == entry.method ? entry : new CacheEntry(method, entry.sourceModule, token);
        }

        if (method != entry.method || entry.token != token) {
            entry = new CacheEntry(method, entry.sourceModule, token);
        }
        refinedCache = new RefinedEntry(entry, refinementGeneration);

        return entry;
    }

    protected boolean methodMissing(DynamicMethod method, IRubyObject caller) {
        // doing full "normal" MM check rather than multiple refined sites by call types
        return method.isUndefined() || (!methodName.equals("method_missing") && !method.isCallableFrom(caller, callType));
    }
}
