/*
 ***** BEGIN LICENSE BLOCK *****
 * Version: EPL 2.0/GPL 2.0/LGPL 2.1
 *
 * The contents of this file are subject to the Eclipse Public
 * License Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of
 * the License at http://www.eclipse.org/legal/epl-v20.html
 *
 * Software distributed under the License is distributed on an "AS
 * IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing
 * rights and limitations under the License.
 * 
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"),
 * or the GNU Lesser General Public License Version 2.1 or later (the "LGPL"),
 * in which case the provisions of the GPL or the LGPL are applicable instead
 * of those above. If you wish to allow use of your version of this file only
 * under the terms of either the GPL or the LGPL, and not to allow others to
 * use your version of this file under the terms of the EPL, indicate your
 * decision by deleting the provisions above and replace them with the notice
 * and other provisions required by the GPL or the LGPL. If you do not delete
 * the provisions above, a recipient may use your version of this file under
 * the terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/

package org.jruby.runtime.invokedynamic;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.invoke.SwitchPoint;

import static java.lang.invoke.MethodHandles.*;
import static java.lang.invoke.MethodType.*;
import static org.jruby.api.Convert.asFixnum;
import static org.jruby.util.CodegenUtils.p;
import static org.jruby.util.CodegenUtils.sig;

import com.headius.invokebinder.Binder;
import org.jruby.Ruby;
import org.jruby.RubyClass;
import org.jruby.RubyFixnum;
import org.jruby.RubyFloat;
import org.jruby.RubyNumeric;
import org.jruby.ir.targets.indy.Bootstrap;
import org.jruby.ir.targets.indy.InvokeSite;
import org.jruby.ir.targets.indy.SelfInvokeSite;
import org.jruby.ir.targets.simple.NormalInvokeSite;
import org.jruby.runtime.CallType;
import org.jruby.runtime.MethodIndex;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.runtime.callsite.CacheEntry;
import org.jruby.runtime.callsite.SwitchPointCache;
import org.jruby.util.JavaNameMangler;
import org.jruby.util.StringSupport;
import org.jruby.util.cli.Options;
import org.jruby.util.log.Logger;
import org.jruby.util.log.LoggerFactory;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;

public class MathLinker {

    private static final Logger LOG = LoggerFactory.getLogger(MathLinker.class);
    public static final Lookup LOOKUP = lookup();
    public static final Handle FIXNUM_OPERATOR_BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            p(MathLinker.class),
            "fixnumOperatorBootstrap",
            Bootstrap.BOOTSTRAP_LONG_STRING_INT_SIG,
            false);
    public static final Handle FLOAT_OPERATOR_BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            p(MathLinker.class),
            "floatOperatorBootstrap",
            Bootstrap.BOOTSTRAP_DOUBLE_STRING_INT_SIG,
            false);

    public static final Handle FIXNUM_BINARY_OPERATOR_BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            p(MathLinker.class),
            "fixnumBinaryOperatorBootstrap",
            sig(CallSite.class, Lookup.class, String.class, MethodType.class, int.class, String.class, int.class),
            false);

    static { // enable DEBUG output
        if (Options.INVOKEDYNAMIC_LOG_BINDING.load()) LOG.setDebugEnable(true);
    }
    private static final boolean LOG_BINDING = LOG.isDebugEnabled();

    public static final MethodHandle FIXNUM_TEST =
            Binder
                    .from(methodType(boolean.class, IRubyObject.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "fixnumTest");
    public static final MethodHandle FLOAT_TEST =
            Binder
                    .from(methodType(boolean.class, IRubyObject.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "floatTest");
    public static final MethodHandle FIXNUM_OPERATOR =
            Binder
                    .from(methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, JRubyCallSite.class, long.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "fixnumOperator");
    public static final MethodHandle FLOAT_OPERATOR = Binder.from(methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, JRubyCallSite.class, double.class)).invokeStaticQuiet(lookup(), MathLinker.class, "floatOperator");

    private static final CallType[] CALL_TYPES = CallType.values();

    private static final int[] ARG_2_TO_0 = new int[] { 2 }; // MethodHandles.permuteArguments clones the array
    public static final MethodHandle FLOAT_TEST_ARG_2_TO_0 = permuteArguments(FLOAT_TEST, methodType(boolean.class, ThreadContext.class, IRubyObject.class, IRubyObject.class), ARG_2_TO_0);
    public static final MethodHandle FIXNUM_TEST_ARG_2_TO_0 = permuteArguments(FIXNUM_TEST, methodType(boolean.class, ThreadContext.class, IRubyObject.class, IRubyObject.class), ARG_2_TO_0);

    public static CallSite fixnumOperatorBootstrap(Lookup lookup, String name, MethodType type, long value, int callType, String file, int line) throws NoSuchMethodException, IllegalAccessException {
        String operator = JavaNameMangler.demangleMethodName(StringSupport.split(name, ':').get(1));
        JRubyCallSite site = MATH_STRATEGY.newSite(lookup, type, CALL_TYPES[callType], file, line, operator);

        MethodHandle target = FIXNUM_OPERATOR;
        target = insertArguments(target, 3, site, value);

        site.setTarget(target);
        return site;
    }

    public static final MethodHandle FIXNUM_BINARY_OPERATOR =
            Binder
                    .from(methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, JRubyCallSite.class, int.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "fixnumBinaryOperator");
    private static final MethodHandle FIXNUMS_TEST =
            Binder
                    .from(methodType(boolean.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, IRubyObject.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "fixnumsTest");
    private static final MethodHandle FIXNUM_VALUE =
            Binder
                    .from(methodType(long.class, IRubyObject.class))
                    .invokeStaticQuiet(lookup(), MathLinker.class, "fixnumValue");

    // An operator site like a + b, where the argument is not a literal. The first call binds the site: to the
    // fixnum_op_* method for the operator if both operands are Fixnums and the operator is the builtin one, or to a
    // normal call site otherwise.
    public static CallSite fixnumBinaryOperatorBootstrap(Lookup lookup, String name, MethodType type, int flags, String file, int line) {
        String operator = JavaNameMangler.demangleMethodName(StringSupport.split(name, ':').get(1));
        JRubyCallSite site = MATH_STRATEGY.newSite(lookup, type, CallType.NORMAL, file, line, operator);

        site.setTarget(insertArguments(FIXNUM_BINARY_OPERATOR, 4, site, flags));
        return site;
    }

    public static CallSite floatOperatorBootstrap(Lookup lookup, String name, MethodType type, double value, int callType, String file, int line) throws NoSuchMethodException, IllegalAccessException {
        String operator = JavaNameMangler.demangleMethodName(StringSupport.split(name, ':').get(1));
        JRubyCallSite site = MATH_STRATEGY.newSite(lookup, type, CALL_TYPES[callType], file, line, operator);

        MethodHandle target = FLOAT_OPERATOR;

        target = insertArguments(target, 3, site, value);

        site.setTarget(target);
        return site;
    }

    public static IRubyObject fixnumBinaryOperator(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg, JRubyCallSite site, int flags) throws Throwable {
        return MATH_STRATEGY.fixnumBinaryOperator(context, caller, self, arg, site, flags);
    }

    public static IRubyObject fixnumOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite site, long value) throws Throwable {
        return MATH_STRATEGY.fixnumOperator(context, caller, self, site, value);
    }

    public static IRubyObject floatOperator (ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite site, double value) throws Throwable {
        return MATH_STRATEGY.floatOperator(context, caller, self, site, value);
    }

    static boolean fixnumsTest(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg) {
        return self instanceof RubyFixnum && arg instanceof RubyFixnum;
    }

    static long fixnumValue(IRubyObject fixnum) {
        return ((RubyFixnum) fixnum).getValue();
    }

    interface MathStrategy<T> {
        JRubyCallSite<T> newSite(Lookup lookup, MethodType type, CallType callType, String file, int line, String name);
        IRubyObject fixnumBinaryOperator(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg, JRubyCallSite<T> site, int flags) throws Throwable;
        IRubyObject fixnumOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<T> site, long value) throws Throwable;
        IRubyObject floatOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<T> site, double value) throws Throwable;
        IRubyObject callMethod(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<T> site, RubyNumeric value);
    }

    private static final MathStrategy CHAINED = new MathStrategy<SwitchPointCache>() {
        public JRubyCallSite<SwitchPointCache> newSite(Lookup lookup, MethodType type, CallType callType, String file, int line, String name) {
            return new JRubyCallSite<>(lookup, type, callType, file, line, name, SwitchPointCache.NULL_CACHE);
        }

        public IRubyObject fixnumBinaryOperator(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg, JRubyCallSite<SwitchPointCache> site, int flags) throws Throwable {
            String operator = site.name;

            MethodHandle fallback = NormalInvokeSite.newSite(LOOKUP, operator, site.type(), false, flags, site.file(), site.line()).dynamicInvoker();
            MethodHandle target;

            SwitchPointCache entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFixnum) || !(arg instanceof RubyFixnum) || entry == null || !entry.method().isBuiltin()) {
                target = fallback;

                if (LOG_BINDING) LOG.debug(operator + "\tFixnum binary operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String name = "fixnum_" + MethodIndex.getFastFixnumOpsMethod(operator);

                target = lookup().findStatic(MathLinker.class, name, methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, long.class));
                target = filterArguments(target, 3, FIXNUM_VALUE);
                target = guardWithTest(FIXNUMS_TEST, target, fallback);
                for (SwitchPoint switchPoint : entry.switchPoints()) {
                    target = switchPoint.guardWithTest(target, fallback);
                }

                if (LOG_BINDING) LOG.debug(name + "\tFixnum binary operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            site.setTarget(target);

            return (IRubyObject) target.invokeWithArguments(context, caller, self, arg);
        }

        public IRubyObject fixnumOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<SwitchPointCache> site, long value) throws Throwable {
            String operator = site.name;

            MethodHandle target = null;

            MethodHandle fallback = fallback(site, asFixnum(context, value));

            SwitchPointCache entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFixnum) || entry == null || !entry.method().isBuiltin()) {
                site.setTarget(target = fallback); // invalid - fallback on slow-path

                if (LOG_BINDING)
                    LOG.debug(site.name + "\tFixnum operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String opMethod = MethodIndex.getFastFixnumOpsMethod(operator);
                String name = "fixnum_" + opMethod;

                if (operator.equals("+") || operator.equals("-")) {
                    MethodType type = methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class);
                    if (value == 1) {
                        name += "_one";
                        target = lookup().findStatic(MathLinker.class, name, type);
                    } else if (value == 2) {
                        name += "_two";
                        target = lookup().findStatic(MathLinker.class, name, type);
                    }
                }

                if (target == null) target = findTargetImpl(name, IRubyObject.class, value);

                // confirm it's still a Fixnum
                target = guardWithTest(FIXNUM_TEST_ARG_2_TO_0, target, fallback);
                for (SwitchPoint switchPoint : entry.switchPoints()) {
                    target = switchPoint.guardWithTest(target, fallback);
                }
                site.setTarget(target);

                if (LOG_BINDING)
                    LOG.debug(name + "\tFixnum operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            return (IRubyObject) target.invokeWithArguments(context, caller, self);
        }

        public IRubyObject floatOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<SwitchPointCache> site, double value) throws Throwable {
            Ruby runtime = context.runtime;
            String operator = site.name;

            MethodHandle target;

            MethodHandle fallback = fallback(site, runtime.newFloat(value));

            SwitchPointCache entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFloat) || entry == null || !entry.method().isBuiltin()) {
                site.setTarget(target = fallback); // invalid - fallback on slow-path

                if (LOG_BINDING)
                    LOG.debug(site.name + "\tFloat operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String opMethod = MethodIndex.getFastFloatOpsMethod(operator);
                String name = "float_" + opMethod;

                target = findTargetImpl(name, IRubyObject.class, value);

                // confirm it's still a Float
                target = guardWithTest(FLOAT_TEST_ARG_2_TO_0, target, fallback);
                for (SwitchPoint switchPoint : entry.switchPoints()) {
                    target = switchPoint.guardWithTest(target, fallback);
                }
                site.setTarget(target);

                if (LOG_BINDING)
                    LOG.debug(name + "\tFloat operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            return (IRubyObject) target.invokeWithArguments(context, caller, self);
        }

        public IRubyObject callMethod(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<SwitchPointCache> site, RubyNumeric value) {
            String operator = site.name;
            RubyClass selfClass = InvokeDynamicSupport.pollAndGetClass(context, self);
            SwitchPointCache entry = searchWithCache(operator, caller, selfClass, site);
            if (entry == null || entry.method().isUndefined()) { // method_missing
                return InvokeDynamicSupport.callMethodMissing(CacheEntry.NULL_CACHE, site.callType, context, self, operator, value);
            }
            return entry.method().call(context, self, entry.sourceModule(), operator, value);
        }

        private static SwitchPointCache searchWithCache(final String operator, IRubyObject caller, RubyClass selfClass, JRubyCallSite<SwitchPointCache> site) {
            SwitchPointCache cache = site.entry;
            if (!cache.typeOk(selfClass)) {
                cache = selfClass.search(operator);
                if (InvokeDynamicSupport.methodMissing(cache.cacheEntry(), site.callType, operator, caller)) {
                    return null; // TODO rework method-missing
                }
                site.entry = cache;
            }
            return cache;
        }
    };

    private static final MathStrategy<CacheEntry> LEGACY = new MathStrategy<CacheEntry>() {
        public JRubyCallSite<CacheEntry> newSite(Lookup lookup, MethodType type, CallType callType, String file, int line, String name) {
            return new JRubyCallSite<>(lookup, type, callType, file, line, name, CacheEntry.NULL_CACHE);
        }

        public IRubyObject fixnumBinaryOperator(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject arg, JRubyCallSite<CacheEntry> site, int flags) throws Throwable {
            String operator = site.name;

            MethodHandle fallback = NormalInvokeSite.newSite(LOOKUP, operator, site.type(), false, flags, site.file(), site.line()).dynamicInvoker();
            MethodHandle target;

            SwitchPoint switchPoint = (SwitchPoint) self.getMetaClass().getInvalidator().getData();
            CacheEntry entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFixnum) || !(arg instanceof RubyFixnum) || entry == null || !entry.method.isBuiltin()) {
                target = fallback;

                if (LOG_BINDING) LOG.debug(operator + "\tFixnum binary operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String name = "fixnum_" + MethodIndex.getFastFixnumOpsMethod(operator);

                target = lookup().findStatic(MathLinker.class, name, methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, long.class));
                target = filterArguments(target, 3, FIXNUM_VALUE);
                target = guardWithTest(FIXNUMS_TEST, target, fallback);
                target = switchPoint.guardWithTest(target, fallback);

                if (LOG_BINDING) LOG.debug(name + "\tFixnum binary operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            site.setTarget(target);

            return (IRubyObject) target.invokeWithArguments(context, caller, self, arg);
        }

        public IRubyObject fixnumOperator(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<CacheEntry> site, long value) throws Throwable {
            String operator = site.name;

            MethodHandle target = null;

            MethodHandle fallback = fallback(site, asFixnum(context, value));

            SwitchPoint switchPoint = (SwitchPoint) self.getMetaClass().getInvalidator().getData();
            CacheEntry entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFixnum) || entry == null || !entry.method.isBuiltin()) {
                site.setTarget(target = fallback); // invalid - fallback on slow-path

                if (LOG_BINDING)
                    LOG.debug(site.name + "\tFixnum operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String opMethod = MethodIndex.getFastFixnumOpsMethod(operator);
                String name = "fixnum_" + opMethod;

                if (operator.equals("+") || operator.equals("-")) {
                    MethodType type = methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class);
                    if (value == 1) {
                        name += "_one";
                        target = lookup().findStatic(MathLinker.class, name, type);
                    } else if (value == 2) {
                        name += "_two";
                        target = lookup().findStatic(MathLinker.class, name, type);
                    }
                }

                if (target == null) target = findTargetImpl(name, IRubyObject.class, value);

                // confirm it's still a Fixnum
                target = guardWithTest(FIXNUM_TEST_ARG_2_TO_0, target, fallback);
                target = switchPoint.guardWithTest(target, fallback);
                site.setTarget(target);

                if (LOG_BINDING)
                    LOG.debug(name + "\tFixnum operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            return (IRubyObject) target.invokeWithArguments(context, caller, self);
        }

        public IRubyObject floatOperator (ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<CacheEntry> site, double value) throws Throwable {
            Ruby runtime = context.runtime;
            String operator = site.name;

            MethodHandle target;

            MethodHandle fallback = fallback(site, runtime.newFloat(value));

            SwitchPoint switchPoint = (SwitchPoint) self.getMetaClass().getInvalidator().getData();
            CacheEntry entry = searchWithCache(operator, caller, self.getMetaClass(), site);

            if (!(self instanceof RubyFloat) || entry == null || !entry.method.isBuiltin()) {
                site.setTarget(target = fallback); // invalid - fallback on slow-path

                if (LOG_BINDING)
                    LOG.debug(site.name + "\tFloat operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound to normal invocation");
            } else {
                String opMethod = MethodIndex.getFastFloatOpsMethod(operator);
                String name = "float_" + opMethod;

                target = findTargetImpl(name, IRubyObject.class, value);

                // confirm it's still a Float
                target = guardWithTest(FLOAT_TEST_ARG_2_TO_0, target, fallback);
                target = switchPoint.guardWithTest(target, fallback);
                site.setTarget(target);

                if (LOG_BINDING)
                    LOG.debug(name + "\tFloat operation at site #" + site.siteID + " (" + site.file() + ":" + site.line() + ") bound directly");
            }

            return (IRubyObject) target.invokeWithArguments(context, caller, self);
        }

        public IRubyObject callMethod(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite<CacheEntry> site, RubyNumeric value) {
            String operator = site.name;
            RubyClass selfClass = InvokeDynamicSupport.pollAndGetClass(context, self);
            CacheEntry entry = searchWithCache(operator, caller, selfClass, site);
            if (entry == null || entry.method.isUndefined()) { // method_missing
                return InvokeDynamicSupport.callMethodMissing(CacheEntry.NULL_CACHE, site.callType, context, self, operator, value);
            }
            return entry.method.call(context, self, entry.sourceModule, operator, value);
        }

        private static CacheEntry searchWithCache(final String operator, IRubyObject caller, RubyClass selfClass, JRubyCallSite<CacheEntry> site) {
            CacheEntry cache = site.entry;
            if (!cache.typeOk(selfClass)) {
                cache = selfClass.searchWithCache(operator);
                if (InvokeDynamicSupport.methodMissing(cache, site.callType, operator, caller)) {
                    return null; // TODO rework method-missing
                }
                site.entry = cache;
            }
            return cache;
        }
    };

    private static final MathStrategy MATH_STRATEGY = switch (Options.INVOKEDYNAMIC_CACHING_STRATEGY.load()) {
        case LEGACY -> LEGACY;
        case CHAINED -> CHAINED;
    };

    // The slow path for an operator site, used when the receiver isn't a Fixnum or Float or the operator has been
    // redefined. A functional call, like self + 1, may call a private operator, so it falls back on a self call site,
    // which takes no caller. Anything else falls back on a normal call site.
    private static MethodHandle fallback(JRubyCallSite site, IRubyObject arg) {
        Binder binder = Binder.from(site.type()).append(IRubyObject.class, arg);

        if (site.callType == CallType.FUNCTIONAL || site.callType == CallType.VARIABLE) {
            MethodType selfType = methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class);
            InvokeSite selfSite = new SelfInvokeSite(selfType, site.name, site.callType, 0, site.file(), site.line());
            InvokeSite.bootstrap(selfSite, LOOKUP);

            return binder.drop(1).invoke(selfSite.dynamicInvoker());
        }

        MethodType fallbackType = site.type().appendParameterTypes(IRubyObject.class);
        CallSite normalSite = NormalInvokeSite.newSite(LOOKUP, site.name, fallbackType, false, 0, site.file(), site.line());

        return binder.invoke(normalSite.dynamicInvoker());
    }

    static boolean fixnumTest(IRubyObject self) {
        return self instanceof RubyFixnum;
    }

    static IRubyObject fixnumOperatorFail(ThreadContext context, IRubyObject caller, IRubyObject self, JRubyCallSite site, RubyFixnum value) throws Throwable {
        return MATH_STRATEGY.callMethod(context, caller, self, site, value);
    }

    public static IRubyObject fixnum_op_plus(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_plus(context, value);
    }

    public static IRubyObject fixnum_op_minus(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_minus(context, value);
    }

    public static IRubyObject fixnum_op_mul(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_mul(context, value);
    }

    public static IRubyObject fixnum_op_mod(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_mod(context, value);
    }

    public static IRubyObject fixnum_op_div(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_div(context, value);
    }

    public static IRubyObject fixnum_op_equal(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_equal(context, value);
    }

    public static IRubyObject fixnum_op_not_equal(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_not_equal(context, value);
    }

    public static IRubyObject fixnum_op_lt(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_lt(context, value);
    }

    public static IRubyObject fixnum_op_le(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_le(context, value);
    }

    public static IRubyObject fixnum_op_gt(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_gt(context, value);
    }

    public static IRubyObject fixnum_op_ge(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_ge(context, value);
    }

    public static IRubyObject fixnum_op_cmp(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_cmp(context, value);
    }

    public static IRubyObject fixnum_op_and(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_and(context, value);
    }

    public static IRubyObject fixnum_op_or(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_or(context, value);
    }

    public static IRubyObject fixnum_op_xor(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_xor(context, value);
    }

    public static IRubyObject fixnum_op_rshift(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_rshift(context, value);
    }

    public static IRubyObject fixnum_op_lshift(ThreadContext context, IRubyObject caller, IRubyObject self, long value) throws Throwable {
        return ((RubyFixnum)self).op_lshift(context, value);
    }

    public static IRubyObject fixnum_op_plus_one(ThreadContext context, IRubyObject caller, IRubyObject self) throws Throwable {
        return ((RubyFixnum)self).op_plus_one(context);
    }

    public static IRubyObject fixnum_op_minus_one(ThreadContext context, IRubyObject caller, IRubyObject self) throws Throwable {
        return ((RubyFixnum)self).op_minus_one(context);
    }

    public static IRubyObject fixnum_op_plus_two(ThreadContext context, IRubyObject caller, IRubyObject self) throws Throwable {
        return ((RubyFixnum)self).op_plus_two(context);
    }

    public static IRubyObject fixnum_op_minus_two(ThreadContext context, IRubyObject caller, IRubyObject self) throws Throwable {
        return ((RubyFixnum)self).op_minus_two(context);
    }

    static boolean floatTest(IRubyObject self) {
        return self instanceof RubyFloat;
    }

    public static IRubyObject float_op_plus(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_plus(context, value);
    }

    public static IRubyObject float_op_minus(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_minus(context, value);
    }

    public static IRubyObject float_op_mul(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_mul(context, value);
    }

    public static IRubyObject float_op_mod(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_mod(context, value);
    }

    public static IRubyObject float_op_div(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_div(context, value);
    }

    public static IRubyObject float_op_equal(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_equal(context, value);
    }

    public static IRubyObject float_op_lt(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_lt(context, value);
    }

    public static IRubyObject float_op_le(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_le(context, value);
    }

    public static IRubyObject float_op_gt(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_gt(context, value);
    }

    public static IRubyObject float_op_ge(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_ge(context, value);
    }

    public static IRubyObject float_op_cmp(ThreadContext context, IRubyObject caller, IRubyObject self, double value) throws Throwable {
        return ((RubyFloat)self).op_cmp(context, value);
    }

    private static MethodHandle findTargetImpl(final String name, Class<?> returnType, final long value) throws NoSuchMethodException, IllegalAccessException {
        MethodType type = methodType(returnType, ThreadContext.class, IRubyObject.class, IRubyObject.class);
        type = type.insertParameterTypes(3, long.class);
        MethodHandle target = lookup().findStatic(MathLinker.class, name, type);
        return insertArguments(target, 3, value);
    }

    private static MethodHandle findTargetImpl(final String name, Class<?> returnType, final double value) throws NoSuchMethodException, IllegalAccessException {
        MethodType type = methodType(returnType, ThreadContext.class, IRubyObject.class, IRubyObject.class);
        type = type.insertParameterTypes(3, double.class);
        MethodHandle target = lookup().findStatic(MathLinker.class, name, type);
        return insertArguments(target, 3, value);
    }
}
