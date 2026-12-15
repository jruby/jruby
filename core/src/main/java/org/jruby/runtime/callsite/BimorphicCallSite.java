package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.runtime.CallType;
import org.jruby.runtime.builtin.IRubyObject;

import static org.jruby.RubyBasicObject.getMetaClass;

/**
 * A bi-morphic call-site.
 *
 * <p>Note: used as a base for mixed Fixnum/Float ops</p>
 */
abstract class BimorphicCallSite extends CachingCallSite {

    protected SwitchPointCache secondaryCache = SwitchPointCache.NULL_CACHE;

    public BimorphicCallSite(String methodName) {
        this(methodName, CallType.NORMAL);
    }

    public BimorphicCallSite(String methodName, CallType callType) {
        super(methodName, callType);
    }

    public final SwitchPointCache getSecondaryCache() {
        return secondaryCache;
    }

    protected SwitchPointCache setSecondaryCache(SwitchPointCache entry, IRubyObject self) {
        return secondaryCache = entry;
    }

    public final SwitchPointCache retrieveSecondaryCache(IRubyObject self) {
        RubyClass selfType = getMetaClass(self);
        SwitchPointCache cache = this.secondaryCache;
        if (cache.typeOk(selfType)) {
            return cache;
        }
        return cacheAndGetSecondary(self, selfType, methodName);
    }

    public boolean isSecondaryBuiltin(IRubyObject self) {
        RubyClass selfType = getMetaClass(self);
        SwitchPointCache cache = this.secondaryCache;
        if (cache.typeOk(selfType)) {
            return cache.method().isBuiltin();
        }
        return cacheAndGetSecondary(self, selfType, methodName).method().isBuiltin(); // false for method.isUndefined()
    }

    private SwitchPointCache cacheAndGetSecondary(IRubyObject self, RubyClass selfType, String methodName) {
        SwitchPointCache entry = selfType.search(methodName);
        if (!entry.method().isUndefined()) entry = setSecondaryCache(entry, self);
        return entry;
    }

}
