package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.RubyModule;
import org.jruby.internal.runtime.methods.DynamicMethod;

import java.lang.invoke.SwitchPoint;

public record SwitchPointCache(CacheEntry cacheEntry, SwitchPoint... switchPoints) {
    public static final SwitchPointCache NULL_CACHE = new SwitchPointCache(CacheEntry.NULL_CACHE);

    public boolean typeOk(RubyClass incomingType) {
        return cacheEntry.typeOk(incomingType);
    }

    public DynamicMethod method() {
        return cacheEntry.method;
    }

    public RubyModule sourceModule() {
        return cacheEntry.sourceModule;
    }

    public int token() {
        return cacheEntry.token;
    }

    public boolean isValid() {
        for (SwitchPoint switchPoint : switchPoints) {
            if (switchPoint.hasBeenInvalidated()) return false;
        }
        return true;
    }
}
