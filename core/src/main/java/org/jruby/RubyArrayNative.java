/*
 **** BEGIN LICENSE BLOCK *****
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
 * Copyright (C) 2001 Alan Moore <alan_moore@gmx.net>
 * Copyright (C) 2001 Chad Fowler <chadfowler@chadfowler.com>
 * Copyright (C) 2001-2002 Benoit Cerrina <b.cerrina@wanadoo.fr>
 * Copyright (C) 2001-2004 Jan Arne Petersen <jpetersen@uni-bonn.de>
 * Copyright (C) 2002-2004 Anders Bengtsson <ndrsbngtssn@yahoo.se>
 * Copyright (C) 2002-2005 Thomas E Enebo <enebo@acm.org>
 * Copyright (C) 2004-2005 Charles O Nutter <headius@headius.com>
 * Copyright (C) 2004 Stefan Matthias Aust <sma@3plus4.de>
 * Copyright (C) 2006 Ola Bini <Ola.Bini@ki.se>
 * Copyright (C) 2006 Daniel Steer <damian.steer@hp.com>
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

package org.jruby;

import org.jcodings.specific.USASCIIEncoding;
import org.jruby.anno.CRuby;
import org.jruby.anno.JRubyMethod;
import org.jruby.api.Create;
import org.jruby.api.JRubyAPI;
import org.jruby.ast.util.ArgsUtil;
import org.jruby.exceptions.RaiseException;
import org.jruby.java.util.ArrayUtils;
import org.jruby.javasupport.JavaUtil;
import org.jruby.runtime.Arity;
import org.jruby.runtime.Block;
import org.jruby.runtime.Builtins;
import org.jruby.runtime.CallSite;
import org.jruby.runtime.ClassIndex;
import org.jruby.runtime.Helpers;
import org.jruby.runtime.JavaSites;
import org.jruby.runtime.JavaSites.ArraySites;
import org.jruby.runtime.Signature;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.runtime.callsite.CacheEntry;
import org.jruby.runtime.callsite.CachingCallSite;
import org.jruby.runtime.encoding.EncodingCapable;
import org.jruby.specialized.RubyArrayOneObject;
import org.jruby.specialized.RubyArraySpecialized;
import org.jruby.specialized.RubyArrayTwoObject;
import org.jruby.util.ArraySupport;
import org.jruby.util.ByteList;
import org.jruby.util.Pack;
import org.jruby.util.RecursiveComparator;
import org.jruby.util.TypeConverter;
import org.jruby.util.cli.Options;
import org.jruby.util.io.EncodingUtils;

import java.lang.reflect.Array;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Stack;
import java.util.stream.Stream;

import static org.jruby.RubyEnumerator.SizeFn;
import static org.jruby.RubyEnumerator.enumWithSize;
import static org.jruby.RubyEnumerator.enumeratorize;
import static org.jruby.RubyEnumerator.enumeratorizeWithSize;
import static org.jruby.api.Access.arrayClass;
import static org.jruby.api.Access.globalVariables;
import static org.jruby.api.Access.randomClass;
import static org.jruby.api.Convert.asBoolean;
import static org.jruby.api.Convert.asFixnum;
import static org.jruby.api.Convert.asFloat;
import static org.jruby.api.Convert.asSymbol;
import static org.jruby.api.Convert.checkInt;
import static org.jruby.api.Convert.toInt;
import static org.jruby.api.Convert.toLong;
import static org.jruby.api.Create.newHash;
import static org.jruby.api.Create.newSharedString;
import static org.jruby.api.Create.newSmallHash;
import static org.jruby.api.Create.newString;
import static org.jruby.api.Error.argumentError;
import static org.jruby.api.Error.indexError;
import static org.jruby.api.Error.rangeError;
import static org.jruby.api.Error.runtimeError;
import static org.jruby.api.Error.typeError;
import static org.jruby.api.Warn.warn;
import static org.jruby.api.Warn.warnDeprecated;
import static org.jruby.api.Warn.warning;
import static org.jruby.runtime.Helpers.addBufferLength;
import static org.jruby.runtime.Helpers.arrayOf;
import static org.jruby.runtime.Helpers.calculateBufferLength;
import static org.jruby.runtime.Helpers.fillNil;
import static org.jruby.runtime.Helpers.hashEnd;
import static org.jruby.runtime.Helpers.memchr;
import static org.jruby.runtime.Helpers.murmurCombine;
import static org.jruby.runtime.Helpers.validateBufferLength;
import static org.jruby.util.Inspector.EMPTY_ARRAY_BL;
import static org.jruby.util.Inspector.RECURSIVE_ARRAY_BL;

/**
 * The implementation of the built-in class Array in Ruby.
 *
 * Concurrency: no synchronization is required among readers, but
 * all users must synchronize externally with writers.
 *
 * Note: elt(long) is based on notion if we exceed precision by passing in a long larger
 * than int (actually Integer.MAX - 8) then it will just return nil.  Anything using eltOk
 * must know this already to avoid an AIOOBE.  We do catch that in eltOk but only as an
 * attempt at detecting concurrent modifications to the length.  So if you improperly
 * use eltOk you will get a conc error and not AIOOBE.
 *
 * Guidance for elt(long) is that if the Ruby method should raise if it is too large
 * then you need to do that before you call this (toLong vs getValue/asLong).
 *
 * @param <T> What array holds
 *
 */
public class RubyArrayNative<T extends IRubyObject> extends RubyArray<T> {
    public static final int DEFAULT_INSPECT_STR_SIZE = 10;

    private static final boolean USE_PACKED_ARRAYS = Options.PACKED_ARRAYS.load();

    private static RuntimeException concurrentModification(ThreadContext context, Exception cause) {
        RuntimeException ex = context.runtime.newConcurrencyError("Detected invalid array contents due to unsynchronized modifications with concurrent users");
        // NOTE: probably not useful to be on except for debugging :
        // if ( cause != null ) ex.initCause(cause);
        return ex;
    }

     @CRuby(value = "rb_ary_s_create", file = "array.c")
     public static IRubyObject create(ThreadContext context, IRubyObject klass, IRubyObject[] args, Block block) {
         switch (args.length) {
             case 0: return ((RubyClass) klass).allocate(context);
             case 1: return new RubyArrayOneObject((RubyClass) klass, args[0]);
             case 2: return new RubyArrayTwoObject((RubyClass) klass, args[0], args[1]);
         }

         RubyArrayNative arr = (RubyArrayNative) ((RubyClass) klass).allocate(context);
         arr.values = args.clone();
         arr.realLength = args.length;
         return arr;
     }

    public static RubyArrayNative<?> newArray(final Ruby runtime, final int len) {
        return newArray(runtime.getCurrentContext(), len);
    }

    public static final RubyArrayNative<?> newArray(ThreadContext context, final int len) {
        if (len == 0) return newEmptyArray(context.runtime);
        IRubyObject[] values = IRubyObject.array(validateBufferLength(context, len));
        return new RubyArrayNative<>(context.runtime, values, 0, 0);
    }

    public static final RubyArrayNative<?> newArrayLight(final Ruby runtime, final int len) {
        if (len == 0) return newEmptyArray(runtime);
        IRubyObject[] values = IRubyObject.array(validateBufferLength(runtime, len));
        return new RubyArrayNative<>(runtime, runtime.getArray(), values, 0, 0, false);
    }

    @CRuby(value = "rb_ary_new", file = "array.c")
    public static final RubyArrayNative<?> newArray(ThreadContext context) {
        return newArray(context, ARRAY_DEFAULT_SIZE);
    }

    @CRuby(value = "rb_ary_new", file = "array.c")
    public static final RubyArrayNative<?> newArrayLight(final Ruby runtime) {
        /* Ruby arrays default to holding 16 elements, so we create an
         * ArrayList of the same size if we're not told otherwise
         */
        return newArrayLight(runtime, ARRAY_DEFAULT_SIZE);
    }

    public static RubyArrayNative<?> newArray(Ruby runtime, IRubyObject obj) {
        return USE_PACKED_ARRAYS ? new RubyArrayOneObject(runtime, obj) : new RubyArrayNative<>(runtime, arrayOf(obj));
    }

    public static RubyArrayNative<?> newArrayLight(Ruby runtime, IRubyObject obj) {
        return USE_PACKED_ARRAYS ? new RubyArrayOneObject(runtime, obj) : new RubyArrayNative<>(runtime, arrayOf(obj));
    }

    public static RubyArrayNative<?> newArrayLight(RubyClass arrayClass, IRubyObject obj) {
        return USE_PACKED_ARRAYS ? new RubyArrayOneObject(arrayClass, obj) : new RubyArrayNative<>(arrayClass, arrayOf(obj), false);
    }

    public static RubyArrayNative<?> newArrayLight(Ruby runtime, IRubyObject car, IRubyObject cdr) {
        return USE_PACKED_ARRAYS ? new RubyArrayTwoObject(runtime, car, cdr) : new RubyArrayNative<>(runtime, arrayOf(car, cdr));
    }

    public static RubyArrayNative<?> newArrayLight(RubyClass arrayClass, IRubyObject car, IRubyObject cdr) {
        return USE_PACKED_ARRAYS ? new RubyArrayTwoObject(arrayClass, car, cdr) : new RubyArrayNative<>(arrayClass, arrayOf(car, cdr), false);
    }

    public static RubyArrayNative<?> newArrayLight(Ruby runtime, IRubyObject... objs) {
        return new RubyArrayNative<>(runtime, objs, false);
    }

    @CRuby(value = "rb_assoc_new", file = "array.c")
    public static RubyArrayNative<?> newArray(Ruby runtime, IRubyObject car, IRubyObject cdr) {
        return USE_PACKED_ARRAYS ? new RubyArrayTwoObject(runtime, car, cdr) : new RubyArrayNative<>(runtime, arrayOf(car, cdr));
    }

    public static RubyArrayNative<?> newArray(Ruby runtime, IRubyObject first, IRubyObject second, IRubyObject third) {
        return new RubyArrayNative<>(runtime, arrayOf(first, second, third));
    }

    public static RubyArrayNative<?> newArray(Ruby runtime, IRubyObject first, IRubyObject second, IRubyObject third, IRubyObject fourth) {
        return new RubyArrayNative<>(runtime, arrayOf(first, second, third, fourth));
    }

    public static RubyArrayNative<?> newEmptyArray(Ruby runtime) {
        return new RubyArrayNative<>(runtime, NULL_ARRAY);
    }

    public static RubyArrayNative<?> newEmptyArray(Ruby runtime, RubyClass klass) {
        return new RubyArrayNative<>(runtime, klass, NULL_ARRAY);
    }

    /** rb_ary_new4, rb_ary_new3
     *
     */
    public static RubyArrayNative<?> newArray(Ruby runtime, IRubyObject[] args) {
        final int size = args.length;
        if (size == 0) {
            return newEmptyArray(runtime);
        }
        return isPackedArray(size) ? packedArray(runtime, args) : new RubyArrayNative<>(runtime, args.clone());
    }

    public static RubyArrayNative<?> newArray(Ruby runtime, Collection<? extends IRubyObject> collection) {
        if (collection.isEmpty()) {
            return newEmptyArray(runtime);
        }
        final IRubyObject[] arr = collection.toArray(IRubyObject.NULL_ARRAY);
        return isPackedArray(collection) ? packedArray(runtime, arr) : new RubyArrayNative<>(runtime, arr);
    }

    public static RubyArrayNative<?> newArray(Ruby runtime, List<? extends IRubyObject> list) {
        if (list.isEmpty()) {
            return newEmptyArray(runtime);
        }
        return isPackedArray(list) ? packedArray(runtime, list) : new RubyArrayNative<>(runtime, list.toArray(IRubyObject.NULL_ARRAY));
    }

    public static RubyArrayNative<?> newSharedArray(RubyClass arrayClass, IRubyObject[] shared) {
        var sharedArray = new RubyArrayNative<>(arrayClass, shared, true);

        sharedArray.isShared = true;

        return sharedArray;
    }

    private static RubyArrayNative<?> packedArray(final Ruby runtime, final IRubyObject[] args) {
        return args.length == 1 ?
                new RubyArrayOneObject(runtime, args[0]) :
                new RubyArrayTwoObject(runtime, args[0], args[1]);
    }

    private static RubyArrayNative<?> packedArray(final Ruby runtime, final List<? extends IRubyObject> args) {
        return args.size() == 1 ?
                new RubyArrayOneObject(runtime, args.get(0)) :
                new RubyArrayTwoObject(runtime, args.get(0), args.get(1));

    }

    private static boolean isPackedArray(final int size) {
        return USE_PACKED_ARRAYS && size <= 2;
    }

    private static boolean isPackedArray(final Collection<? extends IRubyObject> collection) {
        return USE_PACKED_ARRAYS && collection.size() <= 2;
    }

    /**
     * @see RubyArrayNative#newArrayMayCopy(Ruby, IRubyObject[], int, int)
     */
    public static RubyArrayNative newArrayMayCopy(Ruby runtime, IRubyObject... args) {
        return newArrayMayCopy(runtime, args, 0, args.length);
    }

    /**
     * @see RubyArrayNative#newArrayMayCopy(Ruby, IRubyObject[], int, int)
     */
    public static RubyArrayNative newArrayMayCopy(Ruby runtime, IRubyObject[] args, int start) {
        return newArrayMayCopy(runtime, args, start, args.length - start);
    }

    /**
     * Construct a new RubyArray given the specified range of elements in the source array. The elements
     * <i>may</i> be copied into a new backing store, and therefore you should not expect future changes to the
     * source array to be reflected. Conversely, you should not modify the array after passing it, since
     * the contents <i>may not</i> be copied.
     *
     * @param runtime the runtime
     * @param args the args
     * @param start start index
     * @param length number of elements
     * @return an array referencing the given elements
     */
    public static RubyArrayNative newArrayMayCopy(Ruby runtime, IRubyObject[] args, int start, int length) {
        if (length == 0) return newEmptyArray(runtime);

        if (USE_PACKED_ARRAYS) {
            if (length == 1) return new RubyArrayOneObject(runtime, args[start]);
            if (length == 2) return new RubyArrayTwoObject(runtime, args[start], args[start + 1]);
        }

        return newArrayNoCopy(runtime, args, start, length);
    }

    public static RubyArrayNative newArrayNoCopy(Ruby runtime, IRubyObject... args) {
        return new RubyArrayNative(runtime, args);
    }

    public static RubyArrayNative newArrayNoCopy(Ruby runtime, IRubyObject[] args, int begin) {
        assert begin >= 0 : "begin must be >= 0";
        assert begin <= args.length : "begin must be <= length";

        return new RubyArrayNative(runtime, args, begin, args.length - begin);
    }

    public static RubyArrayNative newArrayNoCopy(Ruby runtime, IRubyObject[] args, int begin, int length) {
        assert begin >= 0 : "begin must be >= 0";
        assert length >= 0 : "length must be >= 0";

        return new RubyArrayNative(runtime, args, begin, length);
    }

    public static RubyArrayNative newArrayNoCopyLight(Ruby runtime, IRubyObject[] args) {
        return new RubyArrayNative(runtime, args, false);
    }

    public static final int ARRAY_DEFAULT_SIZE = 16;
    private static final int SMALL_ARRAY_LEN = 16;

    private volatile boolean isShared = false;

    protected IRubyObject[] values;

    protected int begin = 0;
    protected int realLength = 0;

    /*
     * plain internal array assignment
     */
    private RubyArrayNative(Ruby runtime, IRubyObject[] vals) {
        super(runtime, runtime.getArray());
        this.values = vals;
        this.realLength = vals.length;
    }

    /*
     * plain internal array assignment
     */
    private RubyArrayNative(Ruby runtime, IRubyObject[] vals, boolean objectSpace) {
        super(runtime, runtime.getArray(), objectSpace);
        this.values = vals;
        this.realLength = vals.length;
    }

    /*
     * plain internal array assignment
     */
    public RubyArrayNative(Ruby runtime, IRubyObject[] vals, int begin, int length) {
        super(runtime, runtime.getArray());
        this.values = vals;
        this.begin = begin;
        this.realLength = length;
    }

    private RubyArrayNative(Ruby runtime, RubyClass metaClass, IRubyObject[] vals, int begin, int length, boolean objectSpace) {
        super(runtime, metaClass, objectSpace);
        this.values = vals;
        this.begin = begin;
        this.realLength = length;
    }

    public RubyArrayNative(Ruby runtime, int length) {
        super(runtime, runtime.getArray());
        this.values = IRubyObject.array(validateBufferLength(runtime, length));
    }

    /* NEWOBJ and OBJSETUP equivalent
     * fastest one, for shared arrays, optional objectspace
     */
    private RubyArrayNative(Ruby runtime, boolean objectSpace) {
        super(runtime, runtime.getArray(), objectSpace);
    }

    protected RubyArrayNative(Ruby runtime, RubyClass klass) {
        super(runtime, klass);
    }

    /* Array constructors taking the MetaClass to fulfil MRI Array subclass behaviour
     *
     */
    private RubyArrayNative(Ruby runtime, RubyClass klass, int length) {
        super(runtime, klass);
        values = IRubyObject.array(validateBufferLength(runtime, length));
    }

    private RubyArrayNative(Ruby runtime, RubyClass klass, IRubyObject[] vals, boolean objectspace) {
        super(runtime, klass, objectspace);
        values = vals;
        realLength = vals.length;
    }

    protected RubyArrayNative(Ruby runtime, RubyClass klass, boolean objectSpace) {
        super(runtime, klass, objectSpace);
    }

    public RubyArrayNative(Ruby runtime, RubyClass klass, IRubyObject[] vals) {
        super(runtime, klass);
        values = vals;
        realLength = vals.length;
    }

    public RubyArrayNative(RubyClass klass, IRubyObject[] vals, boolean shared) {
        super(klass);
        values = vals;
        realLength = vals.length;
        isShared = shared;
    }

    /**
     * Overridden by specialized arrays to fall back to IRubyObject[].
     */
    protected void unpack(ThreadContext context) {
    }

    private void alloc(ThreadContext context, int length) {
        IRubyObject[] newValues = IRubyObject.array(validateBufferLength(context, length));
        Helpers.fillNil(context, newValues);
        values = newValues;
        begin = 0;
    }

    private void realloc(ThreadContext context, int newLength, int valuesLength) {
        unpack(context);
        IRubyObject[] reallocated = IRubyObject.array(validateBufferLength(context, newLength));
        if (newLength > valuesLength) {
            Helpers.fillNil(context, reallocated, valuesLength, newLength);
            safeArrayCopy(context, values, begin, reallocated, 0, valuesLength); // elements and trailing nils
        } else {
            safeArrayCopy(context, values, begin, reallocated, 0, newLength); // ???
        }
        begin = 0;
        values = reallocated;
    }

    public int getLength() {
        return realLength;
    }

    /**
     * Return a Java array copy of the elements contained in this Array.
     *
     * This version always creates a new Java array that is exactly the length of the Array's elements.
     *
     * @return a Java array with exactly the size and contents of this RubyArray's elements
     */
    public IRubyObject[] toJavaArray(ThreadContext context) {
        IRubyObject[] copy = IRubyObject.array(realLength);
        copyInto(context, copy, 0);
        return copy;
    }

    /**
     * Return a reference to this RubyArray's underlying Java array, if it is not shared with another RubyArray, or
     * an exact copy of the relevant range otherwise.
     *
     * This method is typically used to work with the underlying array directly, knowing that it is not shared and that
     * all accesses must consider the begin offset.
     *
     * @return The underlying Java array for this RubyArray, or a copy if that array is shared.
     */

    public IRubyObject[] toJavaArrayUnsafe() {
        unpack(getRuntime().getCurrentContext());
        return !isShared ? values : toJavaArray();
    }

    /**
     * Return a Java array of the elements contained in this array, possibly a new array object.
     *
     * Use this method to potentially avoid making a new array and copying elements when the Array does not view a
     * subset of the underlying Java array.
     *
     * @return a Java array with exactly the size and contents of this RubyArray's elements, possibly the actual
     *         underlying array.
     */
    public IRubyObject[] toJavaArrayMaybeUnsafe() {
        unpack(getRuntime().getCurrentContext());
        return (!isShared && begin == 0 && values.length == realLength) ? values : toJavaArray();
    }

    public boolean isSharedJavaArray(RubyArray other) {
        if (!(other instanceof RubyArrayNative aryNative)) return false;

        return values == aryNative.values && begin == aryNative.begin && realLength == aryNative.getLength();
    }

    /** rb_ary_make_shared
    *
    */
    protected RubyArrayNative<?> makeShared() {
        var context = getRuntime().getCurrentContext();
        // TODO: (CON) Some calls to makeShared could create packed array almost as efficiently
        unpack(context);

        return makeShared(context, begin, realLength, arrayClass(context));
    }

    private RubyArrayNative makeShared(ThreadContext context, int beg, int len, RubyClass klass) {
        return makeShared(context, beg, len, new RubyArrayNative(context.runtime, klass));
    }

    private final RubyArrayNative makeShared(ThreadContext context, int beg, int len, RubyArrayNative sharedArray) {
        unpack(context);
        isShared = true;
        sharedArray.values = values;
        sharedArray.isShared = true;
        sharedArray.begin = beg;
        sharedArray.realLength = len;
        return sharedArray;
    }

    /** ary_shared_first
     *
     */
    private RubyArray makeSharedFirst(ThreadContext context, IRubyObject num, boolean last) {
        int n = toInt(context, num);

        if (n < 0) throw argumentError(context, "negative array size");
        if (n > realLength) n = realLength;

        return makeShared(context, last ? begin + realLength - n : begin, n, arrayClass(context));
    }

