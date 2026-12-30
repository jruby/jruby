package org.jruby.runtime.scope;

import org.jruby.parser.StaticScope;
import org.jruby.runtime.DynamicScope;

/**
 * Allocates the DynamicScope subclass specialized for one variable count.
 */
@FunctionalInterface
public interface DynamicScopeFactory {
    DynamicScope newScope(StaticScope scope, DynamicScope parent);
}
