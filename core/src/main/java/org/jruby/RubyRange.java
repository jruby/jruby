/***** BEGIN LICENSE BLOCK *****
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
 * Copyright (C) 2001 Chad Fowler <chadfowler@chadfowler.com>
 * Copyright (C) 2001 Alan Moore <alan_moore@gmx.net>
 * Copyright (C) 2001 Ed Sinjiashvili <slorcim@users.sourceforge.net>
 * Copyright (C) 2001-2004 Jan Arne Petersen <jpetersen@uni-bonn.de>
 * Copyright (C) 2002 Benoit Cerrina <b.cerrina@wanadoo.fr>
 * Copyright (C) 2002-2006 Thomas E Enebo <enebo@acm.org>
 * Copyright (C) 2002-2004 Anders Bengtsson <ndrsbngtssn@yahoo.se>
 * Copyright (C) 2004 Stefan Matthias Aust <sma@3plus4.de>
 * Copyright (C) 2005 Charles O Nutter <headius@headius.com>
 * Copyright (C) 2006 Miguel Covarrubias <mlcovarrubias@gmail.com>
 *
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"), or
 * the GNU Lesser General Public License Version 2.1 or later (the "LGPL"), in
 * which case the provisions of the GPL or the LGPL are applicable instead of
 * those above. If you wish to allow use of your version of this file only under
 * the terms of either the GPL or the LGPL, and not to allow others to use your
 * version of this file under the terms of the EPL, indicate your decision by
 * deleting the provisions above and replace them with the notice and other
 * provisions required by the GPL or the LGPL. If you do not delete the
 * provisions above, a recipient may use your version of this file under the
 * terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/

package org.jruby;


import java.io.IOException;
import java.util.List;

import org.jruby.anno.CRuby;
import org.jruby.anno.JRubyClass;
import org.jruby.anno.JRubyMethod;
import org.jruby.api.API;
import org.jruby.api.JRubyAPI;
import org.jruby.exceptions.JumpException;
import org.jruby.exceptions.RuntimeError;
import org.jruby.internal.runtime.methods.DynamicMethod;
import org.jruby.runtime.Arity;
import org.jruby.runtime.Block;
import org.jruby.runtime.BlockCallback;
import org.jruby.runtime.CallBlock;
import org.jruby.runtime.CallBlock19;
import org.jruby.runtime.CallSite;
import org.jruby.runtime.ClassIndex;
import org.jruby.runtime.Helpers;
import org.jruby.runtime.JavaSites;
import org.jruby.runtime.ObjectMarshal;
import org.jruby.runtime.Signature;
import org.jruby.runtime.ThreadContext;

import static org.jruby.RubyEnumerator.enumeratorize;
import static org.jruby.RubyEnumerator.enumeratorizeWithSize;
import static org.jruby.RubyNumeric.*;
import static org.jruby.api.Convert.*;
import static org.jruby.api.Create.*;
import static org.jruby.api.Define.defineClass;
import static org.jruby.api.Error.*;
import static org.jruby.runtime.Helpers.hashEnd;
import static org.jruby.runtime.Helpers.hashStart;
import static org.jruby.runtime.Helpers.invokeSuper;
import static org.jruby.runtime.Helpers.invokedynamic;
import static org.jruby.runtime.Helpers.murmurCombine;
import static org.jruby.runtime.Helpers.safeHashLong;

import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.runtime.builtin.Variable;
import org.jruby.runtime.callsite.RespondToCallSite;
import org.jruby.runtime.component.VariableEntry;
import org.jruby.runtime.invokedynamic.MethodNames;
import org.jruby.runtime.marshal.MarshalDumper;
import org.jruby.runtime.marshal.MarshalLoader;
import org.jruby.util.Numeric;
import org.jruby.util.TypeConverter;
import org.jruby.util.io.RubyInputStream;
import org.jruby.util.io.RubyOutputStream;

import static org.jruby.RubyEnumerator.SizeFn;

import static org.jruby.runtime.Visibility.PRIVATE;
import static org.jruby.util.RubyStringBuilder.str;
import static org.jruby.util.RubyStringBuilder.types;

@JRubyClass(name = "Range", include = "Enumerable")
public class RubyRange extends RubyObject {

    private IRubyObject begin;
    private IRubyObject end;
    private boolean isBeginless;
    private boolean isExclusive;
    private boolean isEndless;
    private boolean isInited = false;

    public static RubyClass createRangeClass(ThreadContext context, RubyClass Object, RubyModule Enumerable) {
        RubyClass Range = defineClass(context, "Range", Object, RubyRange::new).
                reifiedClass(RubyRange.class).
                marshalWith(RANGE_MARSHAL).
                kindOf(new RubyModule.JavaClassKindOf(RubyRange.class)).
                classIndex(ClassIndex.RANGE).
                include(context, Enumerable).
                defineMethods(context, RubyRange.class);

        Range.defineClassUnder(context, "BSearch", Object, OBJECT_ALLOCATOR).defineMethods(context, BSearch.class);

        Range.setConstantVisibility(context, "BSearch", true);

        return Range;
    }

    private RubyRange(Ruby runtime, RubyClass klass) {
        super(runtime, klass);
        begin = end = runtime.getNil();
    }

    public static RubyRange newRange(ThreadContext context, IRubyObject begin, IRubyObject end, boolean isExclusive) {
        RubyRange range = new RubyRange(context.runtime, context.runtime.getRange());
        range.init(context, begin, end, isExclusive);
        range.isInited = true;
        return range;
    }

    public static RubyRange newBeginlessRange(ThreadContext context, long end, boolean isExclusive) {
        Ruby runtime = context.runtime;
        RubyRange range = new RubyRange(runtime, runtime.getRange());
        range.init(context, context.nil, asFixnum(context, end), isExclusive);
        range.isInited = true;
        return range;
    }

    public static RubyRange newEndlessRange(ThreadContext context, long begin, boolean isExclusive) {
        Ruby runtime = context.runtime;
        RubyRange range = new RubyRange(runtime, runtime.getRange());
        range.init(context, asFixnum(context, begin), context.nil, isExclusive);
        range.isInited = true;
        return range;
    }

    public static RubyRange newRange(ThreadContext context, long begin, long end, boolean isExclusive) {
        Ruby runtime = context.runtime;
        RubyRange range = new RubyRange(runtime, runtime.getRange());
        range.init(context, asFixnum(context, begin), asFixnum(context, end), isExclusive);
        range.isInited = true;
        return range;
    }

    public static RubyRange newInclusiveRange(ThreadContext context, IRubyObject begin, IRubyObject end) {
        return newRange(context, begin, end, false);
    }

    public static RubyRange newInclusiveRange(ThreadContext context, long begin, long end) {
        return newRange(context, begin, end, false);
    }

    public static RubyRange newExclusiveRange(ThreadContext context, IRubyObject begin, IRubyObject end) {
        return newRange(context, begin, end, true);
    }

    public static RubyRange newExclusiveRange(ThreadContext context, long begin, long end) {
        return newRange(context, begin, end, true);
    }

    @Override
    public void copySpecialInstanceVariables(IRubyObject clone) {
        RubyRange range = (RubyRange) clone;
        range.begin = begin;
        range.end = end;
        range.isExclusive = isExclusive;
    }

    final boolean checkBegin(ThreadContext context, long length) {
        long beg = isBeginless ? 0 : toLong(context, this.begin);
        if (beg < 0) {
            beg += length;
            if (beg < 0) {
                return false;
            }
        } else if (length < beg) {
            return false;
        }
        return true;
    }

    final long[] begLen(ThreadContext context, long len, int err) {
        long beg = isBeginless ? 0 : toLong(context, this.begin);
        long end = isEndless ? -1: toLong(context, this.end);

        if (beg < 0) {
            beg += len;
            if (beg < 0) {
                if (err != 0) throw rangeError(context, begin + ".." + (isExclusive ? "." : "") + this.end + " out of range");
                return null;
            }
        }

        if (err == 0 || err == 2) {
            if (beg > len) {
                if (err != 0) throw rangeError(context, begin + ".." + (isExclusive ? "." : "") + this.end + " out of range");
                return null;
            }
            if (end > len) end = len;
        }

        if (end < 0) end += len;
        if (!isExclusive || isEndless) end++;

        len = end - beg;
        if (len < 0) len = 0;

        return new long[]{beg, len};
    }

    final long begLen0(ThreadContext context, long len) {
        long beg = isBeginless ? 0 : toLong(context, this.begin);

        if (beg < 0) {
            beg += len;
            if (beg < 0) throw rangeError(context, (beg - len) + ".." + (isExclusive ? "." : "") + end + " out of range");
        }

        return beg;
    }

    final long begLen1(ThreadContext context, long len, long beg) {
        long end = isEndless ? -1 : toLong(context, this.end);

        if (end < 0) end += len;
        if (!isExclusive || isEndless) end++;

        len = end - beg;
        if (len < 0) len = 0;

        return len;
    }

    @Deprecated(since = "10.0.0.0")
    final int[] begLenInt(int len, final int err) {
        return begLenInt(getCurrentContext(), len, err);
    }

    @CRuby("rb_range_component_beg_len")
    final int[] begLenInt(ThreadContext context, int len, final int err) {
        int beg = isBeginless ? 0 : toInt(context, this.begin);
        int end = isEndless ? -1 : toInt(context, this.end);

        if (beg < 0) {
            beg += len;
            if (beg < 0) {
                if (err != 0) throw rangeError(context, begin + ".." + (isExclusive ? "." : "") + this.end + " out of range");
                return null;
            }
        }

        if (err == 0 || err == 2) {
            if (beg > len) {
                if (err != 0) throw rangeError(context, begin + ".." + (isExclusive ? "." : "") + this.end + " out of range");
                return null;
            }
            if (end > len) {
                end = len;
            }
        }

        if (end < 0) end += len;
        if (!isExclusive || isEndless) end++;

        len = end - beg;
        if (len < 0) len = 0;

        return new int[]{beg, len};
    }

    private void init(ThreadContext context, IRubyObject begin, IRubyObject end, boolean isExclusive) {
        if (!(begin instanceof RubyFixnum && end instanceof RubyFixnum) && !end.isNil() && !begin.isNil()) {
            IRubyObject result = invokedynamic(context, begin, MethodNames.OP_CMP, end);
            if (result.isNil()) throw argumentError(context, "bad value for range");
        }

        this.begin = begin;
        this.end = end;
        this.isExclusive = isExclusive;
        this.isEndless = end.isNil();
        this.isBeginless = begin.isNil();
        this.isInited = true;
        if (metaClass.getClassIndex() == ClassIndex.RANGE) this.setFrozen(true);
    }

    @JRubyMethod(required = 2, optional = 1, checkArity = false, visibility = PRIVATE)
    public IRubyObject initialize(ThreadContext context, IRubyObject[] args, Block unusedBlock) {
        Arity.checkArgumentCount(context, args, 2, 3);

        if (this.isInited) throw context.runtime.newFrozenError("'initialize' called twice", this);
        checkFrozen();
        init(context, args[0], args[1], args.length > 2 && args[2].isTrue());
        this.isInited = true;
        return context.nil;
    }

    @JRubyMethod(visibility = PRIVATE)
    public IRubyObject initialize_copy(ThreadContext context, IRubyObject original) {
        if (this.isInited) throw context.runtime.newFrozenError("'initialize' called twice", this);

        RubyRange other = (RubyRange) original;
        this.begin = other.begin;
        this.end = other.end;
        this.isExclusive = other.isExclusive;
        this.isEndless = other.end.isNil();
        this.isBeginless = other.begin.isNil();
        this.isInited = true;
        return context.nil;
    }

    @JRubyMethod(name = "hash")
    public RubyFixnum hash(ThreadContext context) {
        int exclusiveBit = isExclusive ? 1 : 0;
        long hash = exclusiveBit;

        hash = hashStart(context.runtime, hash);
        hash = murmurCombine(hash, safeHashLong(context, begin));
        hash = murmurCombine(hash, safeHashLong(context, end));
        hash = murmurCombine(hash, exclusiveBit << 24);
        hash = hashEnd(hash);

        return asFixnum(context, hash);
    }

    private static RubyString inspectValue(final ThreadContext context, IRubyObject value) {
        return (RubyString) context.safeRecurse(RubyRange::inspectValueRecursive, value, value, "inspect", true);
    }

    private static IRubyObject inspectValueRecursive(ThreadContext context, IRubyObject state, IRubyObject obj, boolean recur) {
        return recur ?
                newString(context, ((RubyRange) obj).isExclusive ? "(... ... ...)" : "(... .. ...)") :
                inspect(context, obj);
    }

    private static final byte[] DOTDOTDOT = new byte[]{'.', '.', '.'};

    @JRubyMethod(name = "inspect")
    public RubyString inspect(final ThreadContext context) {
        RubyString i1 = isBeginless && !isEndless ? newEmptyString(context) : dupString(context, inspectValue(context, begin));
        RubyString i2 = isEndless && !isBeginless ? newEmptyString(context) : inspectValue(context, end);
        i1.cat(DOTDOTDOT, 0, isExclusive ? 3 : 2);
        i1.append(i2);
        return i1;
    }

    @Override
    @JRubyMethod(name = "to_s")
    public IRubyObject to_s(final ThreadContext context) {
        return to_s(context.runtime);
    }

    private RubyString to_s(final Ruby runtime) {
        RubyString i1 = begin.asString().strDup(runtime);
        RubyString i2 = end.asString();
        i1.cat(DOTDOTDOT, 0, isExclusive ? 3 : 2);
        i1.append(i2);
        return i1;
    }

    @JRubyMethod(name = "exclude_end?")
    public RubyBoolean exclude_end_p(ThreadContext context) {
        return asBoolean(context, isExclusive);
    }

    @Deprecated(since = "10.0.0.0")
    public RubyBoolean exclude_end_p() {
        return exclude_end_p(getRuntime().getCurrentContext());
    }
    
    @JRubyMethod(name = "eql?")
    public IRubyObject eql_p(ThreadContext context, IRubyObject other) {
        return equalityInner(context, other, MethodNames.EQL);
    }

    @JRubyMethod(name = "==")
    public IRubyObject op_equal(ThreadContext context, IRubyObject other) {
        return equalityInner(context, other, MethodNames.OP_EQUAL);
    }

    private IRubyObject equalityInner(ThreadContext context, IRubyObject other, MethodNames equalityCheck) {
        if (this == other) return context.tru;
        if (!(other instanceof RubyRange)) return context.fals;

        RubyRange otherRange = (RubyRange) other;

        return asBoolean(context, isExclusive == otherRange.isExclusive &&
                invokedynamic(context, this.begin, equalityCheck, otherRange.begin).isTrue() &&
                invokedynamic(context, this.end, equalityCheck, otherRange.end).isTrue());
    }

    private interface RangeCallBack {
        void doCall(ThreadContext context, IRubyObject arg);
    }

    private static class StepBlockCallBack implements RangeCallBack, BlockCallback {

        final Block block;
        IRubyObject iter;
        final IRubyObject step;

        StepBlockCallBack(Block block, RubyFixnum iter, IRubyObject step) {
            this.block = block;
            this.iter = iter;
            this.step = step;
        }

        public IRubyObject call(ThreadContext context, IRubyObject[] args, Block originalBlock) {
            doCall(context, args[0]);
            return context.nil;
        }

        @Override
        public void doCall(ThreadContext context, IRubyObject arg) {
            if (iter instanceof RubyFixnum iterFixnum) {
                iter = asFixnum(context, iterFixnum.getValue() - 1);
            } else if (iter instanceof RubyInteger iterInteger) {
                iter = iterInteger.op_minus(context, 1);
            } else {
                iter = iter.callMethod(context, "-", one(context));
            }
            IRubyObject i = this.iter;
            if ((i instanceof RubyInteger) && ((RubyInteger) i).isZero(context)) {
                doYield(context, arg);
                iter = step;
            }
        }

        protected void doYield(ThreadContext context, IRubyObject arg) {
            block.yield(context, arg);
        }

        transient RubyFixnum one;

        private RubyFixnum one(ThreadContext context) {
            RubyFixnum one = this.one;
            if (one == null) {
                one = this.one = RubyFixnum.one(context.runtime);
            }
            return one;
        }

    }

    private static class SymbolStepBlockCallBack extends StepBlockCallBack {
        SymbolStepBlockCallBack(Block block, RubyFixnum iter, IRubyObject step) {
            super(block, iter, step);
        }

        protected void doYield(ThreadContext context, IRubyObject arg) {
            block.yield(context, ((RubyString) arg).intern(context));
        }
    }

    private static boolean isZero(ThreadContext context, IRubyObject num) {
        return num instanceof RubyFixnum fix && fix.isZero(context);
    }

    private static IRubyObject rangeLt(ThreadContext context, IRubyObject a, IRubyObject b) {
        return rangeLess(context, a, b) < 0 ? context.tru : null;
    }

    @CRuby(value = "r_less", file = "range.c")
    private static int rangeLess(ThreadContext context, IRubyObject a, IRubyObject b) {
        IRubyObject result = sites(context).op_cmp.call(context, a, a, b);

        if (result.isNil()) {
            return Integer.MAX_VALUE;
        }

        return RubyComparable.cmpint(context, result, a, b);
    }

    private static IRubyObject rangeLe(ThreadContext context, IRubyObject a, IRubyObject b) {
        IRubyObject result = invokedynamic(context, a, MethodNames.OP_CMP, b);
        if (result.isNil()) {
            return null;
        }
        int c = RubyComparable.cmpint(context, result, a, b);
        if (c == 0) {
            return RubyFixnum.zero(context.runtime);
        }
        return c < 0 ? context.tru : null;
    }

    private void rangeEach(ThreadContext context, RangeCallBack callback) {
        IRubyObject v = begin;
        if (isExclusive) {
            while (rangeLt(context, v, end) != null) {
                callback.doCall(context, v);
                v = v.callMethod(context, "succ");
                ThreadContext.pollThreadEvents(context);
            }
        } else {
            IRubyObject c;
            while ((c = rangeLe(context, v, end)) != null && c.isTrue()) {
                callback.doCall(context, v);
                if (isZero(context, c)) break;

                v = v.callMethod(context, "succ");
                ThreadContext.pollThreadEvents(context);
            }
        }
    }

    @CRuby(value = "r_cover_p", file = "range.c")
    private boolean coverRangeP(ThreadContext context, IRubyObject val) {
        if (begin.isNil() || rangeLess(context, begin, val) <= 0) {
            int excl = isExclusive ? 1 : 0;
            if (end.isNil() || rangeLess(context, val, end) <= -excl)
                return true;
        }

        return false;
    }

    @CRuby(value = "r_cover_range_p", file = "range.c")
    private boolean coverRange(ThreadContext context, RubyRange val) {
        int cmp;

        IRubyObject valBeg = val.begin;
        IRubyObject valEnd = val.end;

        int excl = isExclusive ? 1 : 0;
        int valExcl = val.isExclusive ? 1 : 0;

        if (!end.isNil() && valEnd.isNil()) return false;
        if (!begin.isNil() && valBeg.isNil()) return false;
        if (!valBeg.isNil() && !valEnd.isNil() && rangeLess(context, valBeg, valEnd) > (val.isExclusive ? -1 : 0)) return false;
        if (!valBeg.isNil() && !coverRangeP(context, valBeg)) return false;

        if (!valEnd.isNil() && !end.isNil()) {
            IRubyObject rCmpEnd = sites(context).op_cmp.call(context, end, end, valEnd);
            if (rCmpEnd.isNil()) return false;
            cmp = RubyComparable.cmpint(context, sites(context).op_gt, sites(context).op_lt, rCmpEnd, end, valEnd);
        } else {
            cmp = rangeLess(context, end, valEnd);
        }

        if (excl == valExcl) {
            return cmp >= 0;
        } else if (excl != 0) {
            return cmp > 0;
        } else if (cmp >= 0) {
            return true;
        }

        IRubyObject nil = context.nil;

        IRubyObject valMax = API.rescueTypeError(context, nil, () -> sites(context).max.call(context, this, val));

        if (valMax == nil) return false;

        cmp = rangeLess(context, end, valMax);
        return cmp >= 0 && cmp != Integer.MAX_VALUE;
    }

    @CRuby(value = "range_to_a", file = "range.c")
    @JRubyMethod(name = {"to_a", "entries"})
    public IRubyObject to_a(ThreadContext context, final Block block) {
        if (isEndless) throw rangeError(context, "cannot convert endless range to an array");
        if (begin instanceof RubyFixnum beg && end instanceof RubyFixnum fin && isBuiltinEach(context)) {
            RubyArray<?> ary = fixnumToA(context, beg.getValue(), fin.getValue());
            if (ary != null) return ary;
        }
        return RubyEnumerable.to_a(context, this);
    }

    /**
     * Whether each on this object is still Range#each. A subclass or a prepended
     * module that defines each, or an each aliased or copied from another builtin
     * method such as reverse_each, must be honored by to_a.
     */
    private boolean isBuiltinEach(ThreadContext context) {
        DynamicMethod method = sites(context).each.retrieveCache(this).method;
        return method.isBuiltin() && "each".equals(method.getRealMethod().getName());
    }

    /**
     * Build the array for an Integer range directly at its final size instead of
     * appending from each. Returns null when the range is too long to fit in an
     * array, so the caller can fall back to the generic path.
     */
    private RubyArray<?> fixnumToA(ThreadContext context, long from, long to) {
        if (isExclusive) {
            if (to == Long.MIN_VALUE) return newEmptyArray(context);
            to--;
        }
        if (to < from) return newEmptyArray(context);

        // to - from wraps negative when the range spans more than Long.MAX_VALUE
        long last = to - from;
        if (last < 0 || last >= MAX_FIXNUM_TO_A_LENGTH) return null;

        int length = (int) last + 1;
        Ruby runtime = context.runtime;
        IRubyObject[] values = new IRubyObject[length];
        for (int i = 0; i < length; i++) {
            values[i] = RubyFixnum.newFixnum(runtime, from + i);
        }
        return RubyArray.newArrayNoCopy(runtime, values);
    }

    // Leaves headroom below Integer.MAX_VALUE for the JVM array header limit
    private static final long MAX_FIXNUM_TO_A_LENGTH = Integer.MAX_VALUE - 8;

    @JRubyMethod(name = "each")
    public IRubyObject each(final ThreadContext context, final Block block) {
        if (!block.isGiven()) {
            return enumeratorizeWithSize(context, this, "each", RubyRange::size);
        }
        if (begin instanceof RubyFixnum begFixnum && isEndless) {
            begFixnum.step(context, IRubyObject.NULL_ARRAY, block);
        } else if (begin instanceof RubyFixnum && end instanceof RubyFixnum) {
            fixnumEach(context, block);
        } else if (begin instanceof RubySymbol && end instanceof RubySymbol) {
            begin.asString().uptoCommon(context, end.asString(), isExclusive, block, true);
        } else {
            IRubyObject tmp = begin.checkStringType();
            if (!tmp.isNil()) {
                if (isEndless) {
                    ((RubyString) tmp).uptoEndless(context, block);
                } else {
                    ((RubyString) tmp).uptoCommon(context, end, isExclusive, block);
                }
            } else {
                if (!discreteObject(context, begin)) throw typeError(context, "can't iterate from ", begin, "");
                if (!end.isNil()) {
                    rangeEach(context, (ThreadContext ctx, IRubyObject arg) -> block.yield(ctx, arg));
                } else {
                    for (IRubyObject beg = begin;; beg = beg.callMethod(context, "succ")) {
                        block.yield(context, beg);
                        ThreadContext.pollThreadEvents(context);
                    }
                }
            }
        }
        return this;
    }

    private void fixnumEach(ThreadContext context, Block block) {
        // We must avoid integer overflows.
        long to = ((RubyFixnum) end).getValue();
        if (isExclusive) {
            if (to == Long.MIN_VALUE) {
                return;
            }
            to--;
        }
        RubyInteger.fixnumUpto(context, ((RubyFixnum) begin).getValue(), to, block);
    }

    @CRuby(value = "range_reverse_each", file = "range.c")
    @JRubyMethod
    public IRubyObject reverse_each(ThreadContext context, Block block) {
        if (!block.isGiven()) {
            return enumeratorizeWithSize(context, this, "reverse_each", RubyRange::reverseSize);
        }

        IRubyObject beg = this.begin;
        IRubyObject end = this.end;
        boolean excl = isExclusive;

        if (end.isNil()) throw typeError(context, "can't iterate from ", end, "");

        if (beg instanceof RubyFixnum && end instanceof RubyFixnum endFixnum) {
            if (excl) {
                if (endFixnum.getValue() == RubyFixnum.MIN) return this;

                end = endFixnum.op_minus(context, 1);
            }

            reverseEachFixnum(context, beg, (RubyInteger) end, block);
        } else if ((beg.isNil() || beg instanceof RubyInteger) && end instanceof RubyInteger endInteger) {
            if (excl) {
                endInteger = (RubyInteger) endInteger.op_minus(context, 1);
            }

            reverseEachPositiveBignum(context, beg, endInteger, block);
            reverseEachFixnum(context, beg, endInteger, block);
            reverseEachNegativeBignum(context, beg, endInteger, block);
        } else {
            return RubyEnumerable.reverse_each(context, this, block);
        }

        return this;
    }

    @CRuby(value = "range_reverse_each_fixnum_section", file = "range.c")
    private void reverseEachFixnum(ThreadContext context, IRubyObject beg, RubyInteger end, Block block) {
        if (beg.isNil()) {
            beg = asFixnum(context, RubyFixnum.MIN);
        }

        reverseEachFixnum(context, (RubyInteger) beg, end, block);
    }

    @CRuby(value = "range_reverse_each_fixnum_section", file = "range.c")
    private void reverseEachFixnum(ThreadContext context, RubyInteger beg, RubyInteger end, Block block) {
        assert (!end.isNil());

        if (!(beg instanceof RubyFixnum)) {
            if (!beg.isNil() && bignumPositive(context, beg)) return;

            beg = asFixnum(context, RubyFixnum.MIN);
        }

        if (!(end instanceof RubyFixnum)) {
            if (bignumNegative(context, end)) return;

            end = asFixnum(context, RubyFixnum.MAX);
        }

        long b = ((RubyFixnum) beg).getValue();
        long e = ((RubyFixnum) end).getValue();

        for (long i = e; i >= b; --i) {
            block.yieldSpecific(context, asFixnum(context, i));
            // avoid underflow
            if (i == b) break;
        }
    }

    @CRuby(value = "range_reverse_each_positive_bignum_section", file = "range.c")
    private void reverseEachPositiveBignum(ThreadContext context, IRubyObject beg, RubyInteger end, Block block) {
        assert (!end.isNil());

        if (end instanceof RubyFixnum || bignumNegative(context, end)) return;

        if (beg.isNil() || beg instanceof RubyFixnum || bignumNegative(context, beg)) {
            beg = RubyBignum.newBignum(context.runtime, RubyBignum.LONG_MAX_PLUS_ONE);
        }

        reverseEachBignum(context, (RubyInteger) beg, end, block);
    }

    @CRuby(value = "range_reverse_each_negative_bignum_section", file = "range.c")
    private void reverseEachNegativeBignum(ThreadContext context, IRubyObject beg, RubyInteger end, Block block) {
        assert (!end.isNil());

        if (end instanceof RubyFixnum || bignumPositive(context, end)) {
            end = RubyBignum.newBignum(context.runtime, RubyBignum.LONG_MIN_MINUS_ONE);
        }

        if (beg.isNil()) {
            reverseEachBignumBeginless(context, end, block);
        }

        if (beg instanceof RubyFixnum || bignumPositive(context, beg)) return;

        reverseEachBignum(context, (RubyInteger) beg, end, block);
    }

    @CRuby(value = "range_reverse_each_bignum", file = "range.c")
    private void reverseEachBignum(ThreadContext context, RubyInteger beg, RubyInteger end, Block block) {
        assert (bignumPositive(context, beg) == bignumPositive(context, end));

        RubyFixnum one = asFixnum(context, 1);
        RubyFixnum zero = asFixnum(context, 0);

        IRubyObject c;
        while (!(c = beg.op_cmp(context, end)).equals(one)) {
            block.yieldSpecific(context, end);
            if (c == zero) break;
            end = (RubyInteger) end.op_minus(context, one);
        }
    }

    @CRuby(value = "range_reverse_each_bignum_beginless", file = "range.c")
    private void reverseEachBignumBeginless(ThreadContext context, RubyInteger end, Block block) {
        assert (bignumNegative(context, end));

        for (; ; end = (RubyInteger) end.op_minus(context, 1)) {
            block.yieldSpecific(context, end);
        }
    }

    // MRI: RBIGNUM_NEGATIVE
    private static boolean bignumNegative(ThreadContext context, IRubyObject end) {
        assert (end instanceof RubyBignum);
        RubyBignum bigEnd = (RubyBignum) end;
        return bigEnd.signum(context) == -1;
    }

    // MRI: RBIGNUM_POSITIVE
    private static boolean bignumPositive(ThreadContext context, IRubyObject num) {
        assert (num instanceof RubyBignum);
        RubyBignum bigNum = (RubyBignum) num;
        return bigNum.signum(context) == 1;
    }

    @JRubyMethod(name = "step")
    public IRubyObject step(final ThreadContext context, final Block block) {
        return stepCommon(context, UNDEF, block);
    }

    @JRubyMethod(name = "step")
    public IRubyObject step(final ThreadContext context, IRubyObject step, final Block block) {
        return stepCommon(context, step, block);
    }

    private IRubyObject stepEnumeratorize(ThreadContext context, IRubyObject stepArg, IRubyObject step, String method) {
        IRubyObject[] argc;
        if (stepArg == UNDEF) {
            argc = IRubyObject.NULL_ARRAY;
        } else {
            argc = new IRubyObject[]{stepArg};
        }

        if (step instanceof RubyNumeric && (begin instanceof RubyNumeric && (end.isNil() || end instanceof RubyNumeric)) || (begin.isNil() && end instanceof RubyNumeric)) {
            return RubyArithmeticSequence.newArithmeticSequence(context, this, method, argc, begin, end, step, isExclusive ? context.tru : context.fals);
        }

        // ...but generic Enumerator from beginless range is useless and probably an error.
        if (begin.isNil()) {
            throw argumentError(context, "#step for non-numeric beginless ranges is meaningless");
        }

        return enumeratorize(context.runtime, this, method, argc);
    }

    @JRubyMethod(name = "%")
    public IRubyObject op_mod(final ThreadContext context, IRubyObject step) {
        return stepEnumeratorize(context, step, step, "%");
    }

    private IRubyObject stepCommon(ThreadContext context, IRubyObject stepArg, Block block) {
        IRubyObject b = begin;
        IRubyObject e = end;

        boolean beginIsNumeric = b instanceof RubyNumeric;
        boolean endIsNumeric = e instanceof RubyNumeric;
        // For backward compatibility reasons (conforming to behavior before 3.4), String/Symbol
        // supports both old behavior ('a'..).step(1) and new behavior ('a'..).step('a')
        // Hence the additional conversion/additional checks.
        IRubyObject strBegin = b.checkStringType();
        IRubyObject symBegin = b instanceof RubySymbol symbol ? symbol.to_s(context) : context.nil;

        IRubyObject step;
        if (stepArg != UNDEF) {
            step = stepArg;
        } else {
            if (beginIsNumeric || !strBegin.isNil() || !symBegin.isNil() || (b.isNil() && endIsNumeric)) {
                step = asFixnum(context, 1);
            } else {
                throw argumentError(context, "step is required for non-numeric ranges");
            }
        }

        boolean stepIsNumeric = step instanceof RubyNumeric;

        if (stepIsNumeric && beginIsNumeric && step.op_eqq(context, asFixnum(context, 0)).isTrue()) {
            throw argumentError(context, "step can't be 0");
        }

        if (!block.isGiven()) {
            return stepEnumeratorize(context, stepArg, step, "step");
        }

        if (b.isNil()) {
            throw argumentError(context, "#step iteration for beginless ranges is meaningless");
        }

        IRubyObject v = b;
        int c, dir;

        if (b instanceof RubyFixnum && e.isNil() && step instanceof RubyFixnum) {
            fixnumEndlessStep(context, step, block);
        } else if (b instanceof RubyFixnum bb && e instanceof RubyFixnum ee && step instanceof RubyFixnum ss) {
            fixnumStep(context, bb, ee, ss, block);
        } else {
            boolean excl = isExclusive;
            if (beginIsNumeric && stepIsNumeric && floatStep(context, b, e, step, excl, isEndless, block)) {
                /* done */
            } else if (!strBegin.isNil() && step instanceof RubyFixnum) {
                // backwards compatibility behavior for String only, when no step/Integer step is passed
                // See discussion in https://bugs.ruby-lang.org/issues/18368
                stringStep(context, step, block, (RubyString) strBegin);
            } else if (!symBegin.isNil() && step instanceof RubyFixnum) {
                // same as above: backward compatibility for symbols
                symbolStep(context, step, block, (RubyString) symBegin);
            } else if (e.isNil()) {
                for (; ; v = v.callMethod(context, "+", step)) {
                    block.yield(context, v);
                }
            } else if (beginIsNumeric && stepIsNumeric && rangeLess(context, step, asFixnum(context, 0)) < 0) {
                // iterate backwards, for consistency with ArithmeticSequence
                if (excl) {
                    for (; rangeLess(context, e, v) < 0; v = v.callMethod(context, "+", step)) {
                        block.yield(context, v);
                    }
                } else {
                    for (; (c = rangeLess(context, e, v)) <= 0; v = v.callMethod(context, "+", step)) {
                        block.yield(context, v);
                        if (c == 0) break;
                    }
                }
            } else if ((dir = rangeLess(context, b, e)) == 0) {
                if (!excl) {
                    block.yield(context, v);
                }
            } else if (rangeLess(context, b, b.callMethod(context, "+", step)) == dir) {
                // Direction of the comparison. We use it as a comparison operator in cycle:
                // if begin < end, the cycle performs while value < end (iterating forward)
                // if begin > end, the cycle performs while value > end (iterating backward with
                // a negative step)
                // One preliminary addition to check the step moves iteration in the same direction as
                // from begin to end; otherwise, the iteration should be empty.
                if (excl) {
                    for (; rangeLess(context, v, e) == dir; v = v.callMethod(context, "+", step)) {
                        block.yield(context, v);
                    }
                } else {
                    for (; (c = rangeLess(context, v, e)) == dir || c == 0; v = v.callMethod(context, "+", step)) {
                        block.yield(context, v);
                        if (c == 0) break;
                    }
                }
            }
        }
        return this;
    }

    private void fixnumEndlessStep(ThreadContext context, IRubyObject step, Block block) {
        long i = toLong(context, begin);
        long unit = toLong(context, step);
        // avoid overflow
        while (i <= Long.MAX_VALUE - unit) {
            block.yield(context, asFixnum(context, i));
            i += unit;
        }
        IRubyObject b = asFixnum(context, i);
        for (;; b = ((RubyInteger) b).op_plus(context, step)) {
            block.yield(context, b);
        }
    }

    private void fixnumStep(ThreadContext context, RubyFixnum b, RubyFixnum e, RubyFixnum s, Block block) {
        long end = e.getValue();
        long unit = s.getValue();
        // avoid overflow
        long shortEnd = end - unit;
        if (unit < 0) {
            long i = b.getValue();
            if (i > end || (!isExclusive && i == end)) block.yield(context, asFixnum(context, i));
            while (i > shortEnd) {
                i += unit;
                block.yield(context, asFixnum(context, i));
            }
            if (!isExclusive && i == shortEnd)
                block.yield(context, asFixnum(context, i + unit));
        } else {
            long i = b.getValue();
            if (i < end || (!isExclusive && i == end)) block.yield(context, asFixnum(context, i));
            while (i < shortEnd) {
                i += unit;
                block.yield(context, asFixnum(context, i));
            }
            if (!isExclusive && i == shortEnd)
                block.yield(context, asFixnum(context, i + unit));
        }
    }

    private void stringStep(ThreadContext context, IRubyObject step, Block block, RubyString strBegin) {
        StepBlockCallBack callback = new StepBlockCallBack(block, RubyFixnum.one(context.runtime), step);
        Block blockCallback = CallBlock.newCallClosure(context, this, Signature.ONE_ARGUMENT, callback);
        if (end.isNil()) {
            strBegin.uptoEndless(context, blockCallback);
        } else {
            strBegin.uptoCommon(context, end, isExclusive, blockCallback);
        }
    }

    private void symbolStep(ThreadContext context, IRubyObject step, Block block, RubyString symBegin) {
        SymbolStepBlockCallBack callback = new SymbolStepBlockCallBack(block, RubyFixnum.one(context.runtime), step);
        Block blockCallback = CallBlock.newCallClosure(context, this, Signature.ONE_ARGUMENT, callback);
        if (end.isNil()) {
            symBegin.uptoEndless(context, blockCallback);
        } else {
            symBegin.uptoCommon(context, end.asString(), isExclusive, blockCallback);
        }
    }

    /**
     * A size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject size(ThreadContext ctx, RubyRange recv, IRubyObject[] args) {
        return recv.size(ctx);
    }

    /**
     * A size method for reverse_each suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject reverseSize(ThreadContext context, RubyRange recv, IRubyObject[] args) {
        IRubyObject e = recv.end;
        if (e.isNil()) {
            cantIterateFrom(context, e);
        }

        IRubyObject b = recv.begin;
        if (b instanceof RubyInteger) {
            if (e instanceof RubyNumeric) {
                return intervalStepSize(context, b, e, asFixnum(context, 1), recv.isExclusive);
            }
            else {
                cantIterateFrom(context, e);
            }
        }

        if (b.isNil()) {
            if (e instanceof RubyInteger) {
                return asFloat(context, Double.POSITIVE_INFINITY);
            }
            else {
                cantIterateFrom(context, e);
            }
        }

        if (!discreteObject(context, b)) {
            cantIterateFrom(context, e);
        }

        return context.nil;
    }

    private static void cantIterateFrom(ThreadContext context, IRubyObject e) {
        throw typeError(context, "can't iterate from " + e);
    }

    /**
     * A step size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject stepSize(ThreadContext context, RubyRange self, IRubyObject[] args) {
        IRubyObject begin = self.begin;
        IRubyObject end = self.end;
        IRubyObject step;

        if (args != null && args.length > 0) {
            step = args[0];
            if (!(step instanceof RubyNumeric)) step = step.convertToInteger();
        } else {
            step = asFixnum(context, 1);
        }

        var zero = asFixnum(context, 0);
        if (step.callMethod(context, "<", zero).isTrue()) throw argumentError(context, "step can't be negative");
        if (!step.callMethod(context, ">", zero).isTrue()) throw argumentError(context, "step can't be 0");

        if (begin instanceof RubyNumeric && end instanceof RubyNumeric) {
            return intervalStepSize(context, begin, end, step, self.isExclusive);
        }

        return context.nil;
    }

    // framed for invokeSuper
    @JRubyMethod(name = {"include?", "member?"}, frame = true)
    public IRubyObject include_p(ThreadContext context, final IRubyObject obj) {
        IRubyObject result = includeCommon(context, obj, false);
        if (result != UNDEF) return result;
        return Helpers.invokeSuper(context, this, obj, Block.NULL_BLOCK);
    }

    @CRuby(value = "range_include_internal", file = "range.c")
    private IRubyObject includeCommon(ThreadContext context, final IRubyObject val, boolean useStringCover) {
        final Ruby runtime = context.runtime;

        boolean iterable = begin instanceof RubyFixnum || end instanceof RubyFixnum ||
                linearObject(context, begin) || linearObject(context, end);

        JavaSites.RangeSites sites = sites(context);
        JavaSites.CheckedSites to_int_checked = sites.to_int_checked;
        if (iterable || rangeIntegerEdge(context, runtime.getInteger(), to_int_checked)) {
            return asBoolean(context, rangeIncludes(context, val));
        } else if (rangeString()) {
            return RubyString.includeRange(context, (RubyString) begin, (RubyString) end, val, isExclusive);
        }

        return rangeIncludeFallback(context, val);
    }

    @CRuby(value = "range_include_fallback", file = "range.c")
    private IRubyObject rangeIncludeFallback(ThreadContext context, IRubyObject val) {
        boolean beginless = begin.isNil();
        boolean endless = end.isNil();

        if (beginless && endless) {
            if (linearObject(context, val)) return context.tru;
        }

        if (beginless || endless) {
            throw typeError(context, "cannot determine inclusion in beginless/endless ranges");
        }

        return UNDEF;
    }

    // MRI: range_string_p
    private boolean rangeString() {
        return begin instanceof RubyString && end instanceof RubyString;
    }

    @CRuby(value = "range_integer_edge_p", file = "range.c")
    private boolean rangeIntegerEdge(ThreadContext context, RubyClass Integer, JavaSites.CheckedSites to_int_checked) {
        return !TypeConverter.convertToTypeWithCheck(context, begin, Integer, to_int_checked).isNil()
                || !TypeConverter.convertToTypeWithCheck(context, end, Integer, to_int_checked).isNil();
    }

    @CRuby(value = "discrete_object_p", file = "range.c")
    private static boolean discreteObject(ThreadContext context, IRubyObject obj) {
        return sites(context).respond_to_succ.respondsTo(context, obj, obj, false);
    }

    private static boolean linearObject(ThreadContext context, IRubyObject obj) {
        if (obj instanceof RubyFixnum || obj instanceof RubyFloat) return true;
//        if (SPECIAL_CONST_P(obj)) return FALSE;
        if (obj instanceof RubyBignum) return true;
        if (obj instanceof RubyNumeric) return true;
        if (obj instanceof RubyTime) return true;
        return false;
    }

    @JRubyMethod(name = "===")
    public IRubyObject eqq_p(ThreadContext context, IRubyObject obj) {
        return asBoolean(context, coverRangeP(context, obj));
    }

    @JRubyMethod(name = "cover?")
    public RubyBoolean cover_p(ThreadContext context, IRubyObject obj) {
        return asBoolean(context,
                obj instanceof RubyRange range ? coverRange(context, range) : coverRangeP(context, obj));
    }

    @CRuby(value = "r_cover_p", file = "range.c")
    private boolean rangeIncludes(ThreadContext context, IRubyObject val) {
        if (isBeginless || rangeLess(context, begin, val) <= 0) {
            int excl = isExclusive ? 1 : 0;
            if (isEndless || rangeLess(context, val, end) <= -excl) {
                return true;
            }
        }

        return false;
    }


    @JRubyMethod(frame = true)
    public IRubyObject min(ThreadContext context, Block block) {
        return min(context, null, block);
    }

    @JRubyMethod(frame = true)
    public IRubyObject min(ThreadContext context, IRubyObject arg, Block block) {
        if (begin.isNil()) throw rangeError(context, "cannot get the minimum of beginless range");

        if (block.isGiven()) {
            if (end.isNil()) throw rangeError(context, "cannot get the minimum of endless range with custom comparison method");

            return arg != null ? Helpers.invokeSuper(context, this, arg, block) : Helpers.invokeSuper(context, this, block);
        }
        if (arg != null) return first(context, arg);

        int cmp = isEndless ? -1 : RubyComparable.cmpint(context, invokedynamic(context, begin, MethodNames.OP_CMP, end), begin, end);
        return cmp > 0 || cmp == 0 && isExclusive ? context.nil : begin;
    }

    @JRubyMethod(frame = true)
    public IRubyObject max(ThreadContext context, Block block) {
        if (isEndless) throw rangeError(context, "cannot get the maximum of endless range");

        if (block.isGiven() || isExclusive && !(end instanceof RubyNumeric)) {
            if (isBeginless) {
                throw rangeError(context, "cannot get the maximum of beginless range with custom comparison method");
            }
            return Helpers.invokeSuper(context, this, block);
        }

        int cmp = isBeginless ? -1 : RubyComparable.cmpint(context, invokedynamic(context, begin, MethodNames.OP_CMP, end), begin, end);
        if (cmp > 0) return context.nil;

        if (isExclusive) {
            if (!(end instanceof RubyInteger)) throw typeError(context, "cannot exclude non Integer end value");

            if (cmp == 0) return context.nil;

            if (!begin.isNil() && !(begin instanceof RubyInteger)) throw typeError(context, "cannot exclude end value with non Integer begin value");

            return end instanceof RubyFixnum fixnum ?
                    asFixnum(context, fixnum.getValue() - 1) :
                    end.callMethod(context, "-", RubyFixnum.one(context.runtime));
        }

        return end;
    }

    @JRubyMethod(frame = true)
    public IRubyObject max(ThreadContext context, IRubyObject arg, Block block) {
        IRubyObject e = end;
        boolean nm = e instanceof RubyNumeric;

        if (isEndless) throw rangeError(context, "cannot get the maximum of endless range");

        IRubyObject b = begin;

        if (block.isGiven() || (isExclusive && !nm)) {
            if (b.isNil()) {
                throw rangeError(context, "cannot get the maximum of beginless range with custom comparison method");
            }
            return Helpers.invokeSuper(context, this, arg, block);
        }

        Break[] pBreak = {null};
        int[] data = {toInt(context, arg)};
        RubyArray ary = RubyArray.newArray(context.runtime, toInt(context, arg));
        try {
            sites(context).reverse_each.call(context, this, this, CallBlock19.newCallClosure(this, this.getMetaClass(), Signature.TWO_ARGUMENTS, (ctx, args, block1) -> {
                int n = data[0];

                if (n <= 0) {
                    throw pBreak[0] = new Break();
                }
                ary.push(ctx, args[0]);
                n--;
                data[0] = n;
                return ctx.nil;
            }, context));
        } catch (Break brk) {
            if (pBreak[0] != brk) throw brk;
        }
        return ary;
    }

    private static class Break extends RuntimeException {
        @Override
        public Throwable fillInStackTrace() {return this;}
    };

    @JRubyMethod
    public IRubyObject first(ThreadContext context) {
        return first(context, null);
    }

    @JRubyMethod @JRubyAPI
    public IRubyObject begin(ThreadContext context) {
        return begin;
    }

    @JRubyMethod
    public IRubyObject first(ThreadContext context, IRubyObject arg) {
        if (isBeginless) throw rangeError(context, "cannot get the first element of beginless range");

        if (arg == null) return begin;

        final int num = toInt(context, arg);
        if (num < 0) throw argumentError(context, "negative array size (or size too big)");

        // TODO (CON): this could be packed if we know there are at least num elements in range
        final var result = allocArray(context, num);
        try {
            RubyEnumerable.callEach(context, sites(context).each, this, Signature.ONE_ARGUMENT, new BlockCallback() {
                int n = num;

                public IRubyObject call(ThreadContext ctx, IRubyObject[] largs, Block blk) {
                    return call(ctx, largs[0], blk);
                }

                @Override
                public IRubyObject call(ThreadContext ctx, IRubyObject larg, Block blk) {
                    if (n-- <= 0) throw JumpException.SPECIAL_JUMP;

                    result.append(context, larg);
                    return ctx.nil;
                }
            });
        } catch (JumpException.SpecialJump sj) {
        }
        return result;
    }

    @JRubyMethod
    public IRubyObject count(ThreadContext context, Block block) {
        if (!block.isGiven()) {
            if (isBeginless || isEndless) return asFloat(context, RubyFloat.INFINITY);

            if (begin instanceof RubyInteger) {
                IRubyObject size = size(context);
                if (!size.isNil()) return size;
            }

            // fall back on Enumerable logic for other cases
        }

        return RubyEnumerable.count(context, this, block);
    }

    @JRubyMethod
    public IRubyObject count(ThreadContext context, IRubyObject arg, Block block) {
        return RubyEnumerable.count(context, this, arg, block);
    }

    @JRubyMethod
    public IRubyObject clamp(ThreadContext context, IRubyObject range) {
        RangeLike bounds = rangeValues(context, range);
        if (bounds == null) throw typeError(context, range, "Range");

        return clamp(context, bounds.begin, bounds.end, bounds.excl);
    }

    @JRubyMethod
    public IRubyObject clamp(ThreadContext context, IRubyObject min, IRubyObject max) {
        return clamp(context, min, max, false);
    }

    // MRI: range_clamp
    private IRubyObject clamp(ThreadContext context, IRubyObject min, IRubyObject max, boolean excl) {
        IRubyObject selfBeg = begin;
        IRubyObject selfEnd = end;
        boolean selfExcl = isExclusive;
        int clampBeg = 0, clampEnd = 0;

        if (!min.isNil() && !max.isNil() && rangeCmp(context, min, max) > 0) {
            throw argumentError(context, "min argument must be less than or equal to max argument");
        }

        if (!min.isNil()) {
            if (selfBeg.isNil() || rangeCmp(context, selfBeg, min) < 0) {
                clampBeg = -1;
                selfBeg = min;
            }
            if (!selfEnd.isNil() && rangeCmp(context, selfEnd, min) < 0) {
                clampEnd = -1;
                selfEnd = min;
            }
        }
        if (!max.isNil()) {
            if (clampBeg == 0 && !selfBeg.isNil() && rangeCmp(context, selfBeg, max) > 0) {
                clampBeg = 1;
                selfBeg = max;
            }
            if (clampEnd == 0) {
                int cmp = selfEnd.isNil() ? 1 : rangeCmp(context, selfEnd, max);
                if (cmp > 0) {
                    clampEnd = 1;
                    selfEnd = max;
                    selfExcl = excl;
                } else if (cmp == 0) {
                    selfExcl |= excl;
                }
            }
        }

        // self is entirely outside the clamping bounds
        if (clampBeg != 0 && clampBeg == clampEnd) selfExcl = true;

        return newRange(context, selfBeg, selfEnd, selfExcl);
    }

    // MRI: r_cmp, raises ArgumentError if a and b are not comparable
    private static int rangeCmp(ThreadContext context, IRubyObject a, IRubyObject b) {
        JavaSites.RangeSites sites = sites(context);
        return RubyComparable.cmpAndCmpint(context, sites.op_cmp, sites.op_gt, sites.op_lt, a, b);
    }

    @JRubyMethod
    public IRubyObject minmax(ThreadContext context, Block block) {
        if (block.isGiven()) return Helpers.invokeSuper(context, this, context.runtime.getRange(), "minmax", NULL_ARRAY, block);

        return newArray(context, callMethod("min"), callMethod("max"));
    }

    @JRubyMethod
    public IRubyObject last(ThreadContext context) {
        if (isEndless) throw rangeError(context, "cannot get the last element of endless range");
        return end;
    }

    @JRubyMethod @JRubyAPI
    public IRubyObject end(ThreadContext context) {
        return end;
    }

    @JRubyMethod
    public IRubyObject last(ThreadContext context, IRubyObject arg) {
        if (isEndless) throw rangeError(context, "cannot get the last element of endless range");

        if (integerEndOptimizable(context)) {
            return intRangeLast(context, arg);
        }

        return ((RubyArray) RubyKernel.new_array(context, this, this)).last(context, arg);
    }

    private boolean integerEndOptimizable(ThreadContext context) {
        IRubyObject b = begin;
        if (!b.isNil() && !(b instanceof RubyInteger)) return false;
        IRubyObject e = end;
        if (!(e instanceof RubyInteger)) return false;
        if (sites(context).each.isBuiltin(this)) return true;
        return false;
    }

    @CRuby(value = "rb_int_range_last", file = "range.c")
    private RubyArray intRangeLast(ThreadContext context, IRubyObject arg) {
        RubyFixnum one = asFixnum(context, 1);
        RubyInteger e = (RubyInteger) end;
        RubyInteger len = null;

        if (!begin.isNil()) {
            RubyInteger len1 = (RubyInteger) e.op_minus(context, begin);

            if (isExclusive) {
                e = (RubyInteger) e.op_minus(context, one);
                len = len1;
            } else {
                len = (RubyInteger) len1.op_plus(context, one);
            }
        } else {
            if (isExclusive) {
                e = (RubyInteger) e.op_minus(context, one);
            }
        }

        if (len != null && (len.isZero(context) || Numeric.f_negative_p(context, len))) {
            return newEmptyArray(context);
        }

        long n = toLong(context, arg);
        if (n < 0) throw argumentError(context, "negative array size");

        RubyInteger nv = asFixnum(context, n);
        if (!begin.isNil() && Numeric.f_gt_p(context, nv, len)) {
             nv = len;
             n = toLong(context, nv);
        }

        RubyArray<?> array = allocArray(context, n);
        RubyInteger b = (RubyInteger) e.op_minus(context, nv);
        while (n > 0) {
            b = (RubyInteger) b.op_plus(context, one);
            array.append(context, b);
            n--;
        }

        return array;
    }

    @JRubyMethod
    public IRubyObject size(ThreadContext context) {
        if (begin instanceof RubyInteger) {
            if (end instanceof RubyNumeric) {
                return intervalStepSize(context, begin, end, RubyFixnum.one(context.runtime), isExclusive);
            }
            if (end.isNil()) return asFloat(context, Double.POSITIVE_INFINITY);
        }

        if (!discreteObject(begin)) {
            throw typeError(context, str(context.runtime, "can't iterate from ", types(context, begin.getMetaClass())));
        }

        return context.nil;
    }

    @JRubyMethod(name = "to_set", frame = true)
    public IRubyObject to_set(ThreadContext context, Block block) {
        if (isEndless) {
            throw context.runtime.newRangeError("cannot convert endless range to a set");
        }

        return invokeSuper(context, this, context.getFrameKlazz(), context.getFrameName(), NULL_ARRAY, block);
    }

    private boolean discreteObject(IRubyObject object) {
        return object.respondsTo("succ");
    }

    public final boolean isExcludeEnd() {
        return isExclusive;
    }

    private static final ObjectMarshal RANGE_MARSHAL = new ObjectMarshal() {
        @Override
        @Deprecated(since = "10.0.0.0", forRemoval = true)
        @SuppressWarnings("removal")
        public void marshalTo(Ruby runtime, Object obj, RubyClass type,
                              org.jruby.runtime.marshal.MarshalStream marshalStream) throws IOException {
            RubyRange range = (RubyRange) obj;
            var context = runtime.getCurrentContext();

            marshalStream.registerLinkTarget(context, range);
            List<Variable<Object>> attrs = range.getMarshalVariableList();

            attrs.add(new VariableEntry<>("excl", range.isExclusive ? context.tru : context.fals));
            attrs.add(new VariableEntry<>("begin", range.begin));
            attrs.add(new VariableEntry<>("end", range.end));

            marshalStream.dumpVariables(attrs);
        }

        @Override
        public void marshalTo(ThreadContext context, RubyOutputStream out, Object obj, RubyClass type,
                              MarshalDumper marshalStream) {
            RubyRange range = (RubyRange) obj;

            marshalStream.registerObject(range);

            marshalStream.dumpVariables(context, out, range, 3, (marshal, c, o, v, receiver) -> {
                receiver.receive(marshal, c, o, "excl", v.isExclusive ? c.tru : c.fals);
                receiver.receive(marshal, c, o, "begin", v.begin);
                receiver.receive(marshal, c, o, "end", v.end);
            });
        }

        @Override
        @Deprecated(since = "10.0.0.0", forRemoval = true)
        @SuppressWarnings("removal")
        public Object unmarshalFrom(Ruby runtime, RubyClass type, org.jruby.runtime.marshal.UnmarshalStream input) throws IOException {
            var context = runtime.getCurrentContext();
            RubyRange range = (RubyRange) input.entry(type.allocate(context));

            input.ivar(null, range, null);

            IRubyObject excl = (IRubyObject) range.removeInternalVariable("excl");
            IRubyObject begin = (IRubyObject) range.removeInternalVariable("begin");
            IRubyObject end = (IRubyObject) range.removeInternalVariable("end");

            // try old names as well
            if (begin == null) begin = (IRubyObject) range.removeInternalVariable("begini");
            if (end == null) end = (IRubyObject) range.removeInternalVariable("endi");

            if (begin == null || end == null || excl == null) throw argumentError(context, "bad value for range");

            range.init(context, begin, end, excl.isTrue());
            return range;
        }

        @Override
        public Object unmarshalFrom(ThreadContext context, RubyInputStream in, RubyClass type, MarshalLoader input) {
            RubyRange range = (RubyRange) input.entry(type.allocate(context));

            input.ivar(context, in, null, range, null);

            IRubyObject excl = (IRubyObject) range.removeInternalVariable("excl");
            IRubyObject begin = (IRubyObject) range.removeInternalVariable("begin");
            IRubyObject end = (IRubyObject) range.removeInternalVariable("end");

            // try old names as well
            if (begin == null) begin = (IRubyObject) range.removeInternalVariable("begini");
            if (end == null) end = (IRubyObject) range.removeInternalVariable("endi");

            if (begin == null || end == null || excl == null) throw argumentError(context, "bad value for range");

            range.init(context, begin, end, excl.isTrue());
            return range;
        }
    };

    /**
     * Given a range-line object that response to "begin", "end", construct a proper range
     * by calling those methods and "exclude_end?" with the given call sites.
     *
     * @param context current context
     * @param rangeLike range-like object
     * @param beginSite "begin" call site
     * @param endSite "end" call site
     * @param excludeEndSite "exclude_end?" call site
     * @return a proper Range based on the results of calling those methods
     */
    public static RubyRange rangeFromRangeLike(ThreadContext context, IRubyObject rangeLike, CallSite beginSite, CallSite endSite, CallSite excludeEndSite) {
        IRubyObject begin = beginSite.call(context, rangeLike, rangeLike);
        IRubyObject end   = endSite.call(context, rangeLike, rangeLike);
        IRubyObject excl  = excludeEndSite.call(context, rangeLike, rangeLike);
        return newRange(context, begin, end, excl.isTrue());
    }

    /**
     * Return true if the given object responds to "begin" and "end" methods.
     *
     * @param context current context
     * @param obj possibly range-like object
     * @param respond_to_begin respond_to? site for begin
     * @param respond_to_end respond_to? site for end
     * @return
     */
    public static boolean isRangeLike(ThreadContext context, IRubyObject obj, RespondToCallSite respond_to_begin, RespondToCallSite respond_to_end) {
        return respond_to_begin.respondsTo(context, obj, obj) &&
                respond_to_end.respondsTo(context, obj, obj);
    }

    /**
     * Return true if the given object responds to "begin", "end" and "exclude_end?" methods.
     *
     * @param context current context
     * @param obj possibly range-like object
     * @param begin_checked checked site for begin
     * @param end_checked checked site for end
     * @param exclude_end_checked checked site for exclude_end?
     * @return
     */
    public static boolean isRangeLike(ThreadContext context, IRubyObject obj, JavaSites.CheckedSites begin_checked, JavaSites.CheckedSites end_checked, JavaSites.CheckedSites exclude_end_checked) {
        if (obj instanceof RubyArithmeticSequence) return false;
        return (obj.checkCallMethod(context, begin_checked) != null) &&
                (obj.checkCallMethod(context, end_checked) != null) &&
                (obj.checkCallMethod(context, exclude_end_checked) != null);
    }

    @CRuby(value = "rb_range_beg_len", file = "range.c")
    public static IRubyObject rangeBeginLength(ThreadContext context, IRubyObject range, int len, int[] begLen, int err) {
        JavaSites.RangeSites sites = sites(context);

        if (!RubyRange.isRangeLike(context, range, sites.respond_to_begin, sites.respond_to_end)) return context.fals;

        IRubyObject _beg = sites.begin.call(context, range, range);
        IRubyObject _end = sites.end.call(context, range, range);
        boolean excludeEnd = sites.exclude_end.call(context, range, range).isTrue();
        int beg = _beg.isNil() ? 0 : toInt(context, _beg);
        int end = _end.isNil() ? -1 : toInt(context, _end);
        int origBeg = beg;
        int origEnd = end;

        if (beg < 0) {
            beg += len;
            if (beg < 0) {
                return rangeBeginLengthError(context, origBeg, origEnd, excludeEnd, err);
            }
        }

        if (end < 0) {
            end += len;
        }

        if (!excludeEnd) end++;

        if (err == 0 || err == 2) { // CON: ???
            if (beg > len) return rangeBeginLengthError(context, origBeg, origEnd, excludeEnd, err);
            if (end > len) end = len;
        }

        len = end - beg;
        if (len < 0) len = 0;

        begLen[0] = beg;
        begLen[1] = len;

        return context.tru;
    }

    private static IRubyObject rangeBeginLengthError(ThreadContext context, int beg, int end, boolean excludeEnd, int err) {
        if (err != 0) throw rangeError(context, beg + ".." + (excludeEnd ? "." : "") + end + " out of range");
        return context.nil;
    }

    public static class RangeLike {
        final IRubyObject begin;
        final IRubyObject end;
        final boolean excl;

        RangeLike(IRubyObject begin, IRubyObject end, boolean excl) {
            this.begin = begin;
            this.end = end;
            this.excl = excl;
        }

        IRubyObject getRange(ThreadContext context) {
            return Helpers.invoke(context, end, "-", begin);
        }
    }

    @CRuby(value = "rb_range_values", file = "range.c")
    public static RangeLike rangeValues(ThreadContext context, IRubyObject range) {
        if (range instanceof RubyRange vrange) {
            return new RangeLike(vrange.begin(context), vrange.end(context), vrange.isExcludeEnd());
        } else if (range instanceof RubyArithmeticSequence) {
            return null;
        } else if (range.respondsTo("begin") && range.respondsTo("end") && range.respondsTo("exclude_end?")) {
            return new RangeLike(Helpers.invoke(context, range, "begin"), Helpers.invoke(context, range, "end"),
                    Helpers.invoke(context, range, "exclude_end?").isTrue());
        }

        return null;
    }

    public static class BSearch {
        @JRubyMethod(meta = true)
        public static IRubyObject double_to_long_bits(ThreadContext context, IRubyObject bsearch, IRubyObject flote) {
            return asFixnum(context, Double.doubleToLongBits(((RubyNumeric) flote).asDouble(context)));
        }

        @JRubyMethod(meta = true)
        public static IRubyObject long_bits_to_double(ThreadContext context, IRubyObject bsearch, IRubyObject fixnum) {
            return asFloat(context, Double.longBitsToDouble(((RubyFixnum) fixnum).getValue()));
        }

        @JRubyMethod(meta = true)
        public static IRubyObject abs(ThreadContext context, IRubyObject bsearch, IRubyObject flote) {
            return asFloat(context, Math.abs(((RubyFloat) flote).asDouble(context)));
        }
    }

    private static JavaSites.RangeSites sites(ThreadContext context) {
        return context.sites.Range;
    }
}