    @Deprecated(since = "10.0.0.0")
    protected final void modifyCheck() {
        modifyCheck(getCurrentContext());
    }

    @CRuby(value = "rb_ary_modify_check", file = "array.c")
    protected final void modifyCheck(ThreadContext context) {
        if (isFrozen()) throw context.runtime.newFrozenError(this);
    }

    @Deprecated(since = "10.0.0.0")
    protected void modify() {
        modify(getCurrentContext());
    }

    @CRuby(value = "rb_ary_modify", file = "array.c")
    protected void modify(ThreadContext context) {
        modifyCheck(context);
        if (isShared) {
            IRubyObject[] vals = IRubyObject.array(realLength);
            safeArrayCopy(context, values, begin, vals, 0, realLength);
            begin = 0;
            values = vals;
            isShared = false;
        }
    }

    /*  ================
     *  Instance Methods
     *  ================
     */

    @CRuby(value = "rb_ary_initialize", file = "array.c")
    public IRubyObject initialize(ThreadContext context, Block block) {
        modifyCheck(context);
        unpack(context);
        realLength = 0;
        if (block.isGiven()) warning(context, "given block not used");

        return this;
    }

    @CRuby(value = "rb_ary_initialize", file = "array.c")
    public IRubyObject initialize(ThreadContext context, IRubyObject arg0, Block block) {
        return initializeCommon(context, arg0, null, block);
    }

    @CRuby(value = "rb_ary_initialize", file = "array.c")
    public IRubyObject initialize(ThreadContext context, IRubyObject arg0, IRubyObject arg1, Block block) {
        return initializeCommon(context, arg0, arg1, block);
    }

    protected IRubyObject initializeCommon(ThreadContext context, IRubyObject arg0, IRubyObject arg1, Block block) {
        unpack(context);

        if (arg1 == null && !(arg0 instanceof RubyFixnum)) {
            IRubyObject val = arg0.checkArrayType();
            if (!val.isNil()) {
                replace(val);
                return this;
            }
        }

        long len = toLong(context, arg0);
        if (len < 0) throw argumentError(context, "negative array size");
        int ilen = validateBufferLength(context, len);

        modify(context);

        if (ilen > values.length - begin) {
            values = IRubyObject.array(ilen);
            begin = 0;
        }

        if (block.isGiven()) {
            if (arg1 != null) warn(context, "block supersedes default value argument");

            if (block.getSignature() == Signature.NO_ARGUMENTS) {
                IRubyObject nil = context.nil;
                for (int i = 0; i < ilen; i++) {
                    storeInternal(context, i, block.yield(context, nil));
                    realLength = i + 1;
                }
            } else {
                for (int i = 0; i < ilen; i++) {
                    storeInternal(context, i, block.yield(context, asFixnum(context, i)));
                    realLength = i + 1;
                }
            }

        } else {
            try {
                if (arg1 == null) {
                    //System.out.println("VAL.l: " + values.length + ", B: " + begin +"ilen: " + ilen);
                    //Helpers.fillNil(context, values, begin, begin + ilen);
                    Arrays.fill(values, begin, begin + ilen, context.nil);
                } else {
                    Arrays.fill(values, begin, begin + ilen, arg1);
                }
            } catch (ArrayIndexOutOfBoundsException ex) {
                throw concurrentModification(context, ex);
            }
            realLength = ilen;
        }
        return this;
    }

    /** rb_ary_initialize_copy
     *
     */
    public IRubyObject initialize_copy(ThreadContext context, IRubyObject orig) {
        return replace(orig);
    }

    /**
     * Overridden dup for fast-path logic.
     *
     * @return A new RubyArray sharing the original backing store.
     */
    @Override
    public IRubyObject dup() {
        CachingCallSite initCopy = sites(getRuntime().getCurrentContext()).initialize_copy;
        if (metaClass.getClassIndex() != ClassIndex.ARRAY || !initCopy.retrieveCache(this).method.isBuiltin()) return super.dup();

        Ruby runtime = metaClass.runtime;
        RubyArray dup = dupImpl(runtime, runtime.getArray());
        return dup;
    }

    protected RubyArrayNative dupImpl(Ruby runtime, RubyClass metaClass) {
        RubyArrayNative dup = new RubyArrayNative(runtime, metaClass, values, begin, realLength, true);
        dup.isShared = this.isShared = true;
        return dup;
    }

    @CRuby(value = "rb_ary_dup", file = "array.c")
    public RubyArrayNative aryDup() {
        // In 1.9, rb_ary_dup logic changed so that on subclasses of Array,
        // dup returns an instance of Array, rather than an instance of the subclass
        Ruby runtime = metaClass.runtime;
        return dupImpl(runtime, runtime.getArray());
    }

    @CRuby(value = "rb_ary_replace", file = "array.c")
    public IRubyObject replace(ThreadContext context, IRubyObject orig) {
        unpack(context);
        modifyCheck(context);

        if (this == orig) return this;

        var origArr = orig.convertToArray();

        if (origArr instanceof RubyArrayNative origArrNative) {
            origArrNative.unpack(context);
            origArrNative.isShared = true;

            isShared = true;
            values = origArrNative.values;
            realLength = origArrNative.getLength();
            begin = origArrNative.begin;
        } else {
            IRubyObject[] newValues = origArr.toJavaArray(context);

            isShared = true;
            values = newValues;
            realLength = newValues.length;
            begin = 0;
        }

        return this;
    }

    @CRuby(value = "rb_ary_to_s", file = "array.c")
    @Override
    public RubyString to_s(ThreadContext context) {
        return inspect(context);
    }

    // How searchEqual compares an element with the searched-for item
    private static final int SEARCH_GENERIC = 0;
    private static final int SEARCH_FIXNUM = 1;
    private static final int SEARCH_FLOAT = 2;

    /**
     * Decide once per search how {@link #searchEqual} compares elements with item. While
     * Integer#== (or Float#==) is still builtin, a Fixnum (or Float) item is compared with
     * elements of the same class directly instead of dispatching == for every element.
     */
    private static int searchKind(ThreadContext context, IRubyObject item) {
        if (item instanceof RubyFixnum) {
            return Builtins.checkIntegerEquals(context) ? SEARCH_FIXNUM : SEARCH_GENERIC;
        }
        if (item instanceof RubyFloat) {
            return Builtins.checkFloatEquals(context) ? SEARCH_FLOAT : SEARCH_GENERIC;
        }
        return SEARCH_GENERIC;
    }

    /**
     * Same result as {@code element == item}, given the kind {@link #searchKind} chose for item.
     * Elements of any other class still dispatch ==, so 1.0 == 1 keeps its Float semantics.
     */
    private static boolean searchEqual(ThreadContext context, int kind, IRubyObject element, IRubyObject item) {
        if (kind == SEARCH_FIXNUM) {
            if (element instanceof RubyFixnum fixnum) return fixnum.fastEqual((RubyFixnum) item);
        } else if (kind == SEARCH_FLOAT) {
            // identity first, so the very same NaN object is still found
            if (element instanceof RubyFloat flote) return element == item || flote.fastEqual((RubyFloat) item);
        }
        return equalInternal(context, element, item);
    }

    public boolean includes(ThreadContext context, IRubyObject item) {
        final int kind = searchKind(context, item);
        int end = realLength;
        for (int i = 0; i < end; i++) {
            final IRubyObject value = eltOk(i);
            if (searchEqual(context, kind, value, item)) return true;
        }

        return false;
    }

    @Override
    protected boolean includesByEql(ThreadContext context, IRubyObject item) {
        int end = realLength;
        for (int i = 0; i < end; i++) {
            final IRubyObject value = eltOk(i);
            if (eqlInternal(context, item, value)) return true;
        }

        return false;
    }

    @CRuby(value = "rb_ary_hash", file = "array.c")
    public RubyFixnum hash(ThreadContext context) {
        return asFixnum(context, hashImpl(context));
    }

    private long hashImpl(final ThreadContext context) {
        long h = Helpers.hashStart(context.runtime, realLength);

        h = Helpers.murmurCombine(h, System.identityHashCode(RubyArray.class));

        for (int i = 0; i < realLength; i++) {
            IRubyObject value = eltOk(i);
            long n = Helpers.safeHashLong(context, value);
            h = murmurCombine(h, n);
        }

        return hashEnd(h);
    }

    // NOTE: there's some (passing) RubySpec where [ ary ] is mocked with a custom hash
    // maybe JRuby doesn't need to obey 100% since it already has hashCode on other core types
    //@Override
    //public int hashCode() {
    //    return (int) hashImpl(getRuntime().getCurrentContext());
    //}
    public IRubyObject store(long index, IRubyObject value) {
        return store(metaClass.runtime.getCurrentContext(), index, value);
    }

    /**
     * Store an element at the specified index or throw if the index is invalid.
     * @param context the current thread context
     * @param index the offset to store the value
     * @param value the value to be stored
     * @return the value set
     */
    @CRuby(value = "rb_ary_store", file = "array.c")
    @JRubyAPI
    public IRubyObject store(ThreadContext context, long index, IRubyObject value) {
        if (index < 0 && (index += realLength) < 0) throw indexError(context, "index " + (index - realLength) + " out of array");
        if (index >= Integer.MAX_VALUE) throw indexError(context, "index " + index  + " too big");

        modify(context);

        storeInternal(context, (int) index, value);

        return value;
    }

    // note: packed arrays will unpack in overridden version of this
    @Override
    protected void storeInternal(ThreadContext context, final int index, final IRubyObject value) {
        assert index >= 0;

        if (index >= realLength) {
            resizeAndFillBackingArray(context, index);
            realLength = index + 1;
        }

        safeArraySet(context, values, begin + index, value);
    }

    private void resizeAndFillBackingArray(ThreadContext context, int index) {
        int valuesLength = values.length - begin;
        if (index >= valuesLength) {
            if (index - realLength >= 1) { // fill null values unassigned up to alloc'd capacity
                fillNil(context, values, begin + realLength, values.length);
            }
            storeRealloc(context, index, valuesLength);
        } else if (index - realLength >= 1) {
            int baseIndex = begin + realLength;
            fillNil(context, values, baseIndex, baseIndex + (index - realLength));
        }
    }

    private void storeRealloc(ThreadContext context, final int index, final int valuesLength) {
        long newLength = valuesLength >> 1;

        if (newLength < ARRAY_DEFAULT_SIZE) newLength = ARRAY_DEFAULT_SIZE;

        newLength += index;
        if (newLength >= Integer.MAX_VALUE) throw indexError(context, "index " + index  + " too big");

        realloc(context, (int) newLength, valuesLength);
    }

    @CRuby(value = "rb_ary_elt", file = "array.c")
    @Override
    protected final IRubyObject elt(long offset) {
        if (offset < 0 || offset >= realLength) {
            return metaClass.runtime.getNil();
        }
        return eltOk(offset);
    }

    public T eltOk(long offset) {
        try {
            return (T) eltInternal((int)offset);
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(getRuntime().getCurrentContext(), ex);
        }
    }

    public T eltSetOk(long offset, T value) {
        return eltSetOk((int) offset, value);
    }

    public T eltSetOk(int offset, T value) {
        try {
            return eltInternalSet(offset, value);
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(getRuntime().getCurrentContext(), ex);
        }
    }

    @CRuby(value = "rb_ary_entry", file = "array.c")
    public final IRubyObject entry(long offset) {
        return (offset < 0 ) ? elt(offset + realLength) : elt(offset);
    }

    public final IRubyObject entry(int offset) {
        return (offset < 0 ) ? elt(offset + realLength) : elt(offset);
    }

    public T eltInternal(int offset) {
        return (T) values[begin + offset];
    }

    public T eltInternalSet(int offset, T item) {
        values[begin + offset] = item;
        return item;
    }

    public IRubyObject fetch_values(ThreadContext context, IRubyObject[] args, Block block) {
        int length = args.length;
        RubyArray result = RubyArrayNative.newBlankArrayInternal(context.runtime, length);
        for (int i = 0; i < args.length; i++) {
            result.storeInternal(context, i, fetch(context, args[i], block));
        }
        return result;
    }

    @CRuby(value = "rb_ary_fetch", file = "array.c")
    public IRubyObject fetch(ThreadContext context, IRubyObject arg0, Block block) {
        long index = toLong(context, arg0);

        if (index < 0) index += realLength;
        if (index < 0 || index >= realLength) {
            if (block.isGiven()) return block.yield(context, arg0);
            throw indexError(context, "index " + index + " out of array");
        }

        return eltOk((int) index);
    }

   @CRuby(value = "rb_ary_fetch", file = "array.c")
   public IRubyObject fetch(ThreadContext context, IRubyObject arg0, IRubyObject arg1, Block block) {
       if (block.isGiven()) warn(context, "block supersedes default value argument");

       long index = toLong(context, arg0);

       if (index < 0) index += realLength;
       if (index < 0 || index >= realLength) {
           if (block.isGiven()) return block.yield(context, arg0);
           return arg1;
       }

       return eltOk((int) index);
   }

    @CRuby(value = "rb_ary_to_ary", file = "array.c")
    public static RubyArray aryToAry(ThreadContext context, IRubyObject obj) {
        IRubyObject tmp = TypeConverter.checkArrayType(context, obj);
        return tmp != context.nil ? (RubyArray) tmp : newArray(context.runtime, obj);
    }

    private void splice(ThreadContext context, int beg, int len, IRubyObject rpl) {
        if (len < 0) throw indexError(context, "negative length (" + len + ")");
        if (beg < 0 && (beg += realLength) < 0) throw indexError(context, "index " + (beg - realLength) + " out of array");

        final RubyArray rplArr;
        final int rlen;

        if (rpl == null) {
            rplArr = null;
            rlen = 0;
        } else if (rpl.isNil()) {
            // 1.9 replaces with nil
            rplArr = newArray(context.runtime, rpl);
            rlen = 1;
        } else {
            rplArr = aryToAry(context, rpl);
            rlen = rplArr.getLength();
        }

        splice(context, beg, len, rplArr, rlen);
    }

    @CRuby(value = "rb_ary_splice", file = "array.c")
    private void splice(ThreadContext context, int beg, int len, final RubyArray rplArr, final int rlen) {
        if (len < 0) throw indexError(context, "negative length (" + len + ")");
        if (beg < 0 && (beg += realLength) < 0) indexError(context, "index " + (beg - realLength) + " out of array");

        unpack(context);
        modify(context);

        int valuesLength = values.length - begin;
        if (beg >= realLength) {
            len = beg + rlen;
            if (len >= valuesLength) spliceRealloc(context, len, valuesLength);
            try {
                Helpers.fillNil(context, values, begin + realLength, begin + beg);
            } catch (ArrayIndexOutOfBoundsException e) {
                throw concurrentModification(context, e);
            }
            realLength = len;
        } else {
            if (beg + len > realLength) len = realLength - beg;
            int alen = realLength + rlen - len;
            if (alen >= valuesLength) spliceRealloc(context, alen, valuesLength);

            if (len != rlen) {
                safeArrayCopy(context, values, begin + (beg + len), values, begin + beg + rlen, realLength - (beg + len));
                realLength = alen;
            }
        }

        if (rlen > 0) {
            rplArr.copyInto(context, values, begin + beg, rlen);
        }
    }

    @CRuby(value = "rb_ary_splice", file = "array.c")
    private final void spliceOne(ThreadContext context, long beg, IRubyObject rpl) {
        if (beg < 0 && (beg += realLength) < 0) throw indexError(context, "index " + (beg - realLength) + " out of array");

        unpack(context);
        modify(context);

        int valuesLength = values.length - begin;
        if (beg >= realLength) {
            int len = (int) beg + 1;
            if (len >= valuesLength) spliceRealloc(context, len, valuesLength);
            Helpers.fillNil(context, values, begin + realLength, begin + ((int) beg));
            realLength = len;
        } else {
            int len = beg > realLength ? realLength - (int) beg : 0;
            int alen = realLength + 1 - len;
            if (alen >= valuesLength) spliceRealloc(context, alen, valuesLength);

            if (len == 0) {
                safeArrayCopy(context, values, begin + (int) beg, values, begin + (int) beg + 1, realLength - (int) beg);
                realLength = alen;
            }
        }

        safeArraySet(context, values, begin + (int) beg, rpl);
    }

    private void spliceRealloc(ThreadContext context, int length, int valuesLength) {
        int tryLength = calculateBufferLength(context.runtime, valuesLength);
        int len = length > tryLength ? length : tryLength;
        IRubyObject[] vals = IRubyObject.array(len);
        System.arraycopy(values, begin, vals, 0, realLength);

        // only fill if there actually will remain trailing storage
        if (len > length) Helpers.fillNil(context, vals, length, len);

        begin = 0;
        values = vals;
    }

    private void unshiftRealloc(ThreadContext context, int valuesLength) {
        int newLength = valuesLength >> 1;
        if (newLength < ARRAY_DEFAULT_SIZE) newLength = ARRAY_DEFAULT_SIZE;

        newLength = addBufferLength(context, valuesLength, newLength);
        IRubyObject[] vals = IRubyObject.array(newLength);

        int shiftedBegin = newLength - valuesLength;
        int unshiftedBegin = shiftedBegin - 1;

        // copy existing elements to the end of the new array, to leave room for future unshifts
        safeArrayCopy(context, values, begin, vals, shiftedBegin, valuesLength);
        Helpers.fillNil(context, vals, 0, unshiftedBegin);

        values = vals;
        begin = unshiftedBegin;
    }

    public IRubyObject insert() {
        throw argumentError(getRuntime().getCurrentContext(), 0, 1);
    }

    @CRuby(value = "rb_ary_insert", file = "array.c")
    public IRubyObject insert(ThreadContext context, IRubyObject arg) {
        modifyCheck(context);
        toLong(context, arg);
        return this;
    }

    public IRubyObject insert(ThreadContext context, IRubyObject arg1, IRubyObject arg2) {
        modifyCheck(context);
        insert(context, toLong(context, arg1), arg2);
        return this;
    }

    private void insert(ThreadContext context, long pos, IRubyObject val) {
        if (pos == -1) pos = realLength;
        else if (pos < 0) {
            long minpos = -realLength - 1;
            if (pos < minpos) throw indexError(context, "index " + pos + " too small for array; minimum: " + minpos);
            pos++;
        }

        spliceOne(context, pos, val); // rb_ary_new4
    }

    public IRubyObject insert(ThreadContext context, IRubyObject[] args) {
        switch (args.length) {
            case 0:
                return insert();
            case 1:
                return insert(args[0]);
            case 2:
                return insert(args[0], args[1]);
        }

        int argc = Arity.checkArgumentCount(context, args, 1, -1);

        modifyCheck(context);

        long pos = RubyNumeric.num2long(args[0]);

        if (argc == 1) return this;

        unpack(context);

        if (pos == -1) pos = realLength;
        if (pos < 0) pos++;

        RubyArrayNative inserted = new RubyArrayNative(context.runtime, false);
        inserted.values = args;
        inserted.begin = 1;
        inserted.realLength = argc - 1;

        splice(context, checkInt(context, pos), 0, inserted, inserted.getLength()); // rb_ary_new4

        return this;
    }

    @CRuby(value = "rb_ary_transpose", file = "array.c")
    public RubyArray transpose(ThreadContext context) {
        int alen = realLength;
        if (alen == 0) return aryDup();
        int elen = -1;
        IRubyObject[] result = null;

        for (int i = 0; i < alen; i++) {
            var tmp = elt(i).convertToArray();
            if (elen < 0) {
                elen = tmp.getLength();
                result = IRubyObject.array(elen);
                for (int j = 0; j < elen; j++) {
                    result[j] = newBlankArray(context, alen);
                }
            } else if (elen != tmp.getLength()) {
                throw indexError(context, "element size differs (" + tmp.getLength() + " should be " + elen + ")");
            }
            for (int j = 0; j < elen; j++) {
                ((RubyArray<?>) result[j]).storeInternal(context, i, tmp.elt(j));
            }
        }
        return new RubyArrayNative<>(context.runtime, result);
    }

    /** rb_values_at
     *
     */
    public IRubyObject values_at(ThreadContext context, IRubyObject[] args) {
        final int length = realLength;
        RubyArray<?> result = Create.allocArray(context, args.length);

        for (int i = 0; i < args.length; i++) {
            final IRubyObject arg = args[i];
            if (arg instanceof RubyFixnum fix) {
                result.append(context, entry(fix.getValue()));
                continue;
            }

            int[] begLen;
            if (arg instanceof RubyRange range) {
                if ((begLen = range.begLenInt(context, length, 1)) == null) continue;
            } else if (!(arg instanceof RubyArithmeticSequence) &&
                    RubyRange.rangeBeginLength(context, arg, length, begLen = new int[2], 1).isTrue()) {
                // range-like object responding to begin, end and exclude_end?
            } else {
                result.append(context, entry(toLong(context, arg)));
                continue;
            }

            final int beg = begLen[0];
            final int len = begLen[1];
            for (int j = 0; j < len; j++) {
                result.append(context, entry(j + beg));
            }
        }

        return result;
    }

    @CRuby(value = "rb_ary_subseq", file = "array.c")
    public IRubyObject subseq(long beg, long len) {
        return subseq(getRuntime().getArray(), beg, len, true);
    }

