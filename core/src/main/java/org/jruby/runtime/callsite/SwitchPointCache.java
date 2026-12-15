package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.RubyModule;
import org.jruby.internal.runtime.methods.DynamicMethod;

import java.lang.invoke.SwitchPoint;

public class SwitchPointCache {
    private final SwitchPoint[] switchPoints;
    private final CacheEntry cacheEntry;
    public static final SwitchPointCache NULL_CACHE = new SwitchPointCache(new SwitchPoint[0], CacheEntry.NULL_CACHE);

    public SwitchPointCache(SwitchPoint[] switchPoints, CacheEntry cacheEntry) {
        this.switchPoints = switchPoints;
        this.cacheEntry = cacheEntry;
    }

    public SwitchPoint[] switchPoints() {
        return switchPoints;
    }

    public CacheEntry cacheEntry() {
        return cacheEntry;
    }

    public boolean typeOk(RubyClass incomingType) {
        for (SwitchPoint switchPoint : switchPoints) {
            if (switchPoint.hasBeenInvalidated()) return false;
        }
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
