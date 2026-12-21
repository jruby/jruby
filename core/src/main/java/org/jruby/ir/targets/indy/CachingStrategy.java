package org.jruby.ir.targets.indy;

import org.jruby.RubyClass;
import org.jruby.parser.StaticScope;
import org.jruby.runtime.callsite.CacheEntry;
import org.jruby.runtime.callsite.LookupCache;

import java.lang.invoke.SwitchPoint;

public enum CachingStrategy {
    LEGACY {
        public LookupCache acquireCache(RubyClass selfClass, String id, StaticScope scope) {
            SwitchPoint switchPoint = (SwitchPoint) selfClass.getInvalidator().getData();
            CacheEntry entry = selfClass.searchWithRefinements(id, scope);
            return new LookupCache(entry, switchPoint);
        }
    },
    CHAINED {
        public LookupCache acquireCache(RubyClass selfClass, String id, StaticScope scope) {
            return selfClass.cachedLookupWithRefinements(id, scope);
        }
    };

    public abstract LookupCache acquireCache(RubyClass selfClass, String id, StaticScope scope);
}