    /** rb_ary_subseq_step
     *
     */
    public IRubyObject subseq_step(ThreadContext context, RubyArithmeticSequence arg0) {
        long beg, len, end;
        long step = getStep(context, arg0);
        IRubyObject aseqBeg = getBegin(context, arg0);
        IRubyObject aseqEnd = getEnd(context, arg0);
        boolean aseqExcl = arg0.exclude_end(context).isTrue();
        len = realLength;

        if (step < 0) {
            if (aseqExcl && !aseqEnd.isNil()) {
                /* Handle exclusion before range reversal */
                aseqEnd = asFixnum(context, toLong(context, aseqEnd) + 1);

                /* Don't exclude the previous beginning */
                aseqExcl = false;
            }
            IRubyObject tmp = aseqBeg;
            aseqBeg = aseqEnd;
            aseqEnd = tmp;
        }

        if (step < -1 || step > 1) {
            int [] ret;
            try {
                ret = RubyRange.newRange(context, aseqBeg, aseqEnd, aseqExcl).begLenInt(context, (int)len, 1);
            } catch(RaiseException ex){
                if (ex.getException() instanceof RubyRangeError) {
                    // convert exception message using an ArithsemeticSequece arg.
                    // e.g.
                    // [1].slice((-101..-1)%2) shoud throw "((-101..-1).%(2)) out of range".
                    // The original exception message is "-1..-1 out of range".
                    throw rangeError(context, arg0.inspect(context) + " out of range");
                } else {
                    throw ex;
                }
            }
            if (ret != null && (ret[0] > len || ret[1] > len)) throw rangeError(context, arg0.inspect(context) + " out of range");
        }

        beg = aseqBeg.isNil() ? 0 : aseqBeg.convertToFloat().asLong(context);
        end = aseqEnd.isNil() ? -1 : aseqEnd.convertToFloat().asLong(context);

        if (aseqEnd.isNil()) aseqExcl = false;

        if (beg < 0) {
            beg += len;
            if (beg < 0) throw rangeError(context, "integer " + beg + " out of range of fixnum");
        }

        if (end < 0) end += len;
        if (!aseqExcl) end++;

        len = end - beg;

        if (len < 0) len = 0;

        long alen = realLength;
        if (beg > alen)  return context.nil;
        if (beg < 0 || len < 0) return context.nil;

        if (alen < len || alen < beg + len) len = alen - beg;

        if (len == 0) return Create.newEmptyArray(context);
        if (step == 0) throw rangeError(context, "slice step cannot be zero");
        if (step == 1) return subseq(beg, len);

        long orig_len = len;
        if (step > 0 && step >= len) return Create.newArray(context, eltOk(beg));

        if (step < 0 && (step < -len)) step = -len;

        long ustep = (step < 0) ? -step : step;
        len = (len + ustep - 1) / ustep;

        long j = beg + ((step > 0) ? 0 : (orig_len - 1));
        RubyArray<?> result1;
        result1 = Create.allocArray(context, len);
        RubyArray result = result1;

        for(long i = 0; i < len; ++i) {
            result.append(context, eltOk(j));
            j = j + step;
        }

        return result;
    }

    private IRubyObject getBegin(ThreadContext context, RubyArithmeticSequence arg0) {
      return arg0.begin(context);
    }

    private IRubyObject getEnd(ThreadContext context, RubyArithmeticSequence arg0) {
        return arg0.end(context);
    }

    private Long getStep(ThreadContext context, RubyArithmeticSequence arg0) {
        return arg0.step(context).isNil() ? null: toLong(context, arg0.step(context));
    }

    @CRuby(value = "rb_ary_subseq", file = "array.c")
    public IRubyObject subseqLight(long beg, long len) {
        return subseq(metaClass, beg, len, true);
    }

    public IRubyObject subseq(RubyClass metaClass, long beg, long len, boolean light) {
        Ruby runtime = metaClass.runtime;
        if (beg > realLength || beg < 0 || len < 0) return runtime.getNil();

        if (beg + len > realLength) {
            len = realLength - beg;
            if (len < 0) len = 0;
        }

        if (len == 0) return new RubyArrayNative(runtime, metaClass, IRubyObject.NULL_ARRAY, !light);
        return makeShared(runtime.getCurrentContext(), begin + (int) beg, (int) len, new RubyArrayNative(runtime, metaClass, !light));
    }

    @CRuby(value = "rb_ary_length", file = "array.c")
    public RubyFixnum length(ThreadContext context) {
        return asFixnum(context, realLength);
    }

    /**
     * A size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    protected static IRubyObject size(ThreadContext context, RubyArray self, IRubyObject[] args) {
        return self.length(context);
    }

    /** rb_ary_push - specialized rb_ary_store
     *
     */
    public RubyArray append(ThreadContext context, IRubyObject item) {
        unpack(context);
        modify(context);
        int valuesLength = values.length - begin;
        if (realLength == valuesLength) {
            if (realLength == Integer.MAX_VALUE) throw indexError(context, "index " + Integer.MAX_VALUE + " too big");

            long newLength = valuesLength + (valuesLength >> 1);
            if (newLength > Integer.MAX_VALUE) {
                newLength = Integer.MAX_VALUE;
            } else if (newLength < ARRAY_DEFAULT_SIZE) {
                newLength = ARRAY_DEFAULT_SIZE;
            }

            realloc(context, (int) newLength, valuesLength);
        }

        safeArraySet(context, values, begin + realLength++, item);

        return this;
    }

    public RubyArray push(ThreadContext context, IRubyObject item) {
        append(context, item);

        return this;
    }

    public RubyArray push(ThreadContext context, IRubyObject[] items) {
        if (items.length == 0) modifyCheck(context);
        for (IRubyObject item : items) {
            append(context, item);
        }
        return this;
    }

    @CRuby(value = "rb_ary_pop", file = "array.c")
    public IRubyObject pop(ThreadContext context) {
        unpack(context);
        modifyCheck(context);

        if (realLength == 0) return context.nil;

        if (isShared) {
            return safeArrayRef(context, values, begin + --realLength);
        } else {
            int index = begin + --realLength;
            return safeArrayRefSet(context, values, index, context.nil);
        }
    }

    public IRubyObject pop(ThreadContext context, IRubyObject num) {
        unpack(context);
        modifyCheck(context);
        RubyArray result = makeSharedFirst(context, num, true);
        realLength -= result.getLength();
        return result;
    }

    @CRuby(value = "rb_ary_shift", file = "array.c")
    public IRubyObject shift(ThreadContext context) {
        unpack(context);
        modifyCheck(context);

        if (realLength == 0) return context.nil;

        final IRubyObject obj = safeArrayRefCondSet(context, values, begin, !isShared, context.nil);
        begin++;
        realLength--;
        return obj;

    }

    public IRubyObject shift(ThreadContext context, IRubyObject num) {
        unpack(context);
        modify(context);

        RubyArray result = makeSharedFirst(context, num, false);

        int n = result.getLength();
        begin += n;
        realLength -= n;
        return result;
    }

    public IRubyObject unshift(ThreadContext context) {
        modifyCheck(context);
        return this;
    }
    
    @CRuby("rb_ary_unshift")
    public IRubyObject unshift(ThreadContext context, IRubyObject item) {
        unpack(context);

        if (begin == 0 || isShared) {
            modify(context);
            final int valuesLength = values.length - begin;
            if (valuesLength == 0) {
                alloc(context, ARRAY_DEFAULT_SIZE);
                begin = ARRAY_DEFAULT_SIZE - 1;
            } else if (realLength == valuesLength) {
                unshiftRealloc(context, valuesLength);
            } else {
                safeArrayCopy(context, values, begin, values, begin + 1, realLength);
            }
        } else {
            modifyCheck(context);
            begin--;
        }
        realLength++;
        values[begin] = item;
        return this;
    }

    public IRubyObject unshift(ThreadContext context, IRubyObject[] items) {
        unpack(context);

        if (items.length == 0) {
            modifyCheck(context);
            return this;
        }

        final int len = realLength;
        store(((long) len) + items.length - 1, context.nil);

        try {
            System.arraycopy(values, begin, values, begin + items.length, len);
            ArraySupport.copy(items, 0, values, begin, items.length);
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }

        return this;
    }

    @CRuby(value = "rb_ary_includes", file = "array.c")
    public RubyBoolean include_p(ThreadContext context, IRubyObject item) {
        return asBoolean(context, includes(context, item));
    }

    @CRuby(value = "rb_ary_aref", file = "array.c")
    public IRubyObject aref(ThreadContext context, IRubyObject arg0) {
        if (arg0 instanceof RubyArithmeticSequence) {
            return subseq_step(context, (RubyArithmeticSequence) arg0);
        } else {
            return arg0 instanceof RubyFixnum fixnum ? entry(fixnum.getValue()) : arefCommon(context, arg0);
        }
    }

    private IRubyObject arefCommon(ThreadContext context, IRubyObject arg0) {
        if (arg0 instanceof RubyRange range) {
            long[] beglen = range.begLen(context, realLength, 0);
            return beglen == null ? context.nil : subseq(beglen[0], beglen[1]);
        } else {
            ArraySites sites = sites(context);

            if (RubyRange.isRangeLike(context, arg0, sites.begin_checked, sites.end_checked, sites.exclude_end_checked)) {
                RubyRange range = RubyRange.rangeFromRangeLike(context, arg0, sites.begin, sites.end, sites.exclude_end);

                long[] beglen = range.begLen(context, realLength, 0);
                return beglen == null ? context.nil : subseq(beglen[0], beglen[1]);
            }
        }
        return entry(toLong(context, arg0));
    }

    public IRubyObject aref(ThreadContext context, IRubyObject arg0, IRubyObject arg1) {
        long beg = toLong(context, arg0);
        if (beg < 0) beg += realLength;
        return subseq(beg, toLong(context, arg1));
    }

    public IRubyObject aset(ThreadContext context, IRubyObject arg0, IRubyObject arg1) {
        modifyCheck(context);
        if (arg0 instanceof RubyFixnum) {
            store(((RubyFixnum) arg0).getValue(), arg1);
        } else if (arg0 instanceof RubyRange range) {
            int beg0 = checkLongForInt(context, range.begLen0(context, realLength));
            int beg1 = checkLongForInt(context, range.begLen1(context, realLength, beg0));
            splice(context, beg0, beg1, arg1);
        } else {
            asetFallback(context, arg0, arg1);
        }
        return arg1;
    }

    // stand in method for checkInt as it raises the wrong type of 
    // exception to mri
    private int checkLongForInt(ThreadContext context, long value) {
        if (((int)value) != value) throw indexError(context, String.format("index %d is too big", value));

        return (int)value;
    }

    private void asetFallback(ThreadContext context, IRubyObject arg0, IRubyObject arg1) {
        ArraySites sites = sites(context);

        if (RubyRange.isRangeLike(context, arg0, sites.begin_checked, sites.end_checked, sites.exclude_end_checked)) {
            RubyRange range = RubyRange.rangeFromRangeLike(context, arg0, sites.begin, sites.end, sites.exclude_end);

            int beg = checkInt(context, range.begLen0(context, realLength));
            splice(context, beg, checkInt(context, range.begLen1(context, realLength, beg)), arg1);
        } else {
            store(toLong(context, arg0), arg1);
        }
    }

    @CRuby(value = "rb_ary_aset", file = "array.c")
    public IRubyObject aset(ThreadContext context, IRubyObject arg0, IRubyObject arg1, IRubyObject arg2) {
        modifyCheck(context);
        splice(context, toInt(context, arg0), toInt(context, arg1), arg2);
        return arg2;
    }

    @CRuby(value = "rb_ary_at", file = "array.c")
    public IRubyObject at(ThreadContext context, IRubyObject pos) {
        return entry(toLong(context, pos));
    }

    @CRuby(value = "rb_ary_concat", file = "array.c")
    public RubyArray concat(ThreadContext context, IRubyObject obj) {
        modifyCheck(context);

        concat(context, obj.convertToArray());
        return this;
    }

    private void concat(ThreadContext context, RubyArray<?> obj) {
        splice(context, realLength, 0, obj, obj.getLength());
    }

    @CRuby(value = "ary_append", file = "array.c")
    public RubyArray aryAppend(ThreadContext context, RubyArray<?> y) {
        if (y.getLength() > 0) splice(context, realLength, 0, y, y.getLength());
        return this;
    }

    @CRuby(value = "rb_ary_concat_multi", file = "array.c")
    public RubyArray concat(ThreadContext context, IRubyObject[] objs) {
        modifyCheck(context);
        if (objs.length == 0) return this;

        final int len = objs.length;
        RubyArray<?> result = Create.allocArray(context, len);

        for (IRubyObject obj : objs) {
            result.concat(context, obj.convertToArray());
        }

        return aryAppend(context, result);
    }

    public RubyArray concat(IRubyObject obj) {
        return concat(metaClass.runtime.getCurrentContext(), obj);
    }

    @CRuby(value = "inspect_ary", file = "array.c")
    protected IRubyObject inspectAry(ThreadContext context) {
        RubyString str = RubyString.newStringLight(context.runtime, DEFAULT_INSPECT_STR_SIZE, USASCIIEncoding.INSTANCE);
        str.cat((byte) '[');

        for (int i = 0; i < realLength; i++) {

            RubyString s = inspect(context, safeArrayRef(context, values, begin + i));
            if (i > 0) {
                ByteList bytes = str.getByteList();
                bytes.append((byte) ',').append((byte) ' ');
            } else {
                EncodingUtils.encAssociateIndex(str, s.getEncoding());
            }
            str.catWithCodeRange(s);
        }
        str.cat((byte) ']');

        return str;
    }

    @CRuby(value = "rb_ary_inspect", file = "array.c")
    public RubyString inspect(ThreadContext context) {
        final Ruby runtime = context.runtime;
        if (realLength == 0) return newSharedString(context, EMPTY_ARRAY_BL);
        if (runtime.isInspecting(this)) return newSharedString(context, RECURSIVE_ARRAY_BL);

        try {
            runtime.registerInspecting(this);
            return (RubyString) inspectAry(context);
        } finally {
            runtime.unregisterInspecting(this);
        }
    }

    @CRuby(value = "rb_ary_first", file = "array.c")
    @JRubyAPI
    public IRubyObject first(ThreadContext context) {
        return realLength == 0 ? context.nil : eltOk(0);
    }

    @CRuby(value = "rb_ary_first", file = "array.c")
    @JRubyAPI
    public IRubyObject first(ThreadContext context, IRubyObject arg0) {
        long n = toLong(context, arg0);
        if (n > realLength) {
            n = realLength;
        } else if (n < 0) {
            throw argumentError(context, "negative array size (or size too big)");
        } else if (n == 1) {
            return Create.newArray(context, eltOk(0));
        } else if (n == 2) {
            return Create.newArray(context, eltOk(0), eltOk(1));
        }

        unpack(context);
        return makeShared(context, begin, (int) n, arrayClass(context));
    }


    @CRuby(value = "rb_ary_last", file = "array.c")
    @JRubyAPI
    public IRubyObject last(ThreadContext context) {
        return realLength == 0 ? context.nil : eltOk(realLength - 1);
    }

    @CRuby(value = "rb_ary_last", file = "array.c")
    public IRubyObject last(ThreadContext context, IRubyObject arg0) {
        long n = toLong(context, arg0);
        if (n > realLength) n = realLength;

        if (n < 0) throw argumentError(context, "negative array size (or size too big)");
        if (n == 1) return Create.newArray(context, eltOk(realLength - 1));
        if (n == 2) return Create.newArray(context, eltOk(realLength - 2), eltOk(realLength - 1));

        unpack(context);
        return makeShared(context, begin + realLength - (int) n, (int) n, arrayClass(context));
    }

    /**
     * mri: rb_ary_each
     */
    public IRubyObject each(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "each", RubyArray::size);

