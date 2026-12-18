package org.jruby.test;

import org.jruby.runtime.builtin.IRubyObject;

public class TestRubyRegexp extends Base {

    private IRubyObject evalRuby(String script) {
        return context.runtime.evalScriptlet(script);
    }

    // Regexps that JRuby makes itself cannot be unfrozen, even from Java.
    public void testInternalRegexpsStayFrozen() {
        String[] scripts = {
                "/a/",
                "x = 'b'; /a#{x}/",
                "'abc'.match('b').regexp",
                "'abc'.gsub('b', ''); $~.regexp",
        };
        for (String script : scripts) {
            IRubyObject regexp = evalRuby(script);
            regexp.setFrozen(false);
            assertTrue(script, regexp.isFrozen());
        }
    }

    // A Regexp made from a String pattern is equal to the one Regexp.new makes, including options and encoding.
    public void testRegexpFromStringPatternMatchesRegexpNew() {
        String[][] pairs = {
                { "'abc'.match('b').regexp", "Regexp.new('b')" },
                { "'aéc'.match('é').regexp", "Regexp.new('é')" },
                { "'abc'.b.match('b'.b).regexp", "Regexp.new('b'.b)" },
                { "'abc'.gsub('b', ''); $~.regexp", "Regexp.new('b')" },
        };
        for (String[] pair : pairs) {
            assertTrue(pair[0], evalRuby("(" + pair[0] + ") == (" + pair[1] + ")").isTrue());
        }
    }
}
