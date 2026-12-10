package org.jruby.ast;

import org.jruby.RubySymbol;

/**
 * A {@code &nil} parameter: the method or block does not accept a block. It has no variable,
 * so {@link #getCount()} is -1 and must not be used as a slot.
 */
public class NoBlockArgNode extends BlockArgNode {
    public NoBlockArgNode(int line, RubySymbol name) {
        super(line, -1, name);
    }
}
