package org.jruby.ir.targets.indy;

import org.jruby.RubyClass;
import org.jruby.runtime.callsite.CacheEntry;
import org.jruby.runtime.callsite.SwitchPointCache;

import java.lang.invoke.SwitchPoint;

public enum CachingStrategy {
    LEGACY {
        public SwitchPointCache acquireCache(RubyClass selfClass, String id) {
            SwitchPoint switchPoint = (SwitchPoint) selfClass.getInvalidator().getData();
            CacheEntry entry = selfClass.searchWithCache(id);
            return new SwitchPointCache(entry, switchPoint);
        }
    },
    CHAINED {
        public SwitchPointCache acquireCache(RubyClass selfClass, String id) {
            return selfClass.search(id);
        }
    };

    public abstract SwitchPointCache acquireCache(RubyClass selfClass, String id);
}
