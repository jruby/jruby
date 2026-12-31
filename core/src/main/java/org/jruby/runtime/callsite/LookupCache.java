package org.jruby.runtime.callsite;

import org.jruby.RubyClass;
import org.jruby.RubyModule;
import org.jruby.internal.runtime.methods.DynamicMethod;

import java.lang.invoke.SwitchPoint;

/**
 * A representation of a method entry plus any state necessary for invalidation. This typically will contain the
 * original method (in its captured {@link CacheEntry}) plus validation state from any descendants traversed during the
 * method lookup. As long as this cache {@link #isValid()}, the method contained here can be invoked directly against
 * the same target type without additional searches.
 *
 * Implementation note: A lookup links the SwitchPoints of every type it searched into one, so modification of any
 * of them renders this cache invalid while call sites only need a single guard. Combined lookups (method_missing,
 * refinements) carry one per lookup.
 *
 * @param cacheEntry the original CacheEntry for the method
 * @param switchPoints SwitchPoints invalidated when any type traversed while searching for the method changes
 */
public record LookupCache(CacheEntry cacheEntry, SwitchPoint... switchPoints) {
    public static final LookupCache NULL_CACHE = new LookupCache(CacheEntry.NULL_CACHE);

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
