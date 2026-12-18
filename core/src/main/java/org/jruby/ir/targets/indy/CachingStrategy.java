package org.jruby.ir.targets.indy;

import org.jruby.RubyClass;
import org.jruby.runtime.callsite.CacheEntry;
import org.jruby.runtime.callsite.LookupCache;

import java.lang.invoke.SwitchPoint;

public enum CachingStrategy {
    LEGACY {
        public LookupCache acquireCache(RubyClass selfClass, String id) {
            SwitchPoint switchPoint = (SwitchPoint) selfClass.getInvalidator().getData();
            CacheEntry entry = selfClass.searchWithCache(id);
            return new LookupCache(entry, switchPoint);
        }
    },
    CHAINED {
        public LookupCache acquireCache(RubyClass selfClass, String id) {
            return selfClass.cachedLookup(id);
        }
    };

    public abstract LookupCache acquireCache(RubyClass selfClass, String id);
}
