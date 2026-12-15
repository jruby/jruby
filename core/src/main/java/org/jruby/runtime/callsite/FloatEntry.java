package org.jruby.runtime.callsite;

class FloatEntry extends SwitchPointCache {
    FloatEntry(SwitchPointCache entry) {
        super(entry.switchPoints(), entry.cacheEntry());
    }
}