        for (int i = 0; i < size(); i++) {
            // do not coarsen the "safe" catch, since it will misinterpret AIOOBE from the yielded code.
            // See JRUBY-5434
            block.yield(context, eltOk(i));
        }
        return this;
    }

    public IRubyObject eachSlice(ThreadContext context, int size, Block block) {
        unpack(context);
        var array = arrayClass(context);

        // local copies of everything
        int realLength = this.getLength();
        int begin = this.begin;

        // sliding window
        RubyArrayNative window = makeShared(context, begin, size, array);

        // don't expose shared array to ruby
        Signature signature = block.getSignature();
        final boolean specificArity = signature.isFixed() && signature.required() != 1;

        for (; realLength >= size; realLength -= size) {
            block.yield(context, window);
            if (specificArity) { // array is never exposed to ruby, just use for yielding
                window.begin = begin += size;
            } else { // array may be exposed to ruby, create new
                window = makeShared(context, begin += size, size, array);
            }
        }

        // remainder
        if (realLength > 0) {
            window.realLength = realLength;
            block.yield(context, window);
        }
        return this;
    }

    public IRubyObject each_slice(ThreadContext context, IRubyObject arg, Block block) {
        final int size = toInt(context, arg);
        if (size <= 0) throw argumentError(context, "invalid slice size");
        return block.isGiven() ?
                eachSlice(context, size, block) :
                enumeratorizeWithSize(context, this, "each_slice", new IRubyObject[] { arg }, RubyArrayNative::eachSliceSize);
    }

    @CRuby(value = "rb_ary_each_index", file = "array.c")
    public IRubyObject eachIndex(ThreadContext context, Block block) {
        if (!block.isGiven()) throw context.runtime.newLocalJumpErrorNoBlock();

        for (int i = 0; i < realLength; i++) {
            block.yield(context, asFixnum(context, i));
        }
        return this;
    }

    public IRubyObject each_index(ThreadContext context, Block block) {
        return block.isGiven() ? eachIndex(context, block) : enumeratorizeWithSize(context, this, "each_index", RubyArray::size);
    }

    @CRuby(value = "rb_ary_reverse_each", file = "array.c")
    public IRubyObject reverseEach(ThreadContext context, Block block) {
        int len = realLength;

        while(len-- > 0) {
            // do not coarsen the "safe" catch, since it will misinterpret AIOOBE from the yielded code.
            // See JRUBY-5434
            block.yield(context, eltOk(len));
            if (realLength < len) len = realLength;
        }

        return this;
    }

    public IRubyObject reverse_each(ThreadContext context, Block block) {
        return block.isGiven() ? reverseEach(context, block) : enumeratorizeWithSize(context, this, "reverse_each", RubyArray::size);
    }

    @CRuby(value = "ary_join_0", file = "array.c")
    protected int joinStrings(RubyString sep, int max, RubyString result) {
        if (max > 0 && eltOk(0) instanceof EncodingCapable ec) result.setEncoding(ec.getEncoding());

        int i;
        try {
            for (i = 0; i < max; i++) {
                IRubyObject val = eltInternal(i);
                if (!(val instanceof RubyString)) break;
                if (i > 0 && sep != null) result.catWithCodeRange(sep);
                result.append(val);
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(getRuntime().getCurrentContext(), e);
        }

        return i;
    }

    @CRuby(value = "ary_join_1", file = "array.c")
    private RubyString joinAny(ThreadContext context, RubyString sep, int i, RubyString result, boolean[] first) {
        assert i >= 0 : "joining elements before beginning of array";
        JavaSites.CheckedSites to_str_checked = null;
        JavaSites.CheckedSites to_ary_checked = null;

        for (; i < realLength; i++) {
            if (i > 0 && sep != null) result.catWithCodeRange(sep);

            IRubyObject val = eltOk(i);

            if (val instanceof RubyString) {
                strJoin(result, (RubyString) val, first);
            } else if (val instanceof RubyArrayNative aryNative) {
                recursiveJoin(context, val, sep, result, aryNative, first);
            } else if (val instanceof RubyArray) {
                throw new RuntimeException("unsupported array type: " + val.getClass().getName());
            } else {
                if (to_str_checked == null) to_str_checked = sites(context).to_str_checked;

                IRubyObject tmp = TypeConverter.checkStringType(context, to_str_checked, val);
                if (tmp != context.nil) {
                    strJoin(result, (RubyString) tmp, first);
                    continue;
                }

                if (to_ary_checked == null) to_ary_checked = sites(context).to_ary_checked;

                tmp = TypeConverter.convertToTypeWithCheck(context, val, arrayClass(context), to_ary_checked);
                if (tmp != context.nil) {
                    if (tmp instanceof RubyArrayNative aryNative) {
                        recursiveJoin(context, val, sep, result, aryNative, first);
                    } else if (val instanceof RubyArray) {
                        throw new RuntimeException("unsupported array type: " + val.getClass().getName());
                    }
                } else {
                    strJoin(result, RubyString.objAsString(context, val), first);
                }
            }
        }

        return result;
    }

    // MRI: ary_join_1, str_join label
    private static void strJoin(RubyString result, RubyString val, boolean[] first) {
        result.catWithCodeRange(val);
        if (first[0]) {
            result.setEncoding(val.getEncoding());
            first[0] = false;
        }
    }

    private void recursiveJoin(final ThreadContext context, final IRubyObject outValue,
                               final RubyString sep, final RubyString result, final RubyArrayNative ary, final boolean[] first) {

        if (ary == this) throw argumentError(context, "recursive array join");

        first[0] = false;

        context.safeRecurse(JOIN_RECURSIVE, new JoinRecursive.State(ary, outValue, sep, result, first), outValue, "join", true);
    }

    @CRuby(value = "rb_ary_join", file = "array.c")
    public IRubyObject join(final ThreadContext context, IRubyObject sep) {
        if (sep == context.nil) sep = getDefaultSeparator(context);

        if (realLength == 0) return RubyString.newEmptyString(context.runtime, USASCIIEncoding.INSTANCE);

        int len = 1;
        RubyString sepString = null;
        if (sep != context.nil) {
            sepString = sep.convertToString();
            len += sepString.size() * (realLength - 1);
        }

        for (int i = 0; i < realLength; i++) {
            IRubyObject val = eltOk(i);
            IRubyObject tmp = val.checkStringType();
            if (tmp == context.nil || tmp != val) {
                if (i > realLength) i = realLength;
                len += (realLength - i) * 10;
                RubyString result = RubyString.newStringLight(context.runtime, len, USASCIIEncoding.INSTANCE);
                i = joinStrings(sepString, i, result);
                boolean[] first = new boolean[] { i == 0 };
                return joinAny(context, sepString, i, result, first);
            }

            len += ((RubyString) tmp).getByteList().length();
        }

        RubyString result = RubyString.newStringLight(context.runtime, len);
        joinStrings(sepString, realLength, result);

        return result;
    }

    public IRubyObject join(ThreadContext context) {
        return join(context, context.nil);
    }

    private IRubyObject getDefaultSeparator(ThreadContext context) {
        IRubyObject sep = globalVariables(context).get("$,");

        if (!sep.isNil()) warnDeprecated(context, "$, is set to non-nil value");

        return sep;
    }

    @CRuby(value = "rb_ary_to_a", file = "array.c")
    @Override
    public RubyArray to_a(ThreadContext context) {
        final RubyClass arrayClass = arrayClass(context);
        return this.metaClass != arrayClass ?
            dupImpl(context.runtime, arrayClass) : this;
    }

    public IRubyObject to_h(ThreadContext context, Block block) {
        boolean useSmallHash = realLength <= 10;
        RubyHash hash = useSmallHash ? newSmallHash(context) : newHash(context);

        for (int i = 0; i < realLength; i++) {
            IRubyObject e = eltOk(i);
            IRubyObject elt = block.isGiven() ? block.yield(context, e) : e;
            IRubyObject key_value_pair = elt.checkArrayType();

            if (key_value_pair == context.nil) throw typeError(context, "wrong element type ", elt, " at " + i + " (expected array)");

            RubyArray ary = (RubyArray)key_value_pair;
            if (ary.getLength() != 2) {
                throw argumentError(context, "wrong array length at " + i + " (expected 2, was " + ary.getLength() + ")");
            }

            if (useSmallHash) {
                hash.fastASetSmall(context.runtime, ary.eltOk(0), ary.eltOk(1), true);
            } else {
                hash.fastASet(context.runtime, ary.eltOk(0), ary.eltOk(1), true);
            }
        }
        return hash;
    }

    @CRuby(value = "rb_ary_equal", file = "array.c")
    @Override
    public IRubyObject op_equal(ThreadContext context, IRubyObject obj) {
        if (this == obj) return context.tru;

        if (!(obj instanceof RubyArray)) {
            if (obj == context.nil) return context.fals;

            if (!sites(context).respond_to_to_ary.respondsTo(context, obj, obj)) {
                return context.fals;
            }
            return Helpers.rbEqual(context, obj, this);
        }
        return RecursiveComparator.compare(context, sites(context).op_equal, this, obj, false);
    }

    public RubyBoolean compare(ThreadContext context, CallSite site, IRubyObject other) {
        if (!(other instanceof RubyArray)) {
            if (!sites(context).respond_to_to_ary.respondsTo(context, other, other)) return context.fals;

            return Helpers.rbEqual(context, other, this);
        }

        RubyArray ary = (RubyArray) other;

        if (realLength != ary.getLength()) return context.fals;

        // Whether a builtin value comparison may stand in for the call. The site calls == or eql?,
        // and the bits for both are shared, so a redefinition of either (including the Numeric#eql?
        // that Integer inherits, which dispatches to ==) turns the fast path off. Both Float builtins
        // are false for NaN and treat 0.0 and -0.0 as equal.
        boolean fixnumFast = Builtins.checkIntegerEquals(context);
        boolean floatFast = Builtins.checkFloatEquals(context);

        for (int i = 0; i < realLength; i++) {
            IRubyObject a = elt(i);
            IRubyObject b = ary.elt(i);

            if (a == b) continue; // matching MRI opt. mock frameworks can throw errors if we don't

            if (fixnumFast && a instanceof RubyFixnum fixA && b instanceof RubyFixnum fixB) {
                if (fixA.getValue() != fixB.getValue()) return context.fals;
                continue;
            }
            if (floatFast && a instanceof RubyFloat floatA && b instanceof RubyFloat floatB) {
                if (!floatA.fastEqual(floatB)) return context.fals;
                continue;
            }

            if (!site.call(context, a, a, b).isTrue()) return context.fals;
        }

        return context.tru;
    }

    @CRuby(value = "rb_ary_eql", file = "array.c")
    public IRubyObject eql(ThreadContext context, IRubyObject obj) {
        if(!(obj instanceof RubyArray)) {
            return context.fals;
        }
        return RecursiveComparator.compare(context, sites(context).eql, this, obj, true);
    }

    @CRuby(value = "rb_ary_compact_bang", file = "array.c")
    public IRubyObject compact_bang(ThreadContext context) {
        unpack(context);
        modify(context);

        int p = begin;
        int t = p;
        int end = p + realLength;

        try {
            while (t < end) {
                if (values[t].isNil()) {
                    t++;
                } else {
                    values[p++] = values[t++];
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }

        p -= begin;
        if (realLength == p) return context.nil;

        realloc(context, p, values.length - begin);
        realLength = p;
        return this;
    }

    @CRuby(value = "rb_ary_compact", file = "array.c")
    public IRubyObject compact(ThreadContext context) {
        RubyArray ary = aryDup();
        ary.compact_bang(context);
        return ary;
    }

    @CRuby(value = "rb_ary_empty_p", file = "array.c")
    public IRubyObject empty_p(ThreadContext context) {
        return realLength == 0 ? context.tru : context.fals;
    }

    @CRuby(value = "rb_ary_clear", file = "array.c")
    public IRubyObject rb_clear(ThreadContext context) {
        modifyCheck(context);

        if (isShared) {
            alloc(context, ARRAY_DEFAULT_SIZE);
            isShared = false;
        } else if (values.length > ARRAY_DEFAULT_SIZE << 1) {
            alloc(context, ARRAY_DEFAULT_SIZE << 1);
        } else {
            try {
                begin = 0;
                Helpers.fillNil(context, values, 0, realLength);
            } catch (ArrayIndexOutOfBoundsException e) {
                throw concurrentModification(context, e);
            }
        }

        realLength = 0;
        return this;
    }

    public IRubyObject fill(ThreadContext context, Block block) {
        if (!block.isGiven()) throw argumentError(context, 0, 1);
        return fillCommon(context, 0, realLength, block);
    }

    public IRubyObject fill(ThreadContext context, IRubyObject arg, Block block) {
        if (!block.isGiven()) return fillCommon(context, 0, realLength, arg);
        RubyRange range = checkRange(context, arg);
        if (range != null) {
            int[] beglen = range.begLenInt(context, realLength, 1);
            return fillCommon(context, beglen[0], beglen[1], block);
        }

        int beg = fillBegin(context, arg);
        return fillCommon(context, beg, fillLen(context, beg, null),  block);
    }

    public IRubyObject fill(ThreadContext context, IRubyObject arg1, IRubyObject arg2, Block block) {
        if (block.isGiven()) {
            int beg = fillBegin(context, arg1);
            return fillCommon(context, beg, fillLen(context, beg, arg2), block);
        }

        RubyRange range = checkRange(context, arg2);
        if (range != null) {
            int[] beglen = range.begLenInt(context, realLength, 1);
            return fillCommon(context, beglen[0], beglen[1], arg1);
        } else {
            int beg = fillBegin(context, arg2);
            return fillCommon(context, beg, fillLen(context, beg, null), arg1);
        }
    }

    // MRI: rb_range_beg_len also accepts an object responding to begin, end and exclude_end?
    private RubyRange checkRange(ThreadContext context, IRubyObject arg) {
        if (arg instanceof RubyRange range) return range;
        if (arg instanceof RubyFixnum) return null;

        RubyRange.RangeLike like = RubyRange.rangeValues(context, arg);
        return like == null ? null : RubyRange.newRange(context, like.begin, like.end, like.excl);
    }

    public IRubyObject fill(ThreadContext context, IRubyObject arg1, IRubyObject arg2, IRubyObject arg3, Block block) {
        if (block.isGiven()) throw argumentError(context, 3, 2);

        int beg = fillBegin(context, arg2);
        return fillCommon(context, beg, fillLen(context, beg, arg3), arg1);
    }

    private int fillBegin(ThreadContext context, IRubyObject arg) {
        int beg = arg.isNil() ? 0 : toInt(context, arg);
        if (beg < 0) {
            beg = realLength + beg;
            if (beg < 0) beg = 0;
        }
        return beg;
    }

    private long fillLen(ThreadContext context, long beg, IRubyObject arg) {
        return arg == null || arg.isNil() ? realLength - beg : toLong(context, arg);
    }

    protected IRubyObject fillCommon(ThreadContext context, int beg, long len, IRubyObject item) {
        unpack(context);
        modify(context);

        if (len < 0) return this;

        if (len > Integer.MAX_VALUE - beg) throw argumentError(context, "argument too big");

        int end = (int)(beg + len);
        if (end > realLength) {
            resizeAndFillBackingArray(context, end);
            realLength = end;
        }

        if (len > 0) {
            try {
                Arrays.fill(values, begin + beg, begin + end, item);
            } catch (ArrayIndexOutOfBoundsException ex) {
                throw concurrentModification(context, ex);
            }
        }

        return this;
    }

    protected IRubyObject fillCommon(ThreadContext context, int beg, long len, Block block) {
        unpack(context);
        modify(context);

        if (len < 0) return this;

        if (len > Integer.MAX_VALUE - beg) throw argumentError(context, "argument too big");

        int end = (int)(beg + len);
        if (end > realLength) {
            resizeAndFillBackingArray(context, end);
            realLength = end;
        }

        for (int i = beg; i < end; i++) {
            IRubyObject v = block.yield(context, asFixnum(context, i));
            if (i >= realLength) break;
            safeArraySet(context, values, begin + i, v);
        }
        return this;
    }


    @CRuby(value = "rb_ary_index", file = "array.c", note = "search for an object")
    public IRubyObject index(ThreadContext context, IRubyObject obj) {
        return indexFrom(context, obj, 0);
    }

    private IRubyObject indexFrom(ThreadContext context, IRubyObject obj, int start) {
        final int kind = searchKind(context, obj);
        for (int i = start; i < realLength; i++) {
            if (searchEqual(context, kind, eltOk(i), obj)) return asFixnum(context, i);
        }

        return context.nil;
    }

    @CRuby(value = "rb_ary_index", file = "array.c", note = "an object or only keywords")
    public IRubyObject index(ThreadContext context, IRubyObject arg, Block block) {
        if (takeKeywords(context)) {
            if (!block.isGiven()) return enumeratorize(context.runtime, this, "index", new IRubyObject[] { arg }, true);
            return indexFrom(context, indexStart(context, arg), block);
        }

        if (block.isGiven()) warn(context, "given block not used");
        return index(context, arg);
    }

    @CRuby(value = "rb_ary_index", file = "array.c", note = "an object and keywords")
    public IRubyObject index(ThreadContext context, IRubyObject obj, IRubyObject opts, Block block) {
        if (!takeKeywords(context)) throw argumentError(context, 2, 0, 1);

        if (block.isGiven()) warn(context, "given block not used");
        int start = indexStart(context, opts);
        return start < 0 ? context.nil : indexFrom(context, obj, start);
    }

    @CRuby(value = "rb_ary_index", file = "array.c", note = "block without keywords")
    public IRubyObject index(ThreadContext context, Block block) {
        ThreadContext.resetCallInfo(context);
        if (!block.isGiven()) return enumeratorize(context.runtime, this, "index");

        return indexFrom(context, 0, block);
    }

    private IRubyObject indexFrom(ThreadContext context, int start, Block block) {
        if (start < 0) return context.nil;

        for (int i = start; i < realLength; i++) {
            if (block.yield(context, eltOk(i)).isTrue()) return asFixnum(context, i);
        }

        return context.nil;
    }

    /**
     * Returns the position where a forward search with the {@code offset:} keyword starts. A negative
     * offset counts from the end. Returns -1 when it is still before the start of the array.
     */
    @CRuby(value = "offset_option", file = "array.c", note = "and the start of rb_ary_index")
    private int indexStart(ThreadContext context, IRubyObject opts) {
        IRubyObject value = ArgsUtil.extractKeywordArg(context, (RubyHash) opts, "offset");
        if (value == null) return 0;

        // to_int may change the array, so read its size after converting.
        long offset = toLong(context, value);
        if (offset < 0 && (offset += realLength) < 0) return -1;

        return offset < realLength ? (int) offset : realLength;
    }

    public IRubyObject bsearch(ThreadContext context, Block block) {
        if (!block.isGiven()) {
            return enumeratorize(context.runtime, this, "bsearch");
        }

        int rVal = bsearch_index_internal(context, block);
        if (rVal == -1) {
            return context.nil;
        } else {
            return eltOk(rVal);
        }
    }

    public IRubyObject bsearch_index(ThreadContext context, Block block) {
        if (!block.isGiven()) {
            return enumeratorize(context.runtime, this, "bsearch_index");
        }
        int rVal = bsearch_index_internal(context, block);
        if (rVal == -1) {
            return context.nil;
        } else {
            return asFixnum(context, rVal);
        }
    }

    private int bsearch_index_internal(ThreadContext context, Block block) {
        Ruby runtime = context.runtime;

        int low = 0, high = realLength, mid;
        boolean smaller = false, satisfied = false;
        IRubyObject v;
        CallSite op_cmp = null;

        while (low < high) {
            mid = low + ((high - low) / 2);
            v = block.yieldSpecific(context, eltOk(mid));

            if (v instanceof RubyFixnum fixnum) {
                long fixValue = fixnum.getValue();
                if (fixValue == 0) return mid;
                smaller = fixValue < 0;
            } else if (v == context.tru) {
                satisfied = true;
                smaller = true;
            } else if (v == context.fals || v == context.nil) {
                smaller = false;
            } else if (runtime.getNumeric().isInstance(v)) {
                if (op_cmp == null) op_cmp = sites(context).op_cmp_bsearch;
                var zero = asFixnum(context, 0);
                switch (RubyComparable.cmpint(context, op_cmp.call(context, v, v, zero), v, zero)) {
                    case 0: return mid;
                    case 1: smaller = false; break;
                    case -1: smaller = true;
                }
            } else {
                throw typeError(context, "wrong argument type ", v, " (must be numeric, true, false or nil");
            }
            if (smaller) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        if (low == realLength) return -1;
        if (!satisfied) return -1;
        return low;
    }

    @CRuby(value = "rb_ary_rindex", file = "array.c", note = "search for an object")
    public IRubyObject rindex(ThreadContext context, IRubyObject obj) {
        unpack(context);

        return rindexFrom(context, obj, realLength - 1);
    }

    private IRubyObject rindexFrom(ThreadContext context, IRubyObject obj, int start) {
        final int kind = searchKind(context, obj);
        int i = start + 1;

        while (i-- > 0) {
            if (i > realLength) {
                i = realLength;
                continue;
            }
            if (searchEqual(context, kind, eltOk(i), obj)) return asFixnum(context, i);
        }

        return context.nil;
    }

    @CRuby(value = "rb_ary_rindex", file = "array.c", note = "an object or only keywords")
    public IRubyObject rindex(ThreadContext context, IRubyObject arg, Block block) {
        if (takeKeywords(context)) {
            if (!block.isGiven()) return enumeratorize(context.runtime, this, "rindex", new IRubyObject[] { arg }, true);
            return rindexFrom(context, rindexStart(context, arg), block);
        }

        if (block.isGiven()) warn(context, "given block not used");
        return rindex(context, arg);
    }

    @CRuby(value = "rb_ary_rindex", file = "array.c", note = "an object and keywords")
    public IRubyObject rindex(ThreadContext context, IRubyObject obj, IRubyObject opts, Block block) {
        if (!takeKeywords(context)) throw argumentError(context, 2, 0, 1);

        if (block.isGiven()) warn(context, "given block not used");
        int start = rindexStart(context, opts);
        unpack(context);
        return rindexFrom(context, obj, start);
    }

    @CRuby(value = "rb_ary_rindex", file = "array.c", note = "block without keywords")
    public IRubyObject rindex(ThreadContext context, Block block) {
        ThreadContext.resetCallInfo(context);
        if (!block.isGiven()) return enumeratorize(context.runtime, this, "rindex");

        return rindexFrom(context, realLength - 1, block);
    }

    private IRubyObject rindexFrom(ThreadContext context, int start, Block block) {
        int i = start + 1;

        while (i-- > 0) {
            if (i >= realLength) {
                i = realLength;
                continue;
            }
            if (block.yield(context, eltOk(i)).isTrue()) return asFixnum(context, i);
        }

        return context.nil;
    }

    /**
     * Returns the position where a backward search with the {@code offset:} keyword starts. A negative
     * offset counts from the end, and one past the end starts at the last element. Returns -1 when the
     * offset is still before the start of the array, which finds nothing.
     */
    @CRuby(value = "offset_option", file = "array.c", note = "and the start of rb_ary_rindex")
    private int rindexStart(ThreadContext context, IRubyObject opts) {
        IRubyObject value = ArgsUtil.extractKeywordArg(context, (RubyHash) opts, "offset");
        if (value == null) return realLength - 1;

        // to_int may change the array, so read its size after converting.
        long offset = toLong(context, value);
        int last = realLength - 1;
        if (offset < 0 && (offset += realLength) < 0) return -1;

        return offset < last ? (int) offset : last;
    }

    private static boolean takeKeywords(ThreadContext context) {
        return ThreadContext.hasNonemptyKeywords(ThreadContext.resetCallInfo(context));
    }

    @CRuby(value = "rb_ary_reverse_bang", file = "array.c")
    public IRubyObject reverse_bang(ThreadContext context) {
        modify(context);

        try {
            if (realLength > 1) {
                int len = realLength;
                for (int i = 0; i < len >> 1; i++) {
                    T tmp = eltInternal(i);
                    eltInternalSet(i, eltInternal(len - i - 1));
                    eltInternalSet(len - i - 1, tmp);
                }
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }
        return this;
    }

    @CRuby(value = "rb_ary_reverse_m", file = "array.c")
    @JRubyAPI
    public IRubyObject reverse(ThreadContext context) {
        return realLength > 1 ? safeReverse() : aryDup();
    }

    protected RubyArray safeReverse() {
        int length = realLength;
        int myBegin = this.begin;
        IRubyObject[] myValues = this.values;
        IRubyObject[] vals = IRubyObject.array(length);

        final Ruby runtime = metaClass.runtime;
        try {
            for (int i = 0; i <= length >> 1; i++) {
                vals[i] = myValues[myBegin + length - i - 1];
                vals[length - i - 1] = myValues[myBegin + i];
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(runtime.getCurrentContext(), e);
        }
        return new RubyArrayNative(runtime, runtime.getArray(), vals);
    }

    /**
     * Collect the contents of this array after filtering through block, or return a new equivalent array if the block
     * is not given (!isGiven()).
     *
     * @param context the current context
     * @param block a block for filtering or NULL_BLOCK
     * @return an array of the filtered or unfiltered results
     */
    public RubyArray collectArray(ThreadContext context, Block block) {
        if (!block.isGiven()) return makeShared();

        RubyArray<?> ary = Create.allocArray(context, realLength);

        for (int i = 0; i < realLength; i++) {
            // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield (see JRUBY-5434)
            // arr[i] = ...
            ary.append(context, block.yieldNonArray(context, eltOk(i), null));
        }

        return ary;
    }

    /**
     * Produce a new enumerator that will filter the contents of this array using {@link #collectArray(ThreadContext, Block)}.
     *
     * @param context the current context
     * @return an enumerator that will filter results
     */
    public RubyEnumerator collectEnum(ThreadContext context) {
        return enumWithSize(context, this, "collect", RubyArray::size);
    }

    /**
     * @see #collectArray(ThreadContext, Block)
     */
    public RubyArray collect(ThreadContext context, Block block) {
        return collectArray(context, block);
    }

    @CRuby(value = "rb_ary_collect", file = "array.c")
    public IRubyObject rbCollect(ThreadContext context, Block block) {
        return block.isGiven() ? collectArray(context, block) : collectEnum(context);
    }

    public IRubyObject map(ThreadContext context, Block block) {
        return block.isGiven() ? collectArray(context, block) : enumeratorizeWithSize(context, this, "map", RubyArray::size);
    }

    @CRuby(value = "rb_ary_collect_bang", file = "array.c")
    public RubyArray collectBang(ThreadContext context, Block block) {
        if (!block.isGiven()) throw context.runtime.newLocalJumpErrorNoBlock();
        modify(context);

        for (int i = 0; i < realLength; i++) {
            // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield
            // See JRUBY-5434
            storeInternal(context, i, block.yield(context, eltOk(i)));
        }

        return this;
    }

    @CRuby(value = "rb_ary_collect_bang", file = "array.c")
    public IRubyObject collect_bang(ThreadContext context, Block block) {
        return block.isGiven() ? collectBang(context, block) : enumeratorizeWithSize(context, this, "collect!", RubyArray::size);
    }

    @CRuby(value = "rb_ary_collect_bang", file = "array.c")
    public IRubyObject map_bang(ThreadContext context, Block block) {
        return block.isGiven() ? collectBang(context, block) : enumeratorizeWithSize(context, this, "map!", RubyArray::size);
    }

    @CRuby(value = "rb_ary_select", file = "array.c")
    public IRubyObject selectCommon(ThreadContext context, Block block) {
        final Ruby runtime = context.runtime;

        // Packed array logic
        switch (realLength) {
            case 1: {
                IRubyObject value = eltOk(0);
                if (block.yield(context, value).isTrue()) return new RubyArrayOneObject(runtime, value);
                return newEmptyArray(runtime);
            }
            case 2: {
                IRubyObject value = eltOk(0);
                boolean first = block.yield(context, value).isTrue();
                IRubyObject value2 = eltOk(1);
                boolean second = block.yield(context, value2).isTrue();
                if (first) {
                    if (second) return newArray(runtime, value, value2);
                    return newArray(runtime, value);
                } else if (second) {
                    return newArray(runtime, value2);
                }
                return newEmptyArray(runtime);
            }
        }

        RubyArray<?> result = Create.allocArray(context, realLength);

        for (int i = 0; i < realLength; i++) {
            // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield (see JRUBY-5434)
            IRubyObject value = eltOk(i);
            if (block.yield(context, value).isTrue()) result.append(context, value);
        }

        return result;
    }

    public IRubyObject select(ThreadContext context, Block block) {
        return block.isGiven() ? selectCommon(context, block) : enumeratorizeWithSize(context, this, "select", RubyArray::size);
    }

    public IRubyObject select_bang(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "select!", RubyArray::size);

        unpack(context);
        modify(context);

        boolean modified = false;
        int len0 = 0, len1 = 0;

        try {
            int i1, i2;
            for (i1 = i2 = 0; i1 < realLength; len0 = ++i1) {
                // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield (see JRUBY-5434)
                IRubyObject value = eltOk(i1);

                if (!block.yield(context, value).isTrue()) {
                    modified = true;
                    continue;
                }

                if (i1 != i2) eltSetOk(i2, (T) value);
                len1 = ++i2;
            }
            return (i1 == i2) ? context.nil : this;
        }
        finally {
            if (modified) checkFrozen();
            selectBangEnsure(context, len0, len1);
        }
    }

    public IRubyObject keep_if(ThreadContext context, Block block) {
        if (!block.isGiven()) {
            return enumeratorizeWithSize(context, this, "keep_if", RubyArray::size);
        }
        select_bang(context, block);
        return this;
    }

    @CRuby(value = "rb_ary_delete", file = "array.c")
    public IRubyObject delete(ThreadContext context, IRubyObject item, Block block) {
        unpack(context);
        int i2 = 0;
        IRubyObject value = item;

        for (int i1 = 0; i1 < realLength; i1++) {
            // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from equalInternal (see JRUBY-5434)
            IRubyObject e = safeArrayRef(context, values, begin + i1);
            if (equalInternal(context, e, item)) {
                value = e;
                continue;
            }
            if (i1 != i2) store(i2, e);
            i2++;
        }

        if (realLength == i2) return block.isGiven() ? block.yield(context, item) : context.nil;

        modify(context);

        final int myRealLength = this.realLength;
        final int myBegin = this.begin;
        final IRubyObject[] myValues = this.values;
        try {
            if (myRealLength > i2) {
                Helpers.fillNil(context, myValues, myBegin + i2, myBegin + myRealLength);
                this.realLength = i2;
                int valuesLength = myValues.length - myBegin;
                if (i2 << 1 < valuesLength && valuesLength > ARRAY_DEFAULT_SIZE) realloc(context, i2 << 1, valuesLength);
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }

        return value;
    }

    @CRuby(value = "rb_ary_delete_at", file = "array.c")
    public IRubyObject delete_at(ThreadContext context, int pos) {
        int len = realLength;
        if (pos >= len || (pos < 0 && (pos += len) < 0)) return context.nil;

        unpack(context);
        modify(context);

        try {
            IRubyObject obj = values[begin + pos];
            // fast paths for head and tail
            if (pos == 0) {
                values[begin] = context.nil;
                begin++;
                realLength--;
                return obj;
            } else if (pos == realLength - 1) {
                values[begin + realLength - 1] = context.nil;
                realLength--;
                return obj;
            }

            System.arraycopy(values, begin + pos + 1, values, begin + pos, len - (pos + 1));
            values[begin + len - 1] = context.nil;
            realLength--;

            return obj;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }
    }

    @CRuby(value = "rb_ary_delete_at_m", file = "array.c")
    public IRubyObject delete_at(ThreadContext context, IRubyObject obj) {
        return delete_at(toInt(context, obj));
    }

    @CRuby(value = "rb_ary_reject_bang", file = "array.c")
    public final IRubyObject rejectCommon(ThreadContext context, Block block) {
        var ary = Create.newArray(context);

        for (int i = 0; i < realLength; i++) {
            IRubyObject v = eltOk(i);
            if (!block.yieldSpecific(context, v).isTrue()) {
                ary.push(context, v);
            }
        }
        return ary;
    }

    public IRubyObject reject(ThreadContext context, Block block) {
        return block.isGiven() ? rejectCommon(context, block) : enumeratorizeWithSize(context, this, "reject", RubyArray::size);
    }

    @CRuby(value = "ary_reject_bang", file = "array.c")
    @CRuby(value = "reject_bang_i", file = "array.c")
    public IRubyObject rejectBang(ThreadContext context, Block block) {
        unpack(context);
        modify(context);

        final int beg = begin;
        boolean modified = false;

        int len0 = 0, len1 = 0;
        try {
            int i1, i2;
            for (i1 = i2 = 0; i1 < realLength; len0 = ++i1) {
                final IRubyObject[] values = this.values;
                // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield (see JRUBY-5434)
                IRubyObject value = safeArrayRef(context, values, beg + i1);

                if (block.yield(context, value).isTrue()) {
                    modified = true;
                    continue;
                }

                if (i1 != i2) safeArraySet(context, values, beg + i2, value);

                len1 = ++i2;
            }

            return (i1 == i2) ? context.nil : this;
        } finally {
            if (modified) checkFrozen();
            selectBangEnsure(context, len0, len1);
        }
    }

    @CRuby(value = "select_bang_ensure", file = "array.c")
    private void selectBangEnsure(ThreadContext context, int i1, int i2) {
        int len = realLength;

        if (i2 < len && i2 < i1) {
            int tail = 0;
            int beg = begin;
            if (i1 < len) {
                tail = len - i1;
                safeArrayCopy(context, values, beg + i1, values, beg + i2, tail);
            }
            else if (realLength > 0) {
                // nil out left-overs to avoid leaks (MRI doesn't)
                try {
                    Helpers.fillNil(context, values, beg + i2, beg + i1);
                } catch (ArrayIndexOutOfBoundsException ex) {
                    throw concurrentModification(context, ex);
                }
            }
            realLength = i2 + tail;
        }
    }

    public IRubyObject reject_bang(ThreadContext context, Block block) {
        return block.isGiven() ? rejectBang(context, block) : enumeratorizeWithSize(context, this, "reject!", RubyArray::size);
    }

    @CRuby(value = "rb_ary_delete_if", file = "array.c")
    public IRubyObject deleteIf(ThreadContext context, Block block) {
        rejectBang(context, block);
        return this;
    }

    public IRubyObject delete_if(ThreadContext context, Block block) {
        return block.isGiven() ? deleteIf(context, block) : enumeratorizeWithSize(context, this, "delete_if", RubyArray::size);
    }

    @CRuby(value = "rb_ary_zip", file = "array.c")
    public IRubyObject zip(ThreadContext context, IRubyObject[] args, Block block) {
        RubyClass array = arrayClass(context);
        ArraySites sites = sites(context);

        final IRubyObject[] newArgs = IRubyObject.array(args.length);

        boolean hasUncoercible = false;
        JavaSites.CheckedSites to_ary_checked = sites.to_ary_checked;
        for (int i = 0; i < args.length; i++) {
            newArgs[i] = TypeConverter.convertToType(context, args[i], array, to_ary_checked, false);
            if (newArgs[i].isNil()) {
                hasUncoercible = true;
            }
        }

        // Handle uncoercibles by trying to_enum conversion
        if (hasUncoercible) {
            CallSite to_enum = sites.to_enum;
            RubySymbol each = asSymbol(context, "each");
            for (int i = 0; i < args.length; i++) {
                IRubyObject arg = args[i];
                if (!arg.respondsTo("each")) throw typeError(context, arg, "must respond to :each");
                newArgs[i] = to_enum.call(context, arg, arg, each);
            }
        }

        if (hasUncoercible) {
            return zipCommon(context, newArgs, block, (ctx, arg, i) -> RubyEnumerable.zipEnumNext(ctx, arg));
        } else {
            return zipCommon(context, newArgs, block, (ctx, arg, i) -> ((RubyArray) arg).elt(i));
        }
    }

    // This can be shared with RubyEnumerable to clean #zipCommon{Enum,Arg} a little
    public static interface ArgumentVisitor {
        IRubyObject visit(ThreadContext ctx, IRubyObject arg, int i);
    }

    private IRubyObject zipCommon(ThreadContext context, IRubyObject[] args, Block block, ArgumentVisitor visitor) {
        if (block.isGiven()) {
            for (int i = 0; i < realLength; i++) {
                IRubyObject[] tmp = IRubyObject.array(addBufferLength(context, args.length, 1));
                // Do not coarsen the "safe" check, since it will misinterpret AIOOBE from the yield
                // See JRUBY-5434
                tmp[0] = eltInternal(i);
                for (int j = 0; j < args.length; j++) {
                    tmp[j + 1] = visitor.visit(context, args[j], i);
                }
                block.yield(context, newArrayMayCopy(context.runtime, tmp));
            }
            return context.nil;
        }

        IRubyObject[] result = IRubyObject.array(realLength);
        try {
            for (int i = 0; i < realLength; i++) {
                IRubyObject[] tmp = IRubyObject.array(addBufferLength(context, args.length, 1));
                tmp[0] = eltInternal(i);
                for (int j = 0; j < args.length; j++) {
                    tmp[j + 1] = visitor.visit(context, args[j], i);
                }
                result[i] = newArrayMayCopy(context.runtime, tmp);
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
        return newArrayMayCopy(context.runtime, result);
    }

    @CRuby(value = "rb_ary_cmp", file = "array.c")
    public IRubyObject op_cmp(ThreadContext context, IRubyObject obj) {
        boolean isAnArray = (obj instanceof RubyArray) || obj.getMetaClass().getSuperClass() == arrayClass(context);

        if (!isAnArray && !sites(context).respond_to_to_ary.respondsTo(context, obj, obj, true)) {
            return context.nil;
        }

        RubyArray ary2;
        if (!isAnArray) {
            ary2 = (RubyArray) sites(context).to_ary.call(context, obj, obj);
        } else {
            ary2 = obj.convertToArray();
        }

        return cmpCommon(context, ary2);
    }

    private IRubyObject cmpCommon(ThreadContext context, RubyArray ary2) {
        if (this == ary2 || context.runtime.isInspecting(this)) return asFixnum(context, 0);

        try {
            context.runtime.registerInspecting(this);

            int len = realLength;
            if (len > ary2.getLength()) len = ary2.getLength();

            CallSite cmp = sites(context).cmp;
            for (int i = 0; i < len; i++) {
                IRubyObject elt = elt(i);
                IRubyObject v = cmp.call(context, elt, elt, ary2.elt(i));
                if (!(v instanceof RubyFixnum fixnum) || fixnum.getValue() != 0) return v;
            }
        } finally {
            context.runtime.unregisterInspecting(this);
        }

        int len = realLength - ary2.getLength();
        int cmpValue = len == 0 ? 0 : (len > 0 ? 1 : -1);   // -1 ... 0 ... 1
        return asFixnum(context, cmpValue);
    }

    private IRubyObject slice_internal(ThreadContext context, int pos, int len) {
        if (len < 0) return context.nil;
        int orig_len = realLength;
        if (pos < 0) {
            pos += orig_len;
            if (pos < 0) return context.nil;
        }

        if (orig_len < pos) return context.nil;
        if (orig_len < pos + len) len = orig_len - pos;

        if (len == 0) return Create.newEmptyArray(context);

        unpack(context);

        var result = makeShared(context, begin + pos, len, arrayClass(context));
        splice(context, pos, len, null, 0);

        return result;
    }

    @CRuby(value = "rb_ary_slice_bang", file = "array.c")
    public IRubyObject slice_bang(ThreadContext context, IRubyObject arg0) {
        modifyCheck(context);

        RubyRange range = checkRange(context, arg0);
        if (range != null) {
            if (!range.checkBegin(context, realLength)) return context.nil;

            int pos = checkInt(context, range.begLen0(context, realLength));
            int len = checkInt(context, range.begLen1(context, realLength, pos));
            return slice_internal(context, pos, len);
        }
        return delete_at(toInt(context, arg0));
    }

    @CRuby(value = "rb_ary_slice_bang", file = "array.c")
    public IRubyObject slice_bang(ThreadContext context, IRubyObject arg0, IRubyObject arg1) {
        modifyCheck(context);

        return slice_internal(context, toInt(context, arg0), toInt(context, arg1));
    }

    @CRuby(value = "rb_ary_assoc", file = "array.c")
    public IRubyObject assoc(ThreadContext context, IRubyObject key) {
        for (int i = 0; i < realLength; i++) {
            IRubyObject v = TypeConverter.checkArrayType(context, sites(context).to_ary_checked, eltOk(i));
            if (v instanceof RubyArray arr && arr.size() > 0) {
                if (arr.getLength() > 0 && equalInternal(context, arr.elt(0), key)) return arr;
            }
        }

        return context.nil;
    }

    @CRuby(value = "rb_ary_rassoc", file = "array.c")
    public IRubyObject rassoc(ThreadContext context, IRubyObject value) {
        for (int i = 0; i < realLength; i++) {
            IRubyObject v = TypeConverter.checkArrayType(context, sites(context).to_ary_checked, eltOk(i));
            if (v instanceof RubyArray) {
                RubyArray arr = (RubyArray)v;
                if (arr.getLength() > 1 && equalInternal(context, arr.eltOk(1), value)) return arr;
            }
        }

        return context.nil;
    }

    // MRI array.c flatten
    protected boolean flatten(ThreadContext context, final int level, final RubyArrayNative result) {
        // TODO: (CON) We can flatten packed versions efficiently if length does not change (e.g. [[1,2],[]])
        unpack(context);

        IRubyObject tmp = null;
        int i = 0;
        for (; i < realLength; i++) {
            IRubyObject elt = eltOk(i);
            tmp = TypeConverter.checkArrayType(context.runtime, elt);
            if (!tmp.isNil()) break;
        }

        // to_ary may have shrunk this array, so only copy what is still there
        int prefix = Math.min(i, realLength);
        safeArrayCopy(context, values, begin, result.values, result.begin, prefix);
        result.realLength = prefix;

        if (tmp == null || tmp.isNil()) return false;

        Stack<Object> stack = new Stack<>();
        stack.push(this);
        stack.push(i + 1);
        IdentityHashMap<RubyArray, IRubyObject> memo; // used as an IdentityHashSet

        RubyArray ary = (RubyArray) tmp;

        if (level < 0) {
            memo = new IdentityHashMap<>(4 + 1);
            memo.put(this, NEVER);
            memo.put((RubyArray) tmp, NEVER);
        } else {
            memo = null;
        }

        i = 0;

        try {
            while (true) {
                while (i < ary.getLength()) {
                    IRubyObject elt = ary.eltOk(i++);
                    if (level >= 0 && stack.size() / 2 >= level) {
                        result.append(context, elt);
                        continue;
                    }
                    tmp = TypeConverter.checkArrayType(context, elt);
                    if (tmp.isNil()) {
                        result.append(context, elt);
                    } else { // nested array element
                        if (memo != null) {
                            if (memo.get(tmp) != null) throw argumentError(context, "tried to flatten recursive array");
                            memo.put(ary, NEVER);
                        }
                        stack.push(ary);
                        stack.push(i); // add (ary, i) pair
                        ary = (RubyArray) tmp;
                        i = 0;
                    }
                }
                if (stack.isEmpty()) break;
                if (memo != null) memo.remove(ary);

                i = (Integer) stack.pop();
                ary = (RubyArray) stack.pop();
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }

        return stack != null;
    }

    public IRubyObject flatten_bang(ThreadContext context) {
        unpack(context);
        modifyCheck(context);

        RubyArrayNative result = new RubyArrayNative(context.runtime, getType(), realLength);
        if (flatten(context, -1, result)) {
            modifyCheck(context);
            isShared = false;
            begin = 0;
            realLength = result.realLength;
            values = result.values;
            return this;
        }
        return context.nil;
    }

    public IRubyObject flatten_bang(ThreadContext context, IRubyObject arg) {
        unpack(context);
        modifyCheck(context);

        int level = toInt(context, arg);
        if (level == 0) return context.nil;

        RubyArrayNative result = new RubyArrayNative(context.runtime, getType(), realLength);
        if (flatten(context, level, result)) {
            isShared = false;
            begin = 0;
            realLength = result.realLength;
            values = result.values;
            return this;
        }
        return context.nil;
    }

    public IRubyObject flatten(ThreadContext context) {
        var result = newArray(context, realLength);
        flatten(context, -1, result);
        return result;
    }

    public IRubyObject flatten(ThreadContext context, IRubyObject arg) {
        int level = toInt(context, arg);
        if (level == 0) return makeShared();

        RubyArrayNative result = newArray(context, realLength);
        flatten(context, level, result);
        return result;
    }

    public IRubyObject count(ThreadContext context, Block block) {
        if (block.isGiven()) {
            int n = 0;
            for (int i = 0; i < realLength; i++) {
                if (block.yield(context, elt(i)).isTrue()) n++;
            }
            return asFixnum(context, n);
        } else {
            return asFixnum(context, realLength);
        }
    }

    public IRubyObject count(ThreadContext context, IRubyObject obj, Block block) {
        if (block.isGiven()) warn(context, "given block not used");

        final int kind = searchKind(context, obj);
        int n = 0;
        for (int i = 0; i < realLength; i++) {
            if (searchEqual(context, kind, elt(i), obj)) n++;
        }
        return asFixnum(context, n);
    }

    /** rb_ary_nitems
     *
     */
    public IRubyObject nitems(ThreadContext context) {
        int n = 0;

        for (int i = 0; i < realLength; i++) {
            if (!eltOk(i).isNil()) n++;
        }

        return asFixnum(context, n);
    }

    @CRuby(value = "rb_ary_plus", file = "array.c")
    public IRubyObject op_plus(ThreadContext context, IRubyObject obj) {
        RubyArray y = obj.convertToArray();
        int len = realLength + y.getLength();

        switch (len) {
            case 1:
                return new RubyArrayOneObject(context.runtime, realLength == 1 ? eltInternal(0) : y.eltInternal(0));
            case 2:
                switch (realLength) {
                    case 0:
                        return newArray(context.runtime, y.eltInternal(0), y.eltInternal(1));
                    case 1:
                        return newArray(context.runtime, eltInternal(0), y.eltInternal(0));
                    case 2:
                        return newArray(context.runtime, eltInternal(0), eltInternal(1));
                }
        }

        RubyArrayNative<?> z = Create.allocNativeArray(context, len);
        try {
            copyInto(context, z.values, 0);
            y.copyInto(context, z.values, realLength);
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }
        z.realLength = len;
        return z;
    }

    @CRuby(value = "rb_ary_times", file = "array.c")
    public IRubyObject op_times(ThreadContext context, IRubyObject times) {
        IRubyObject tmp = times.checkStringType();

        if (!tmp.isNil()) return join(context, tmp);

        long len = toLong(context, times);
        if (len == 0) return RubyArrayNative.newEmptyArray(context.runtime);
        if (len < 0) throw argumentError(context, "negative argument");
        if (Long.MAX_VALUE / len < realLength) throw argumentError(context, "argument too big");

        len *= realLength;

        RubyArrayNative<?> ary2 = Create.allocNativeArray(context, len);
        ary2.realLength = ary2.values.length;

        try {
            for (int i = 0; i < len; i += realLength) {
                copyInto(context, ary2.values, i);
            }
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }

        return ary2;
    }

    /** ary_make_hash
     *
     */
    @Override
    protected RubyHash makeHash(Ruby runtime) {
        return makeHash(RubyHashLinkedBuckets.newLBHash(runtime, Math.min(realLength, 128), false));
    }

    @Override
    protected RubyHash makeHash(RubyHash hash) {
        for (int i = 0; i < realLength; i++) {
            IRubyObject v = elt(i);
            hash.internalPutIfNoKey(v, v);
        }
        return hash;
    }

    private RubyHash makeHash(ThreadContext context, Block block) {
        return makeHash(context, RubyHashLinkedBuckets.newLBHash(context.runtime, Math.min(realLength, 128), false), block);
    }

    private RubyHash makeHash(ThreadContext context, RubyHash hash, Block block) {
        for (int i = 0; i < realLength; i++) {
            IRubyObject v = elt(i);
            IRubyObject k = block.yield(context, v);
            hash.internalPutIfNoKey(k, v);
        }
        return hash;
    }

    private void setValuesFrom(ThreadContext context, RubyHash hash) {
        try {
            hash.visitAll(context, RubyHash.SetValueVisitor, this);
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    private void clearValues(ThreadContext context, final int from, final int to) {
        try {
            Helpers.fillNil(context, values, begin + from, begin + to);
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    @CRuby(value = "rb_ary_uniq_bang", file = "array.c")
    public IRubyObject uniq_bang(ThreadContext context) {
        final RubyHash hash = makeHash(context.runtime);
        final int newLength = hash.size();
        if (realLength == newLength) return context.nil;

        modify(context); // in case array isShared
        unpack(context);

        setValuesFrom(context, hash);
        clearValues(context, newLength, realLength);
        realLength = newLength;

        return this;
    }

    public IRubyObject uniq_bang(ThreadContext context, Block block) {
        modifyCheck(context);

        if (!block.isGiven()) return uniq_bang(context);

        final RubyHash hash = makeHash(context, block);
        final int newLength = hash.size();
        if (realLength == newLength) return context.nil;

        // after evaluating the block, a new modify check is needed
        modify(context); // in case array isShared
        unpack(context);

        setValuesFrom(context, hash);
        clearValues(context, newLength, realLength);
        realLength = newLength;

        return this;
    }

    @CRuby(value = "rb_ary_uniq", file = "array.c")
    public IRubyObject uniq(ThreadContext context) {
        RubyHash hash = makeHash(context.runtime);
        final int newLength = hash.size();
        if (realLength == newLength) return makeShared();

        RubyArrayNative result = newBlankArrayInternal(context.runtime, arrayClass(context), newLength);
        result.setValuesFrom(context, hash);
        result.realLength = newLength;
        return result;
    }

    public IRubyObject uniq(ThreadContext context, Block block) {
        if (!block.isGiven()) return uniq(context);
        RubyHash hash = makeHash(context, block);
        final int newLength = hash.size();
        if (realLength == newLength) return makeShared();

        RubyArrayNative result = newBlankArrayInternal(context.runtime, arrayClass(context), newLength);
        result.setValuesFrom(context, hash);
        result.realLength = newLength;
        return result;
    }

    @CRuby(value = "rb_ary_diff", file = "array.c")
    public IRubyObject op_diff(ThreadContext context, IRubyObject other) {
        final int len = realLength;
        RubyArray<?> ary2 = other.convertToArray();

        if (len <= SMALL_ARRAY_LEN || ary2.size() <= SMALL_ARRAY_LEN) {
            return op_diffSmallArray(context, ary2);
        }

        RubyArrayNative<?> res = newBlankArrayInternal(context.runtime, len);

        int index = 0;
        RubyHash hash = ary2.makeHash(context.runtime);
        for (int i = 0; i < len; i++) {
            IRubyObject val = eltOk(i);
            if (hash.fastARef(val) == null) res.storeInternal(context, index++, val);
        }

        // if index is 1 and we made a size 2 array, repack
        if (index == 0) return newEmptyArray(context.runtime);
        if (index == 1 && len == 2) return newArray(context.runtime, res.eltInternal(0));

        assert index == res.realLength;
        if (!(res instanceof RubyArraySpecialized)) {
            Helpers.fillNil(context, res.values, index, res.values.length);
        }

        return res;
    }

    private RubyArray op_diffSmallArray(ThreadContext context, RubyArray other) {
        final int len = realLength;
        RubyArray result = RubyArray.newArray(context, len);
        for (int i = 0; i < len; i++) {
            IRubyObject elt = elt(i);
            if (!other.includesByEql(context, elt)) result.append(context, elt);
        }
        return result;
    }

    @CRuby(value = "rb_ary_difference_multi", file = "array.c")
    public IRubyObject difference(ThreadContext context, IRubyObject[] args) {
        BitSet isHash = new BitSet(args.length);
        RubyArray[] arrays = new RubyArray[args.length];
        RubyHash[] hashes = new RubyHash[args.length];

        var diff = Create.newArray(context);

        for (int i = 0; i < args.length; i++) {
            arrays[i] = args[i].convertToArray();
            isHash.set(i, (realLength > ARRAY_DEFAULT_SIZE && arrays[i].getLength() > ARRAY_DEFAULT_SIZE));
            if (isHash.get(i)) hashes[i] = arrays[i].makeHash(context.runtime);
        }

        for (int i = 0; i < realLength; i++) {
            IRubyObject elt = elt(i);
            int j;
            for (j = 0; j < args.length; j++) {
                if (isHash.get(j)) {
                    if (hashes[j].fastARef(elt) != null) break;
                } else {
                    if (arrays[j].includesByEql(context, elt)) break;
                }
            }
            if (j == args.length) diff.append(context, elt);
        }

        return diff;
    }

    public IRubyObject intersection(ThreadContext context, IRubyObject[] args) {
        RubyArray result = aryDup();

        for (IRubyObject arg: args) {
            result = (RubyArray) result.op_and(context, arg);
        }

        return result;
    }

    @CRuby(value = "rb_ary_intersect_p", file = "array.c")
    public IRubyObject intersect_p(ThreadContext context, IRubyObject other) {

        RubyArray ary2 = other.convertToArray();
        final int len = realLength;
        final int len2 = ary2.size();

        if (len == 0 || len2 == 0) return context.fals;

        if (len <= SMALL_ARRAY_LEN && len2 <= SMALL_ARRAY_LEN) {
            for (int i = 0; i < len; i++) {
                if (ary2.includesByEql(context, elt(i))) return context.tru;
            }
            return context.fals;
        }

        RubyArray shorter = this;
        RubyArray longer = ary2;

        if (len > len2) {
            longer = this;
            shorter = ary2;
        }

        RubyHash hash = shorter.makeHash(context.runtime);
        for (int i = 0; i < longer.size(); i++) {
            IRubyObject val = longer.eltOk(i);
            if (hash.fastARef(val) != null) return context.tru;
        }

        return context.fals;
    }

    @CRuby(value = "rb_ary_and", file = "array.c")
    public IRubyObject op_and(ThreadContext context, IRubyObject other) {
        RubyArray<?> ary2 = other.convertToArray();

        final int len = realLength;
        final int len2 = ary2.size();
        if (len <= SMALL_ARRAY_LEN && len2 <= SMALL_ARRAY_LEN) {
            return op_andSmallArray(context, ary2);
        }

        int maxSize = len < len2 ? len : len2;
        RubyArrayNative res;
        switch (maxSize) {
            case 0:
                return newEmptyArray(context.runtime);
            case 1:
                if (len == 0 || len2 == 0) return newEmptyArray(context.runtime);
            default:
                res = newBlankArrayInternal(context.runtime, maxSize);
                break;
        }

        int index = 0;
        RubyHash hash = ary2.makeHash(context.runtime);
        for (int i = 0; i < len; i++) {
            IRubyObject val = elt(i);
            if (hash.fastDelete(val)) res.storeInternal(context, index++, val);
        }

        // if index is 1 and we made a size 2 array, repack
        if (index == 0) return Create.newEmptyArray(context);
        if (index == 1 && maxSize == 2) return Create.newArray(context, res.eltInternal(0));

        assert index == res.size();
        if (!(res instanceof RubyArraySpecialized)) {
            Helpers.fillNil(context, res.values, index, res.values.length);
        }

        return res;
    }

    private RubyArray op_andSmallArray(ThreadContext context, RubyArray other) {
        final int len = realLength;
        RubyArray result = RubyArray.newArray(context, len);
        for (int i = 0; i < len; i++) {
            IRubyObject elt = elt(i);
            if (other.includesByEql(context, elt) && !result.includesByEql(context, elt)) {
                result.append(context, elt);
            }
        }
        return result;
    }

    @CRuby(value = "rb_ary_or", file = "array.c")
    public IRubyObject op_or(ThreadContext context, IRubyObject other) {
        RubyArray ary2 = other.convertToArray();

        int maxSize = realLength + ary2.size();
        if (maxSize <= SMALL_ARRAY_LEN) {
            return op_orSmallArray(context, ary2);
        }

        RubyHash set = ary2.makeHash(makeHash(context.runtime));
        RubyArrayNative res = newBlankArrayInternal(context.runtime, set.size());
        res.setValuesFrom(context, set);
        res.realLength = set.size();

        int index = res.realLength;

        return res;
    }

    private RubyArray op_orSmallArray(ThreadContext context, RubyArray other) {
        RubyArray result = newArray(context);
        result.unionInternal(context, this, other);
        return result;
    }

    @CRuby(value = "rb_ary_union_multi", file = "array.c")
    public IRubyObject union(ThreadContext context, IRubyObject[] args) {
        RubyArray[] arrays = new RubyArray[args.length];
        RubyArray result;

        int maxSize = realLength;
        for (int i = 0; i < args.length; i++) {
            arrays[i] = args[i].convertToArray();
            maxSize += arrays[i].getLength();
        }
        if (maxSize == 0) return Create.newEmptyArray(context);

        if (maxSize <= ARRAY_DEFAULT_SIZE) {
            result = Create.newArray(context);

            result.unionInternal(context, this);
            result.unionInternal(context, arrays);

            return result;
        }

        RubyHash set = makeHash(context.runtime);

        for (int i = 0; i < arrays.length; i++) {
            for (int j = 0; j < arrays[i].getLength(); j++) {
                set.fastASet(arrays[i].elt(j), NEVER);
            }
        }

        result = set.keys();
        return result;
    }

    @CRuby(value = "rb_ary_union", file = "array.c")
    @Override
    protected void unionInternal(ThreadContext context, RubyArray... args) {
        for (int i = 0; i < args.length; i++) {
            for (int j = 0; j < args[i].getLength(); j++) {
                IRubyObject elt = args[i].elt(j);
                if (includesByEql(context, elt)) continue;
                append(context, elt);
            }
        }
    }

    @CRuby(value = "rb_ary_sort", file = "array.c")
    public RubyArray sort(ThreadContext context, Block block) {
        RubyArray ary = aryDup();
        ary.sort_bang(context, block);
        return ary;
    }

    @CRuby(value = "rb_ary_sort_bang", file = "array.c")
    public IRubyObject sort_bang(ThreadContext context, Block block) {
        modify(context);
        if (realLength > 1) {
            return block.isGiven() ? sortInternal(context, block) : sortInternal(context, true);
        }
        return this;
    }

    protected IRubyObject sortInternal(final ThreadContext context, final boolean honorOverride) {
        try {
            Arrays.sort(values, begin, begin + realLength, new DefaultComparator(context, honorOverride) {
                protected int compareGeneric(IRubyObject o1, IRubyObject o2) {
                    int result = super.compareGeneric(o1, o2);
                    modifyCheck(context);
                    return result;
                }
            });
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
        return this;
    }

    // @Deprecated(since = "9.2.0.0")
    protected static int compareFixnums(RubyFixnum o1, RubyFixnum o2) {
        return DefaultComparator.compareInteger(o1, o2);
    }

    // @Deprecated(since = "9.2.0.0")
    protected static int compareOthers(ThreadContext context, IRubyObject o1, IRubyObject o2) {
        return DefaultComparator.compareGeneric(context, o1, o2);
    }

    static class BlockComparator implements Comparator<IRubyObject> {

        final ThreadContext context;

        protected final Block block;
        protected final IRubyObject self;

        private final CallSite gt;
        private final CallSite lt;

        BlockComparator(ThreadContext context, Block block, CallSite gt, CallSite lt) {
            this(context, block, null, gt, lt);
        }

        BlockComparator(ThreadContext context, Block block, IRubyObject self, CallSite gt, CallSite lt) {
            this.context = context == null ? self.getRuntime().getCurrentContext() : context;
            this.block = block; this.self = self;
            this.gt = gt; this.lt = lt;
        }

        public int compare(IRubyObject obj1, IRubyObject obj2) {
            return RubyComparable.cmpint(context, gt, lt, yieldBlock(obj1, obj2), obj1, obj2);
        }

        protected final IRubyObject yieldBlock(IRubyObject obj1, IRubyObject obj2) {
            return block.yieldArray(context, Create.newArray(context, obj1, obj2), self);
        }

        protected final ThreadContext context() {
            return context;
        }

    }

    protected IRubyObject sortInternal(final ThreadContext context, final Block block) {
        // block code can modify, so we need to iterate
        unpack(context);
        IRubyObject[] newValues = IRubyObject.array(realLength);
        int length = realLength;

        copyInto(context, newValues, 0);
        CallSite gt = sites(context).op_gt_sort;
        CallSite lt = sites(context).op_lt_sort;
        Arrays.sort(newValues, 0, length, new BlockComparator(context, block, gt, lt) {
            @Override
            public int compare(IRubyObject obj1, IRubyObject obj2) {
                int result = super.compare(obj1, obj2);
                modifyCheck(context);
                return result;
            }
        });

        values = newValues;
        begin = 0;
        realLength = length;
        return this;
    }

    @CRuby(value = "rb_ary_sort_by_bang", file = "array.c")
    public IRubyObject sort_by_bang(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "sort_by!", RubyArray::size);

        modifyCheck(context);

        RubyArray sorted = sites(context).sort_by.call(context, this, this, block).convertToArray();

        replace(sorted);

        return this;
    }

    @CRuby(value = "rb_ary_take", file = "array.c")
    public IRubyObject take(ThreadContext context, IRubyObject n) {
        long len = toLong(context, n);
        if (len < 0) throw argumentError(context, "attempt to take negative size");

        return subseq(0, len);
    }

    @CRuby(value = "rb_ary_take_while", file = "array.c")
    public IRubyObject take_while(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorize(context.runtime, this, "take_while");

        int i = 0;
        for (; i < realLength; i++) {
            if (!block.yield(context, eltOk(i)).isTrue()) break;
        }
        return subseq(0, i);
    }

    @CRuby(value = "rb_ary_take", file = "array.c")
    public IRubyObject drop(ThreadContext context, IRubyObject n) {
        long pos = toLong(context, n);
        if (pos < 0) throw argumentError(context, "attempt to drop negative size");

        IRubyObject result = subseq(pos, realLength);
        return result.isNil() ? Create.newEmptyArray(context) : result;
    }

    @CRuby(value = "rb_ary_take_while", file = "array.c")
    public IRubyObject drop_while(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorize(context.runtime, this, "drop_while");

        int i = 0;
        for (; i < realLength; i++) {
            if (!block.yield(context, eltOk(i)).isTrue()) break;
        }
        IRubyObject result = subseq(i, realLength);
        return result.isNil() ? Create.newEmptyArray(context) : result;
    }

    @CRuby(value = "rb_ary_cycle", file = "array.c")
    public IRubyObject cycle(ThreadContext context, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "cycle", RubyArrayNative::cycleSize);
        return cycleCommon(context, -1, block);
    }

    @CRuby(value = "rb_ary_cycle", file = "array.c")
    public IRubyObject cycle(ThreadContext context, IRubyObject arg, Block block) {
        if (arg.isNil()) return cycle(context, block);
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "cycle", new IRubyObject[] {arg}, RubyArrayNative::cycleSize);

        long times = toLong(context, arg);
        return times <= 0 ?
                context.nil :
                cycleCommon(context, times, block);
    }

    private IRubyObject cycleCommon(ThreadContext context, long n, Block block) {
        while (realLength > 0 && (n < 0 || 0 < n--)) {
            for (int i = 0; i < realLength; i++) {
                block.yield(context, eltOk(i));
            }
        }
        return context.nil;
    }

    /**
     * A cycle size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject cycleSize(ThreadContext context, RubyArrayNative self, IRubyObject[] args) {
        if (self.realLength == 0) return asFixnum(context, 0);

        IRubyObject n = args != null && args.length > 0 ? args[0] : context.nil;

        if (n == null || n.isNil()) return asFloat(context, RubyFloat.INFINITY);

        long multiple = toLong(context, n);
        if (multiple <= 0) return asFixnum(context, 0);

        RubyFixnum length = self.length(context);
        return sites(context).op_times.call(context, length, length, asFixnum(context, multiple));
    }


    @CRuby(value = "rb_ary_product", file = "array.c")
    public IRubyObject product(ThreadContext context, IRubyObject[] args) {
        return product(context, args, Block.NULL_BLOCK);
    }

    public IRubyObject product(ThreadContext context, IRubyObject[] args, Block block) {
        boolean useBlock = block.isGiven();

        int n = args.length + 1;
        RubyArray arrays[] = new RubyArray[n];
        int counters[] = new int[n];

        arrays[0] = this;
        var array = arrayClass(context);
        JavaSites.CheckedSites to_ary_checked = sites(context).to_ary_checked;
        for (int i = 1; i < n; i++) arrays[i] = (RubyArray) TypeConverter.convertToType(context, args[i - 1], array, to_ary_checked);

        int resultLen = 1;
        for (int i = 0; i < n; i++) {
            int k = arrays[i].getLength();
            int l = resultLen;
            if (k == 0) return useBlock ? this : Create.newEmptyArray(context);
            resultLen *= k;
            if (resultLen < k || resultLen < l || resultLen / k != l) {
                if (!block.isGiven()) throw rangeError(context, "too big to product");
            }
        }

        RubyArrayNative result = useBlock ? null : newBlankArrayInternal(context.runtime, resultLen);

        for (int i = 0; i < resultLen; i++) {
            RubyArrayNative sub = newBlankArrayInternal(context.runtime, n);
            for (int j = 0; j < n; j++) sub.eltInternalSet(j, arrays[j].entry(counters[j]));
            sub.realLength = n;

            if (useBlock) {
                block.yieldSpecific(context, sub);
            } else {
                result.eltInternalSet(i, sub);
            }
            int m = n - 1;
            counters[m]++;

            while (m > 0 && counters[m] == arrays[m].getLength()) {
                counters[m] = 0;
                m--;
                counters[m]++;
            }
        }

        if (useBlock) return this;
        result.realLength = resultLen;
        return result;
    }

    @CRuby(value = "rb_ary_combination", file = "array.c")
    public IRubyObject combination(ThreadContext context, IRubyObject num, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "combination", new IRubyObject[]{num}, RubyArrayNative::combinationSize);

        int n = toInt(context, num);

        if (n == 0) {
            block.yield(context, Create.newEmptyArray(context));
        } else if (n == 1) {
            for (int i = 0; i < realLength; i++) {
                block.yield(context, Create.newArray(context, eltOk(i)));
            }
        } else if (n >= 0 && realLength >= n) {
            int stack[] = new int[n + 1];
            RubyArray values = makeShared();

            combinate(context, size(), n, stack, values, block);
        }

        return this;
    }

    private static void combinate(ThreadContext context, int len, int n, int[] stack, RubyArray values, Block block) {
        int lev = 0;

        Arrays.fill(stack, 1, 1 + n, 0);
        stack[0] = -1;
        for (;;) {
            for (lev++; lev < n; lev++) {
                stack[lev+1] = stack[lev]+1;
            }
            // TODO: MRI has a weird reentrancy check that depends on having a null class in values
            yieldValues(context, n, stack, 1, values, block);
            do {
                if (lev == 0) return;
                stack[lev--]++;
            } while (stack[lev+1]+n == len+lev+1);
        }
    }

    private static void rcombinate(ThreadContext context, int n, int r, int[] p, RubyArray values, Block block) {
        int i = 0, index = 0;

        p[index] = i;
        for (;;) {
            if (++index < r-1) {
                p[index] = i;
                continue;
            }
            for (; i < n; ++i) {
                p[index] = i;
                // TODO: MRI has a weird reentrancy check that depends on having a null class in values
                yieldValues(context, r, p, 0, values, block);
            }
            do {
                if (index <= 0) return;
            } while ((i = ++p[--index]) >= n);
        }
    }

    // like enum_each_slice_size() in CRuby: the number of slices of the current length
    private static IRubyObject eachSliceSize(ThreadContext context, RubyArray self, IRubyObject[] args) {
        long sliceSize = toLong(context, args[0]);
        if (sliceSize <= 0) throw argumentError(context, "invalid slice size");
        return asFixnum(context, (self.getLength() + sliceSize - 1) / sliceSize);
    }

    /**
     * A combination size method suitable for method reference implementation of SizeFn{@link #size(ThreadContext, RubyArray, IRubyObject[])}.
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject combinationSize(ThreadContext context, RubyArray self, IRubyObject[] args) {
        long n = self.getLength();
        long k = toLong(context, args[0]);

        return binomialCoefficient(context, k, n);
    }

    private static IRubyObject binomialCoefficient(ThreadContext context, long comb, long size) {
        if (comb > size - comb) comb = size - comb;
        if (comb < 0) return asFixnum(context, 0);

        IRubyObject r = descendingFactorial(context, size, comb);
        IRubyObject v = descendingFactorial(context, comb, comb);
        return sites(context).op_quo.call(context, r, r, v);
    }

    public IRubyObject repeatedCombination(ThreadContext context, IRubyObject num, Block block) {
        if (!block.isGiven()) return enumeratorizeWithSize(context, this, "repeated_combination", new IRubyObject[] { num }, RubyArrayNative::repeatedCombinationSize);

        int n = toInt(context, num);

        if (n < 0) {
            // yield nothing
        } else if (n == 0) {
            block.yield(context, Create.newEmptyArray(context));
        } else if (n == 1) {
            for (int i = 0; i < realLength; i++) {
                block.yield(context, Create.newArray(context, eltOk(i)));
            }
        } else {
            int[] p = new int[n];
            RubyArray values = makeShared();
            rcombinate(context, realLength, n, p, values, block);
        }

        return this;
    }

    /**
     * A repeated combination size method suitable for method reference implementation of SizeFn{@link #size(ThreadContext, RubyArray, IRubyObject[])}.
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject repeatedCombinationSize(ThreadContext context, RubyArray self, IRubyObject[] args) {
        long n = self.getLength();
        long k = toLong(context, args[0]);

        return k == 0 ? asFixnum(context, 1) : binomialCoefficient(context, k, n + k - 1);
    }

    private static void permute(ThreadContext context, int n, int r, int[] p, boolean[] used, RubyArray values, Block block) {
        int i = 0, index = 0;
        for (;;) {
            int unused = memchr(used, i, false, n - i);
            if (unused == -1) {
                if (index == 0) break;
                i = p[--index];
                used[i++] = false;
            } else {
                i = unused;
                p[index] = i;
                used[i] = true;
                index++;
                if (index < r - 1) {
                    p[index] = i = 0;
                    continue;
                }
                for (i = 0; i < n; i++) {
                    if (used[i]) continue;
                    p[index] = i;
                    // TODO: MRI has a weird reentrancy check that depends on having a null class in values
                    yieldValues(context, r, p, 0, values, block);
                }
            }
        }
    }

    private static void yieldValues(ThreadContext context, int r, int[] p, int pStart, RubyArray values, Block block) {
        RubyArrayNative result = newBlankArrayInternal(context.runtime, r);
        for (int j = 0; j < r; j++) {
            result.eltInternalSet(j, values.eltInternal(p[j + pStart]));
        }
        result.realLength = r;

        block.yield(context, result);
    }

    private static void rpermute(ThreadContext context, int n, int r, int[] p, RubyArray values, Block block) {
        int index = 0;

        p[index] = 0;
        for (;;) {
            if (++index < r-1) {
                p[index] = 0;
                continue;
            }
            for (int i = 0; i < n; ++i) {
                p[index] = i;
                // TODO: MRI has a weird reentrancy check that depends on having a null class in values
                yieldValues(context, r, p, 0, values, block);
            }
            do {
                if (index <= 0) return;
            } while ((++p[--index]) >= n);
        }
    }

    @CRuby(value = "rb_ary_permutation", file = "array.c")
    public IRubyObject permutation(ThreadContext context, IRubyObject num, Block block) {
        return block.isGiven() ?
                permutationCommon(context, toInt(context, num), false, block) :
                enumeratorizeWithSize(context, this, "permutation", new IRubyObject[] { num }, RubyArrayNative::permutationSize);
    }

    public IRubyObject permutation(ThreadContext context, Block block) {
        return block.isGiven() ? permutationCommon(context, realLength, false, block) : enumeratorizeWithSize(context, this, "permutation", RubyArrayNative::permutationSize);
    }

    public IRubyObject repeated_permutation(ThreadContext context, IRubyObject num, Block block) {
        return block.isGiven() ?
                permutationCommon(context, toInt(context, num), true, block) :
                enumeratorizeWithSize(context, this, "repeated_permutation", new IRubyObject[]{num}, RubyArrayNative::repeatedPermutationSize);
    }

    /**
     * A repeated permutation size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject repeatedPermutationSize(ThreadContext context, RubyArray self, IRubyObject[] args) {
        RubyFixnum n = self.length(context);
        long k = toLong(context, args[0]);

        if (k < 0) return asFixnum(context, 0);

        RubyFixnum v = asFixnum(context, k);
        return sites(context).op_exp.call(context, n, n, v);
    }

    private IRubyObject permutationCommon(ThreadContext context, int r, boolean repeat, Block block) {
        if (r == 0) {
            block.yield(context, Create.newEmptyArray(context));
        } else if (r == 1) {
            for (int i = 0; i < realLength; i++) {
                block.yield(context, Create.newArray(context, eltOk(i)));
            }
        } else if (r >= 0) {
            unpack(context);
            int n = realLength;
            if (repeat) {
                rpermute(context, n, r,
                        new int[r],
                        makeShared(context, begin, n, metaClass), block);
            } else {
                permute(context, n, r,
                        new int[r],
                        new boolean[n],
                        makeShared(context, begin, n, metaClass),
                        block);
            }
        }
        return this;
    }

    /**
     * A permutation size method suitable for lambda method reference implementation of {@link SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])}
     *
     * @see SizeFn#size(ThreadContext, IRubyObject, IRubyObject[])
     */
    private static IRubyObject permutationSize(ThreadContext context, RubyArray self, IRubyObject[] args) {
        long n = self.getLength();
        long k;

        if (args != null && args.length > 0) {
            k = toLong(context, args[0]);
        } else {
            k = n;
        }

        return descendingFactorial(context, n, k);
    }

    private static IRubyObject descendingFactorial(ThreadContext context, long from, long howMany) {
        IRubyObject cnt = asFixnum(context, howMany >= 0 ?  1 : 0);
        CallSite op_times = sites(context).op_times;
        while (howMany-- > 0) {
            cnt = op_times.call(context, cnt, cnt, asFixnum(context, from--));
        }
        return cnt;
    }

    public IRubyObject shuffle_bang(ThreadContext context) {
        return shuffleBang(context, context.runtime.getRandomClass());
    }

    public IRubyObject shuffle_bang(ThreadContext context, IRubyObject opts) {
        IRubyObject hash = TypeConverter.checkHashType(context.runtime, opts);
        if (hash.isNil()) throw argumentError(context, 1, 0, 0);

        IRubyObject ret = ArgsUtil.extractKeywordArg(context, (RubyHash) hash, "random");
        return ret == null ? shuffle(context) : shuffleBang(context, ret);
    }

    private IRubyObject shuffleBang(ThreadContext context, IRubyObject randgen) {
        modify(context);

        int i = realLength;
        int len = i;
        try {
            while (i > 0) {
                int r = (int) randUpto(context, randgen, i);
                if (len != realLength) { // || ptr != RARRAY_CONST_PTR(ary)
                    throw runtimeError(context, "modified during shuffle");
                }
                T tmp = eltOk(--i);
                eltSetOk(i, eltOk(r));
                eltSetOk(r, tmp);
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }

        return this;
    }


    public IRubyObject shuffle(ThreadContext context) {
        RubyArray ary = aryDup();
        ary.shuffle_bang(context);
        return ary;
    }

    public IRubyObject shuffle(ThreadContext context, IRubyObject opts) {
        RubyArray ary = aryDup();
        ary.shuffle_bang(context, opts);
        return ary;
    }

    private static final int SORTED_THRESHOLD = 10;

    public IRubyObject sample(ThreadContext context) {
        return sampleCommon(context, randomClass(context));
    }

    public IRubyObject sample(ThreadContext context, IRubyObject sampleOrOpts) {
        IRubyObject hash = TypeConverter.checkHashType(context.runtime, sampleOrOpts);
        if (hash.isNil()) return sampleCommon(context, sampleOrOpts, randomClass(context));

        IRubyObject ret = ArgsUtil.extractKeywordArg(context, (RubyHash) hash, "random");

        return sampleCommon(context, ret != null ? ret : randomClass(context));
    }

    public IRubyObject sample(ThreadContext context, IRubyObject sample, IRubyObject opts) {
        IRubyObject hash = TypeConverter.checkHashType(context.runtime, opts);
        if (hash.isNil()) throw argumentError(context, 2, 0, 1);

        IRubyObject ret = ArgsUtil.extractKeywordArg(context, (RubyHash) hash, "random");
        return sampleCommon(context, sample, ret != null ? ret : randomClass(context));
    }

    /**
     * Common sample logic when no sample size was specified.
     */
    private IRubyObject sampleCommon(ThreadContext context, IRubyObject randgen) {
        if (realLength == 0) return context.nil;

        if (realLength == 1) return eltOk(0);

        long rand = randUpto(context, randgen, realLength);

        if (rand < 0 || realLength <= rand) {
            return context.nil;
        }

        return eltOk(rand);
    }

    /**
     * Common sample logic when a sample size was specified.
     */
    private IRubyObject sampleCommon(ThreadContext context, IRubyObject sample, IRubyObject randgen) {
        int len = realLength;
        int n = toInt(context, sample);

        try {
            if (n < 0) throw argumentError(context, "negative sample number");
            if (n > len) n = len;

            long[] rnds = new long[SORTED_THRESHOLD];
            if (n <= SORTED_THRESHOLD) {
                for (int i = 0; i < n; ++i) {
                    rnds[i] = randUpto(context, randgen, len - i);
                }
            }

            int i, j, k;
            k = len;
            len = realLength;
            if (len < k && n <= SORTED_THRESHOLD) {
                for (i = 0; i < n; ++i) {
                    if (rnds[i] >= len) return Create.newEmptyArray(context);
                }
            }

            if (n > len) n = len;

            switch (n) {
            case 0:
                return Create.newEmptyArray(context);
            case 1:
                return realLength <= 0 ? Create.newEmptyArray(context) : Create.newArray(context, eltOk((int) rnds[0]));
            case 2:
                i = (int) rnds[0];
                j = (int) rnds[1];

                if (j >= i) j++;

                return Create.newArray(context, eltOk(i), eltOk(j));
            case 3:
                i = (int) rnds[0];
                j = (int) rnds[1];
                k = (int) rnds[2];

                int l = j, g = i;

                if (j >= i) {
                    l = i;
                    g = ++j;
                }

                if (k >= l && (++k >= g)) ++k;

                return Create.newArray(context, eltOk(i), eltOk(j), eltOk(k));
            }

            if (n > len) n = len;
            if (n <= SORTED_THRESHOLD) {
                int idx[] = new int[SORTED_THRESHOLD];
                int sorted[] = new int[SORTED_THRESHOLD];
                sorted[0] = idx[0] = (int) rnds[0];
                for (i = 1; i < n; i++) {
                    k = (int) rnds[i];
                    for (j = 0; j < i; j++) {
                        if (k < sorted[j]) break;
                        k++;
                    }
                    System.arraycopy(sorted, j, sorted, j + 1, i - j);
                    sorted[j] = idx[i] = k;
                }
                IRubyObject[] result = IRubyObject.array(n);
                for (i = 0; i < n; i++) {
                    result[i] = eltOk(idx[i]);
                }
                return RubyArrayNative.newArrayMayCopy(context.runtime, result);
            } else {
                IRubyObject[] result = IRubyObject.array(len);
                System.arraycopy(values, begin, result, 0, len);
                for (i = 0; i < n; i++) {
                    j = (int) RubyRandom.randomLongLimited(context, randgen, len - i - 1) + i;
                    IRubyObject tmp = result[j];
                    result[j] = result[i];
                    result[i] = tmp;
                }
                RubyArrayNative<?> ary = newArrayNoCopy(context.runtime, result);
                ary.realLength = n;
                return ary;
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    private static long randUpto(ThreadContext context, IRubyObject randgen, int max) {
        return RubyRandom.randomLongLimited(context, randgen, max - 1);
    }

    private static void aryReverse(IRubyObject[] _p1, int p1, IRubyObject[] _p2, int p2) {
        while(p1 < p2) {
            IRubyObject tmp = _p1[p1];
            _p1[p1++] = _p2[p2];
            _p2[p2--] = tmp;
        }
    }

    protected IRubyObject internalRotateBang(ThreadContext context, int cnt) {
        modify(context);

        try {
            if(cnt != 0) {
                IRubyObject[] ptr = values;
                int len = realLength;

                if(len > 0 && (cnt = rotateCount(cnt, len)) > 0) {
                    --len;
                    if(cnt < len) aryReverse(ptr, begin + cnt, ptr, begin + len);
                    if(--cnt > 0) aryReverse(ptr, begin, ptr, begin + cnt);
                    if(len > 0)   aryReverse(ptr, begin, ptr, begin + len);
                    return this;
                }
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }

        return context.nil;
    }

    private static int rotateCount(int cnt, int len) {
        return (cnt < 0) ? (len - (~cnt % len) - 1) : (cnt % len);
    }

    protected IRubyObject internalRotate(ThreadContext context, int cnt) {
        int len = realLength;
        RubyArrayNative rotated = aryDup();
        rotated.modify(context);

        try {
            if(len > 0) {
                cnt = rotateCount(cnt, len);
                IRubyObject[] ptr = this.values;
                IRubyObject[] ptr2 = rotated.values;
                len -= cnt;
                System.arraycopy(ptr, begin + cnt, ptr2, 0, len);
                System.arraycopy(ptr, begin, ptr2, len, cnt);
            }
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }

        return rotated;
    }

    public IRubyObject rotate_bang(ThreadContext context) {
        internalRotateBang(context, 1);
        return this;
    }

    public IRubyObject rotate_bang(ThreadContext context, IRubyObject cnt) {
        internalRotateBang(context, toInt(context, cnt));
        return this;
    }

    public IRubyObject rotate(ThreadContext context) {
        return internalRotate(context, 1);
    }

    public IRubyObject rotate(ThreadContext context, IRubyObject cnt) {
        return internalRotate(context, toInt(context, cnt));
    }

    public IRubyObject all_p(ThreadContext context, Block block) {
        return all_pCommon(context, null, block);
    }

    public IRubyObject all_p(ThreadContext context, IRubyObject arg, Block block) {
        return all_pCommon(context, arg, block);
    }

    public IRubyObject all_pCommon(ThreadContext context, IRubyObject arg, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.all_pCommon(context, self_each, this, arg, block);
        boolean patternGiven = arg != null;

        if (block.isGiven() && patternGiven) warn(context, "given block not used");
        if (!block.isGiven() || patternGiven) return all_pBlockless(context, arg);

        for (int i = 0; i < realLength; i++) {
            if (!block.yield(context, eltOk(i)).isTrue()) return context.fals;
        }

        return context.tru;
    }

    private IRubyObject all_pBlockless(ThreadContext context, IRubyObject pattern) {
        if (pattern == null) {
            for (int i = 0; i < realLength; i++) {
                if (!eltOk(i).isTrue()) return context.fals;
            }
        } else {
            for (int i = 0; i < realLength; i++) {
                if (!(pattern.callMethod(context, "===", eltOk(i)).isTrue())) return context.fals;
            }
        }

        return context.tru;
    }

    public IRubyObject any_p(ThreadContext context, Block block) {
        return any_pCommon(context, null, block);
    }

    public IRubyObject any_p(ThreadContext context, IRubyObject arg, Block block) {
        return any_pCommon(context, arg, block);
    }

    public IRubyObject any_pCommon(ThreadContext context, IRubyObject arg, Block block) {
        if (isEmpty()) return context.fals;
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.any_pCommon(context, self_each, this, arg, block);
        boolean patternGiven = arg != null;

        if (block.isGiven() && patternGiven) warn(context, "given block not used");

        if (!block.isGiven() || patternGiven) return any_pBlockless(context, arg);

        for (int i = 0; i < realLength; i++) {
            if (block.yield(context, eltOk(i)).isTrue()) return context.tru;
        }

        return context.fals;
    }

    private IRubyObject any_pBlockless(ThreadContext context, IRubyObject pattern) {
        if (pattern == null) {
            for (int i = 0; i < realLength; i++) {
                if (eltOk(i).isTrue()) return context.tru;
            }
        } else {
            for (int i = 0; i < realLength; i++) {
                if (pattern.callMethod(context, "===", eltOk(i)).isTrue()) return context.tru;
            }
        }

        return context.fals;
    }

    public IRubyObject none_p(ThreadContext context, Block block) {
        return none_pCommon(context, null, block);
    }

    public IRubyObject none_p(ThreadContext context, IRubyObject arg, Block block) {
        return none_pCommon(context, arg, block);
    }

    public IRubyObject none_pCommon(ThreadContext context, IRubyObject arg, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.none_pCommon(context, self_each, this, arg, block);
        boolean patternGiven = arg != null;

        if (block.isGiven() && patternGiven) warn(context, "given block not used");
        if (!block.isGiven() || patternGiven) return none_pBlockless(context, arg);

        for (int i = 0; i < realLength; i++) {
            if (block.yield(context, eltOk(i)).isTrue()) return context.fals;
        }

        return context.tru;
    }

    private IRubyObject none_pBlockless(ThreadContext context, IRubyObject pattern) {
        if (pattern == null) {
            for (int i = 0; i < realLength; i++) {
                if (eltOk(i).isTrue()) return context.fals;
            }
        } else {
            for (int i = 0; i < realLength; i++) {
                if (pattern.callMethod(context, "===", eltOk(i)).isTrue()) return context.fals;
            }
        }

        return context.tru;
    }

    public IRubyObject one_p(ThreadContext context, Block block) {
        return one_pCommon(context, null, block);
    }

    public IRubyObject one_p(ThreadContext context, IRubyObject arg, Block block) {
        return one_pCommon(context, arg, block);
    }

    public IRubyObject one_pCommon(ThreadContext context, IRubyObject arg, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.one_pCommon(context, self_each, this, arg, block);
        boolean patternGiven = arg != null;

        if (block.isGiven() && patternGiven) warn(context, "given block not used");
        if (!block.isGiven() || patternGiven) return one_pBlockless(context, arg);

        boolean found = false;
        for (int i = 0; i < realLength; i++) {
            if (block.yield(context, eltOk(i)).isTrue()) {
                if (found) return context.fals;
                found = true;
            }
        }

        return found ? context.tru : context.fals;
    }

    private IRubyObject one_pBlockless(ThreadContext context, IRubyObject pattern) {
        boolean found = false;

        if (pattern == null) {
            for (int i = 0; i < realLength; i++) {
                if (eltOk(i).isTrue()) {
                    if (found) return context.fals;
                    found = true;
                }
            }
        } else {
            for (int i = 0; i < realLength; i++) {
                if (pattern.callMethod(context, "===", eltOk(i)).isTrue()) {
                    if (found) return context.fals;
                    found = true;
                }
            }
        }

        return found ? context.tru : context.fals;
    }

    public IRubyObject sum(final ThreadContext context, final Block block) {
        RubyFixnum zero = asFixnum(context, 0);
        CachingCallSite self_each = sites(context).self_each;

        return !self_each.isBuiltin(this) ?
                RubyEnumerable.sumCommon(context, self_each, this, zero, block) :
                sumCommon(context, zero, block);
    }

    public IRubyObject sum(final ThreadContext context, IRubyObject init, final Block block) {
        CachingCallSite self_each = sites(context).self_each;
        return !self_each.isBuiltin(this) ?
                RubyEnumerable.sumCommon(context, self_each, this, init, block) :
                sumCommon(context, init, block);
    }

    public IRubyObject sumCommon(final ThreadContext context, IRubyObject init, final Block block) {
        IRubyObject result = init;

        /*
         * This state machine is simple: it assumes all elements are the same type,
         * and transitions to a later state when that assumption fails.
         *
         * The order of states is:
         *
         * - is_fixnum =&gt; { is_bignum | is_rational | is_float | other }
         * - is_bignum =&gt; { is_rational | is_float | other }
         * - is_rational =&gt; { is_float | other }
         * - is_float =&gt; { other }
         * - other [terminal]
         */
        boolean is_fixnum=false, is_bignum=false, is_rational=false, is_float=false;

        if (result instanceof RubyFixnum) {
            is_fixnum = true;
        } else if (result instanceof RubyBignum) {
            is_bignum = true;
        } else if (result instanceof RubyRational) {
            is_rational = true;
        } else if (result instanceof RubyFloat) {
            is_float = true;
        }

        int i = 0;
        IRubyObject value = null;

        if (is_fixnum) {
            long sum = ((RubyFixnum) result).getValue();
fixnum_loop:
            for (; i < realLength; value=null, i++) {
                if (value == null) {
                    value = eltOk(i);
                    if (block.isGiven()) {
                        value = block.yield(context, value);
                    }
                }

                if (value instanceof RubyFixnum) {
                    /* should not overflow long type */
                    try {
                        sum = Math.addExact(sum, ((RubyFixnum) value).getValue());
                    } catch (ArithmeticException ae) {
                        is_bignum = true;
                        break fixnum_loop;
                    }
                } else if (value instanceof RubyBignum) {
                    is_bignum = true;
                    break fixnum_loop;
                } else if (value instanceof RubyRational) {
                    is_rational = true;
                    break fixnum_loop;
                } else {
                    is_float = value instanceof RubyFloat;
                    break fixnum_loop;
                }
            }

            if (is_bignum) {
                result = RubyBignum.newBignum(context.runtime, sum);
            } else if (is_rational) {
                result = RubyRational.newRational(context.runtime, sum, 1);
            } else if (is_float) {
                result = asFloat(context, (double) sum);
            } else {
                result = asFixnum(context, sum);
            }
        }
        if (is_bignum) {
            BigInteger sum = ((RubyBignum) result).value;
bignum_loop:
            for (; i < realLength; value=null, i++) {
                if (value == null) {
                    value = eltOk(i);
                    if (block.isGiven()) {
                        value = block.yield(context, value);
                    }
                }

                if (value instanceof RubyFixnum) {
                    final long val = ((RubyFixnum) value).getValue();
                    sum = sum.add(BigInteger.valueOf(val));
                } else if (value instanceof RubyBignum) {
                    sum = sum.add(((RubyBignum) value).value);
                } else if (value instanceof RubyRational) {
                    is_rational = true;
                    break bignum_loop;
                } else {
                    is_float = value instanceof RubyFloat;
                    break bignum_loop;
                }
            }

            if (is_rational) {
                result = RubyRational.newInstance(context, RubyBignum.newBignum(context.runtime, sum));
            } else if (is_float) {
                result = asFloat(context, sum.doubleValue());
            } else {
                result = RubyBignum.newBignum(context.runtime, sum);
            }
        }
        if (is_rational) {
rational_loop:
            for (; i < realLength; value=null, i++) {
                if (value == null) {
                    value = eltOk(i);
                    if (block.isGiven()) {
                        value = block.yield(context, value);
                    }
                }

                if (value instanceof RubyFixnum || value instanceof RubyBignum || value instanceof RubyRational) {
                    if (result instanceof RubyInteger) {
                        result = ((RubyInteger) result).op_plus(context, value);
                    } else if (result instanceof RubyRational) {
                        result = ((RubyRational) result).op_plus(context, value);
                    } else {
                        throw typeError(context, "BUG: unexpected type in rational part of Array#sum");
                    }
                } else if (value instanceof RubyFloat) {
                    result = asFloat(context, ((RubyRational) result).asDouble(context));
                    is_float = true;
                    break rational_loop;
                } else {
                    break rational_loop;
                }
            }
        }
        if (is_float) {
            /*
             * Kahan-Babuska balancing compensated summation algorithm
             * See http://link.springer.com/article/10.1007/s00607-005-0139-x
             */
            double f = ((RubyFloat) result).value;
            double c = 0.0;
            double x, t;
float_loop:
            for (; i < realLength; value=null, i++) {
                if (value == null) {
                    value = eltOk(i);
                    if (block.isGiven()) {
                        value = block.yield(context, value);
                    }
                }

                if (!(value instanceof RubyFloat || value instanceof RubyFixnum || value instanceof RubyBignum || value instanceof RubyRational)) {
                    break float_loop;
                }

                x = ((RubyNumeric) value).asDouble(context);

                if (Double.isNaN(f)) continue;
                if (Double.isNaN(x)) {
                    f = x;
                    continue;
                }
                if (Double.isInfinite(x)) {
                    if (Double.isInfinite(f) && Math.signum(x) != Math.signum(f))
                        f = Double.NaN;
                    else
                        f = x;
                    continue;
                }
                if (Double.isInfinite(f)) continue;

                t = f + x;
                if (Math.abs(f) >= Math.abs(x)) {
                    c += ((f - t) + x);
                } else {
                    c += ((x - t) + f);
                }
                f = t;
            }
            f += c;

            result = asFloat(context, f);
        }
//object_loop:
        for (; i < realLength; value=null, i++) {
            if (value == null) {
                value = eltOk(i);
                if (block.isGiven()) {
                    value = block.yield(context, value);
                }
            }

            result = result.callMethod(context, "+", value);
        }

        return result;
    }

    public IRubyObject find(ThreadContext context, IRubyObject ifnone, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.detectCommon(context, self_each, this, block);

        return detectCommon(context, ifnone, block);
    }

    public IRubyObject find_index(ThreadContext context, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.find_indexCommon(context, self_each, this, block, Signature.OPTIONAL);

        for (int i = 0; i < realLength; i++) {
            if (block.yield(context, eltOk(i)).isTrue()) return asFixnum(context, i);
        }

        return context.nil;
    }

    public IRubyObject find_index(ThreadContext context, IRubyObject cond) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.find_indexCommon(context, self_each, this, cond);

        for (int i = 0; i < realLength; i++) {
            if (eltOk(i).equals(cond)) return asFixnum(context, i);
        }

        return context.nil;
    }

    public IRubyObject detectCommon(ThreadContext context, IRubyObject ifnone, Block block) {
        for (int i = 0; i < realLength; i++) {
            IRubyObject value = eltOk(i);

            if (block.yield(context, value).isTrue()) return value;
        }

        return ifnone != null && !ifnone.isNil() ? sites(context).call.call(context, ifnone, ifnone) : context.nil;
    }

    /**
     * Construct the most efficient array shape for the given size. This should only be used when you
     * intend to populate all elements, since the packed arrays will be born with a nonzero size and
     * would have to be unpacked to partially populate.
     *
     * We nil-fill all cases, to ensure nulls will never leak out if there's an unpopulated element
     * or an index accessed before assignment.
     *
     * @param context the current thread context
     * @param size the size
     * @return a RubyArray shaped for the given size
     */
    public static RubyArray newBlankArray(ThreadContext context, int size) {
        switch (size) {
            case 0:
                return Create.newEmptyArray(context);
            case 1:
                if (USE_PACKED_ARRAYS) return new RubyArrayOneObject(context.runtime, context.nil);
                break;
            case 2:
                if (USE_PACKED_ARRAYS) return new RubyArrayTwoObject(context.runtime, context.nil, context.nil);
                break;
        }

        return newArray(context, size);
    }

    // when caller is sure to set all elements
    static RubyArrayNative newBlankArrayInternal(Ruby runtime, int size) {
        return newBlankArrayInternal(runtime, runtime.getArray(), size);
    }

    // when caller is sure to set all elements
    static RubyArrayNative newBlankArrayInternal(Ruby runtime, RubyClass metaClass, int size) {
        switch (size) {
            case 0:
                return newEmptyArray(runtime);
            case 1:
                if (USE_PACKED_ARRAYS) return new RubyArrayOneObject(metaClass, null);
                break;
            case 2:
                if (USE_PACKED_ARRAYS) return new RubyArrayTwoObject(metaClass, null, null);
                break;
        }

        return new RubyArrayNative(runtime, metaClass, size);
    }

    public static IRubyObject try_convert(ThreadContext context, IRubyObject self, IRubyObject arg) {
        return arg.checkArrayType();
    }

    public RubyString pack(ThreadContext context, IRubyObject obj) {
        RubyString format = obj.convertToString();
        try {
            RubyString buffer = newString(context, new ByteList());
            return Pack.pack(context, this, format, buffer);
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }
    }

    public RubyString pack(ThreadContext context, IRubyObject obj, IRubyObject maybeOpts) {
        IRubyObject opts = ArgsUtil.getOptionsArg(context, maybeOpts);
        IRubyObject buffer = null;

        if (opts != context.nil) {
            buffer = ArgsUtil.extractKeywordArg(context, (RubyHash) opts, "buffer");
            if (buffer == context.nil) buffer = null;
            if (buffer != null && !(buffer instanceof RubyString)) {
                throw typeError(context, "buffer must be String, not ", buffer, "");
            }
        }

        if (buffer==null) buffer = newString(context, new ByteList());

        return Pack.pack(context, this, obj.convertToString(), (RubyString) buffer);
    }

    public IRubyObject dig(ThreadContext context, IRubyObject arg0) {
        return at( arg0 );
    }

    public IRubyObject dig(ThreadContext context, IRubyObject arg0, IRubyObject arg1) {
        final IRubyObject val = at( arg0 );
        return RubyObject.dig1(context, val, arg1);
    }

    public IRubyObject dig(ThreadContext context, IRubyObject arg0, IRubyObject arg1, IRubyObject arg2) {
        final IRubyObject val = at( arg0 );
        return RubyObject.dig2(context, val, arg1, arg2);
    }

    public IRubyObject dig(ThreadContext context, IRubyObject[] args) {
        int argc = Arity.checkArgumentCount(context, args, 1, -1);

        final IRubyObject val = at( args[0] );
        return argc == 1 ? val : RubyObject.dig(context, val, args, 1);
    }

    private IRubyObject maxWithBlock(ThreadContext context, Block block) {
        IRubyObject result = UNDEF;
        ArraySites sites = sites(context);
        CallSite op_gt = sites.op_gt_minmax;
        CallSite op_lt = sites.op_lt_minmax;

        for (int i = 0; i < realLength; i++) {
            IRubyObject v = eltOk(i);

            if (result == UNDEF ||
                    RubyComparable.cmpint(context, op_gt, op_lt, block.yieldArray(context, Create.newArray(context, v, result), null), v, result) > 0) {
                result = v;
            }
        }

        return result == UNDEF ? context.nil : result;
    }

    public IRubyObject max(ThreadContext context, Block block) {
        if (block.isGiven()) return maxWithBlock(context, block);
        if (realLength < 1) return context.nil;

        IRubyObject result = UNDEF;
        ArraySites sites = sites(context);
        CachingCallSite op_cmp = sites.op_cmp_minmax;
        CallSite op_gt = sites.op_gt_minmax;
        CallSite op_lt = sites.op_lt_minmax;

        int generation = getArg0Generation(op_cmp);

        for (int i = 0; i < realLength; i++) {
            IRubyObject v = eltOk(i);

            if (result == UNDEF || optimizedCmp(context, v, result, generation, op_cmp, op_gt, op_lt) > 0) {
                result = v;
            }
        }

        return result == UNDEF ? context.nil : result;
    }

    public IRubyObject max(ThreadContext context, IRubyObject num, Block block) {
        if (!num.isNil()) {
            return RubyEnumerable.max(context, this, num, block);
        }

        return max(context, block);
    }

    private IRubyObject minWithBlock(ThreadContext context, Block block) {
        IRubyObject result = UNDEF;
        ArraySites sites = sites(context);
        CallSite op_gt = sites.op_gt_minmax;
        CallSite op_lt = sites.op_lt_minmax;

        for (int i = 0; i < realLength; i++) {
            IRubyObject v = eltOk(i);

            if (result == UNDEF ||
                    RubyComparable.cmpint(context, op_gt, op_lt, block.yieldArray(context, Create.newArray(context, v, result), null), v, result) < 0) {
                result = v;
            }
        }

        return result == UNDEF ? context.nil : result;
    }

    public IRubyObject min(ThreadContext context, Block block) {
        if (block.isGiven()) return minWithBlock(context, block);

        if (realLength == 0) {
            return context.nil;
        }

        if (realLength == 1) {
            return eltInternal(0);
        }

        IRubyObject result = UNDEF;
        ArraySites sites = sites(context);
        CachingCallSite op_cmp = sites.op_cmp_minmax;
        CallSite op_gt = sites.op_gt_minmax;
        CallSite op_lt = sites.op_lt_minmax;

        int generation = getArg0Generation(op_cmp);

        for (int i = 0; i < realLength; i++) {
            IRubyObject v = eltOk(i);

            if (result == UNDEF || optimizedCmp(context, v, result, generation, op_cmp, op_gt, op_lt) < 0) {
                result = v;
            }
        }

        return result == UNDEF ? context.nil : result;
    }

    private int getArg0Generation(CachingCallSite op_cmp) {
        IRubyObject arg0 = eltInternal(0);
        RubyClass metaclass = arg0.getMetaClass();
        CacheEntry entry = op_cmp.retrieveCache(metaclass);
        int generation = -1;

        if (entry.method.isBuiltin()) {
            generation = entry.token;
        }
        return generation;
    }

    public IRubyObject min(ThreadContext context, IRubyObject num, Block block) {
        return num.isNil() ?
                min(context, block) :
                RubyEnumerable.min(context, this, num, block);
    }

    public IRubyObject minmax(ThreadContext context, Block block) {
        return block.isGiven() ?
                Helpers.invokeSuper(context, this, arrayClass(context), "minmax", NULL_ARRAY, block) :
                Create.newArray(context, callMethod("min"), callMethod("max"));
    }

    private static final int optimizedCmp(ThreadContext context, IRubyObject a, IRubyObject b, int token,
                                          CachingCallSite op_cmp, CallSite op_gt, CallSite op_lt) {
        if (token == ((RubyBasicObject) a).metaClass.generation) {
            if (a instanceof RubyFixnum aa && b instanceof RubyFixnum bb) return Long.compare(aa.getValue(), bb.getValue());
            if (a instanceof RubyString aa && b instanceof RubyString bb) return aa.op_cmp(bb);
        }

        return RubyComparable.cmpint(context, op_gt, op_lt, op_cmp.call(context, a, a, b), a, b);
    }

    @Override
    public Class getJavaClass() {
        return List.class;
    }

    /**
     * Copy the values contained in this array into the target array at the specified offset.
     * It is expected that the target array is large enough to hold all necessary values.
     */
    public void copyInto(ThreadContext context, IRubyObject[] target, int start) {
        assert target.length - start >= realLength;
        safeArrayCopy(context, values, begin, target, start, realLength);
    }

    /**
     * Copy the specified number of values contained in this array into the target array at the specified offset.
     * It is expected that the target array is large enough to hold all necessary values.
     */
    public void copyInto(ThreadContext context, IRubyObject[] target, int start, int len) {
        assert target.length - start >= len;
        safeArrayCopy(context, values, begin, target, start, len);
    }

    // Satisfy java.util.List interface (for Java integration)
    public int size() {
        return realLength;
    }

    public boolean isEmpty() {
        return realLength == 0;
    }

    public boolean contains(Object element) {
        return indexOf(element) != -1;
    }

    public Object[] toArray() {
        // no catch for ArrayIndexOutOfBounds here because this impls a List method
        Object[] array = new Object[realLength];
        for (int i = 0; i < realLength; i++) {
            array[i] = eltInternal(i).toJava(Object.class);
        }
        return array;
    }

    public Object[] toArray(final Object[] arg) {
        // no catch for ArrayIndexOutOfBounds here because this impls a List method
        Object[] array = arg;
        Class type = array.getClass().getComponentType();
        if (array.length < realLength) {
            array = (Object[]) Array.newInstance(type, realLength);
        }
        int length = realLength;

        for (int i = 0; i < length; i++) {
            array[i] = eltInternal(i).toJava(type);
        }
        return array;
    }

    @Override
    public <T> T toJava(Class<T> target) {
        if (target.isArray()) {
            Class type = target.getComponentType();
            Object rawJavaArray = Array.newInstance(type, realLength);
            try {
                ArrayUtils.copyDataToJavaArrayDirect(this, rawJavaArray);
            } catch (ArrayIndexOutOfBoundsException ex) {
                throw concurrentModification(getRuntime().getCurrentContext(), ex);
            }
            return target.cast(rawJavaArray);
        } else {
            return super.toJava(target);
        }
    }

    public boolean add(Object element) {
        return add(getRuntime().getCurrentContext(), element);
    }

    public boolean add(ThreadContext context, Object element) {
        append(context, JavaUtil.convertJavaToUsableRubyObject(context.runtime, element));
        return true;
    }

    public boolean remove(Object element) {
        final Ruby runtime = metaClass.runtime;
        ThreadContext context = runtime.getCurrentContext();
        unpack(context);
        IRubyObject item = JavaUtil.convertJavaToUsableRubyObject(runtime, element);
        boolean listchanged = false;

        for (int i1 = 0; i1 < realLength; i1++) {
            IRubyObject e = values[begin + i1];
            if (equalInternal(context, e, item)) {
                delete_at(i1);
                listchanged = true;
                break;
            }
        }

        return listchanged;
    }

    public boolean containsAll(Collection c) {
        for (Iterator iter = c.iterator(); iter.hasNext();) {
            if (indexOf(iter.next()) == -1) {
                return false;
            }
        }

        return true;
    }

    public boolean addAll(Collection c) {
        for (Iterator iter = c.iterator(); iter.hasNext();) {
            add(iter.next());
        }
        return !c.isEmpty();
    }

    public boolean addAll(int index, Collection c) {
        Iterator iter = c.iterator();
        for (int i = index; iter.hasNext(); i++) {
            add(i, iter.next());
        }
        return !c.isEmpty();
    }

    public boolean removeAll(Collection c) {
        boolean listChanged = false;
        final Ruby runtime = metaClass.runtime;
        ThreadContext context = runtime.getCurrentContext();
        for (Iterator iter = c.iterator(); iter.hasNext();) {
            IRubyObject deleted = delete(context, JavaUtil.convertJavaToUsableRubyObject(runtime, iter.next()), Block.NULL_BLOCK);
            if (!deleted.isNil()) {
                listChanged = true;
            }
        }
        return listChanged;
    }

    public boolean retainAll(Collection c) {
        boolean listChanged = false;

        for (Iterator iter = iterator(); iter.hasNext();) {
            Object element = iter.next();
            if (!c.contains(element)) {
                remove(element);
                listChanged = true;
            }
        }
        return listChanged;
    }

    public Object get(int index) {
        return elt(index).toJava(Object.class);
    }

    public Object set(int index, Object element) {
        Object previous = elt(index).toJava(Object.class);
        store(index, JavaUtil.convertJavaToUsableRubyObject(metaClass.runtime, element));
        return previous;
    }

    public void add(int index, Object element) {
        insert(metaClass.runtime.getCurrentContext(), index, JavaUtil.convertJavaToUsableRubyObject(metaClass.runtime, element));
    }

    public Object remove(int index) {
        return delete_at(index).toJava(Object.class);
    }

    public int indexOf(Object element) {
        int myBegin = this.begin;

        if (element != null) {
            IRubyObject convertedElement = JavaUtil.convertJavaToUsableRubyObject(metaClass.runtime, element);

            for (int i = myBegin; i < myBegin + realLength; i++) {
                if (convertedElement.equals(values[i])) {
                    return i;
                }
            }
        }
        return -1;
    }

    public int lastIndexOf(Object element) {
        if (element != null) {
            IRubyObject convertedElement = JavaUtil.convertJavaToUsableRubyObject(metaClass.runtime, element);

            for (int i = realLength - 1; i >= 0; i--) {
                if (convertedElement.equals(eltInternal(i))) {
                    return i;
                }
            }
        }

        return -1;
    }

    private static class JoinRecursive implements ThreadContext.RecursiveFunctionEx<JoinRecursive.State> {
        protected static class State {
            private final RubyArrayNative ary;
            //private final IRubyObject outValue;
            private final RubyString sep;
            private final RubyString result;
            private final boolean[] first;

            State(RubyArrayNative ary, IRubyObject outValue, RubyString sep, RubyString result, boolean[] first) {
                this.ary = ary;
                //this.outValue = outValue;
                this.sep = sep;
                this.result = result;
                this.first = first;
            }
        }

        public IRubyObject call(ThreadContext context, State state, IRubyObject obj, boolean recur) {
            if (recur) throw argumentError(context, "recursive array join");

            state.ary.joinAny(context, state.sep, 0, state.result, state.first);

            return context.nil;
        }
    }

    private static final JoinRecursive JOIN_RECURSIVE = new JoinRecursive();

    public class RubyArrayConversionIterator implements Iterator {
        protected int index = 0;
        protected int last = -1;

        public boolean hasNext() {
            return index < realLength;
        }

        public Object next() {
            IRubyObject element = elt(index);
            last = index++;
            return element.toJava(Object.class);
        }

        public void remove() {
            if (last == -1) throw new IllegalStateException();

            delete_at(last);
            if (last < index) index--;

            last = -1;

        }
    }

    public Iterator iterator() {
        return new RubyArrayConversionIterator();
    }

    final class RubyArrayConversionListIterator extends RubyArrayConversionIterator implements ListIterator {
        public RubyArrayConversionListIterator() {
        }

        public RubyArrayConversionListIterator(int index) {
            this.index = index;
        }

        public boolean hasPrevious() {
            return index >= 0;
        }

        public Object previous() {
            return elt(last = --index).toJava(Object.class);
        }

        public int nextIndex() {
            return index;
        }

        public int previousIndex() {
            return index - 1;
        }

        public void set(Object obj) {
            if (last == -1) {
                throw new IllegalStateException();
            }

            store(last, JavaUtil.convertJavaToUsableRubyObject(metaClass.runtime, obj));
        }

        public void add(Object obj) {
            Ruby runtime = metaClass.runtime;
            insert(new IRubyObject[] { asFixnum(runtime.getCurrentContext(), index++), JavaUtil.convertJavaToUsableRubyObject(runtime, obj) });
            last = -1;
        }
    }

    public ListIterator listIterator() {
        return new RubyArrayConversionListIterator();
    }

    public ListIterator listIterator(int index) {
        return new RubyArrayConversionListIterator(index);
	}

    // TODO: list.subList(from, to).clear() is supposed to clear the sublist from the list
    public List subList(int fromIndex, int toIndex) {
        if (fromIndex < 0 || toIndex > size() || fromIndex > toIndex) {
            throw new IndexOutOfBoundsException();
        }

        IRubyObject subList = subseq(fromIndex, toIndex - fromIndex);

        return subList.isNil() ? null : (List) subList;
    }

    public void clear() {
        rb_clear(getRuntime().getCurrentContext());
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (other instanceof RubyArray) {
            return op_equal(metaClass.runtime.getCurrentContext(), (RubyArray) other).isTrue();
        }
        return false;
    }

    @JRubyMethod
    public IRubyObject rfind(ThreadContext context, Block block) {
        return rfind(context, context.nil, block);
    }

    @JRubyMethod
    public IRubyObject rfind(ThreadContext context, IRubyObject ifnone, Block block) {
        CachingCallSite self_each = sites(context).self_each;
        if (!self_each.isBuiltin(this)) return RubyEnumerable.detectCommon(context, self_each, this, block);

        for (int i = realLength - 1; i >= 0; i--) {
            IRubyObject value = eltOk(i);

            if (block.yield(context, value).isTrue()) return value;
        }

        return ifnone != null && !ifnone.isNil() ? sites(context).call.call(context, ifnone, ifnone) : context.nil;
    }

    private static IRubyObject safeArrayRef(ThreadContext context, IRubyObject[] values, int i) {
        try {
            return values[i];
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    protected static IRubyObject safeArraySet(ThreadContext context, IRubyObject[] values, int i, IRubyObject value) {
        try {
            return values[i] = value;
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    private static IRubyObject safeArrayRefSet(ThreadContext context, IRubyObject[] values, int i, IRubyObject value) {
        try {
            IRubyObject tmp = values[i];
            values[i] = value;
            return tmp;
        } catch (ArrayIndexOutOfBoundsException e) {
            throw concurrentModification(context, e);
        }
    }

    private static IRubyObject safeArrayRefCondSet(ThreadContext context, IRubyObject[] values, int i, boolean doSet, IRubyObject value) {
        try {
            IRubyObject tmp = values[i];
            if (doSet) values[i] = value;
            return tmp;
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }
    
    private static void safeArrayCopy(ThreadContext context, IRubyObject[] source, int sourceStart, IRubyObject[] target, int targetStart, int length) {
        try {
            System.arraycopy(source, sourceStart, target, targetStart, length);
        } catch (ArrayIndexOutOfBoundsException ex) {
            throw concurrentModification(context, ex);
        }
    }

    private static ArraySites sites(ThreadContext context) {
        return context.sites.Array;
    }

    /**
     * Returns a stream of each IRubyObject
     * @return
     */
    public Stream<IRubyObject> rubyStream() {
        return Stream.iterate(0, i -> i + 1).limit(realLength).map(this::eltInternal);
    }
}
