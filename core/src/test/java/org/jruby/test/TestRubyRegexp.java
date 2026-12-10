package org.jruby.test;

import org.jruby.Ruby;
import org.jruby.RubyInstanceConfig;
import org.jruby.RubyRegexp;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.ByteList;

public class TestRubyRegexp extends Base {

    private IRubyObject evalRuby(String script) {
        return context.runtime.evalScriptlet(script);
    }

    // Regexps that JRuby makes itself are frozen.
    public void testInternalRegexpsAreFrozen() {
        String[] scripts = {
                "/a/",
                "x = 'b'; /a#{x}/",
                "'abc'.match('b').regexp",
                "'abc'.gsub('b', ''); $~.regexp",
        };
        for (String script : scripts) {
            assertTrue(script, evalRuby(script).isFrozen());
        }

        Ruby runtime = context.runtime;
        assertTrue("newRegexp(Ruby, ByteList)", RubyRegexp.newRegexp(runtime, new ByteList("a".getBytes())).isFrozen());
    }

    // Internal Regexps (Date's parser, Complex and Rational parsing) are frozen too. With ObjectSpace on, Ruby can find them.
    public void testNoUnfrozenRegexpsInObjectSpace() {
        RubyInstanceConfig config = new RubyInstanceConfig();
        config.setObjectSpaceEnabled(true);
        Ruby runtime = Ruby.newInstance(config);
        try {
            IRubyObject unfrozen = runtime.evalScriptlet(
                    "require 'date'\n" +
                    "Date._parse('2001-02-03'); Date._parse('Sat Aug 28 02:55:50 +09:00 1999'); Date._parse('3/2/2001')\n" +
                    "Complex('1+2i'); Rational('1/3'); '1_000+2i'.to_c; '1e3'.to_r\n" +
                    "ObjectSpace.each_object(Regexp).select { |r| r.class == Regexp && !r.frozen? }.map(&:inspect).join(' ')");
            assertEquals("", unfrozen.toString());
        } finally {
            runtime.tearDown();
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
