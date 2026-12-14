package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.RubyModule;
import org.jruby.internal.runtime.methods.DynamicMethod;

import java.lang.invoke.SwitchPoint;

public record SwitchPointCache(SwitchPoint[] switchPoints, CacheEntry cacheEntry) {
    public static final SwitchPointCache NULL_CACHE = new SwitchPointCache(new SwitchPoint[0], CacheEntry.NULL_CACHE);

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
}
