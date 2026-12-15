package org.jruby.runtime.callsite;

class FixnumEntry extends SwitchPointCache {
    FixnumEntry(SwitchPointCache entry) {
        super(entry.switchPoints(), entry.cacheEntry());
    }
}
