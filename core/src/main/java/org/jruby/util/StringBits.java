package org.jruby.util;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.math.BigInteger;
import java.nio.ByteOrder;
import java.util.Arrays;

import org.jcodings.specific.ASCIIEncoding;
import org.jruby.RubyBignum;
import org.jruby.RubyFixnum;
import org.jruby.RubyHash;
import org.jruby.RubyInteger;
import org.jruby.RubyRange;
import org.jruby.RubyString;
import org.jruby.anno.CRuby;
import org.jruby.api.Create;
import org.jruby.ast.util.ArgsUtil;
import org.jruby.exceptions.RaiseException;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;

import static org.jruby.api.Access.integerClass;
import static org.jruby.api.Error.argumentError;
import static org.jruby.api.Error.indexError;
import static org.jruby.api.Error.rangeError;

/**
 * Bit access to the bytes of a String: {@code String#bit_get}, {@code #bit_set?}, {@code #bit_set},
 * {@code #bit_clear}, {@code #bit_flip}, {@code #bit_put}, {@code #bit_count} and {@code #bit_index},
 * and the byte-wise operations {@code #bitwise_not}, {@code #bitwise_and}, {@code #bitwise_or} and
 * {@code #bitwise_xor}.
 *
 * <p>Bit positions count from the first byte of the string. Within a byte, bit 0 is the least
 * significant bit by default ({@code lsb_first: true}). With {@code lsb_first: false} the bytes stay
 * in the same order, but bit 0 of each byte is its most significant bit.</p>
 *
 * <p>CRuby keeps bit positions as {@code uint64_t}, and only raises "out of representable range"
 * above {@code 2**64-1}. A JRuby string holds fewer than {@code 2**31} bytes, so any position of
 * {@code 2**63} or more is past the end of every string. Such positions are stored as
 * {@link #BEYOND_ANY_STRING}, which keeps all comparisons with the string size the same.</p>
 */
public final class StringBits {
    /** Stands for every bit position from {@code 2**63} to {@code 2**64-1}. */
    private static final long BEYOND_ANY_STRING = Long.MAX_VALUE;
    private static final BigInteger UINT64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private static final VarHandle BYTES_AS_LONGS =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());

    private StringBits() {
    }

    /**
     * The change that {@code bit_set}, {@code bit_clear} and {@code bit_flip} make to each selected bit.
     */
    @CRuby(value = "str_bit_mutation", file = "string.c")
    public enum Mutation {
        SET, CLEAR, FLIP;

        @CRuby(value = "str_apply_bit_mask", file = "string.c")
        byte apply(byte value, int mask) {
            return switch (this) {
                case SET -> (byte) (value | mask);
                case CLEAR -> (byte) (value & ~mask);
                case FLIP -> (byte) (value ^ mask);
            };
        }
    }

    /**
     * The operation that {@code bitwise_and}, {@code bitwise_or} and {@code bitwise_xor} apply to each
     * pair of bytes. It works the same on eight bytes packed in a long.
     */
    public enum Bitwise {
        AND, OR, XOR;

        long apply(long left, long right) {
            return switch (this) {
                case AND -> left & right;
                case OR -> left | right;
                case XOR -> left ^ right;
            };
        }
    }

    /**
     * A Range argument after its endpoints were converted to bit positions. It does not depend on the
     * string size, because converting the endpoints may run Ruby code that changes the string.
     *
     * @param begin the first bit position
     * @param endExclusive the position after the last bit; only used when {@code endOpen} is false
     * @param endOpen true for a Range with a nil end, which runs to the end of the string
     */
    @CRuby(value = "str_bit_range", file = "string.c")
    private record BitRange(long begin, long endExclusive, boolean endOpen) {
        /**
         * The number of bits from {@code begin} to the end of the range, using the string size for an
         * open end. A range that ends before it begins is empty. The result is not limited to the bits
         * that exist: reads limit it themselves, and writes raise when it is too long.
         */
        @CRuby(value = "str_bit_range_resolve", file = "string.c", note = "length part")
        long length(long totalBits) {
            long end = endOpen ? totalBits : endExclusive;
            return end < begin ? 0 : end - begin;
        }
    }

    /**
     * Reads the {@code lsb_first:} keyword. It defaults to true, and must be true or false.
     *
     * @param opts the keyword arguments, or null when none were given
     */
    @CRuby(value = "str_lsb_first_from_opts", file = "string.c")
    public static boolean lsbFirst(ThreadContext context, IRubyObject opts) {
        if (opts == null) return true;

        IRubyObject value = ArgsUtil.extractKeywordArg(context, (RubyHash) opts, "lsb_first");
        if (value == null || value == context.tru) return true;
        if (value == context.fals) return false;

        throw argumentError(context, "lsb_first must be true or false");
    }

    /**
     * Converts a bit position with {@code to_int}. Negative positions raise IndexError, and positions
     * above {@code 2**64-1} raise ArgumentError.
     */
    @CRuby(value = "str_bit_offset_from_index", file = "string.c")
    public static long bitOffset(ThreadContext context, IRubyObject index) {
        return bitOffset(context, toInteger(context, index), null);
    }

    /**
     * Checks a bit position that was already converted with {@code to_int}.
     *
     * @param range the Range that holds the position as an endpoint, or null for a plain offset. The
     *              messages name what the caller gave.
     */
    @CRuby(value = "str_bit_offset_convert", file = "string.c")
    private static long bitOffset(ThreadContext context, RubyInteger integer, RubyRange range) {
        String what = range == null ? "offset" : "range";
        if (integer instanceof RubyFixnum fixnum) {
            long value = fixnum.getValue();
            if (value >= 0) return value;
            if (range != null) throw rangeOutOfString(context, range);
            throw indexError(context, "bit offset " + value + " out of string");
        }

        // As Integer#chr does, do not show a Bignum outside the uint64_t range in the message.
        BigInteger value = ((RubyBignum) integer).getValue();
        if (value.signum() < 0) throw indexError(context, "bit " + what + " out of string");

        return toUnsignedSaturated(context, value, "bit " + what + " out of representable range");
    }

    /**
     * Converts a bit length with {@code to_int}. Unlike a position, a negative length raises
     * ArgumentError.
     */
    @CRuby(value = "str_bit_length_from_index", file = "string.c", note = "with to_int")
    public static long bitLength(ThreadContext context, IRubyObject index) {
        return bitLength(context, toInteger(context, index));
    }

    /**
     * Checks a bit length that was already converted with {@code to_int}.
     */
    @CRuby(value = "str_bit_length_from_index", file = "string.c", note = "after to_int")
    private static long bitLength(ThreadContext context, RubyInteger integer) {
        if (integer instanceof RubyFixnum fixnum) {
            long value = fixnum.getValue();
            if (value < 0) throw argumentError(context, "negative bit length " + value);
            return value;
        }

        BigInteger value = ((RubyBignum) integer).getValue();
        if (value.signum() < 0) throw argumentError(context, "negative bit length");

        return toUnsignedSaturated(context, value, "bit length out of representable range");
    }

    @CRuby(value = "rb_to_int", file = "object.c")
    private static RubyInteger toInteger(ThreadContext context, IRubyObject value) {
        return (RubyInteger) TypeConverter.convertToType(context, value, integerClass(context),
                TypeConverter.sites(context).to_int_checked);
    }

    private static long toUnsignedSaturated(ThreadContext context, BigInteger value, String tooLarge) {
        if (value.compareTo(UINT64_MAX) > 0) throw argumentError(context, tooLarge);

        return value.bitLength() < Long.SIZE ? value.longValue() : BEYOND_ANY_STRING;
    }

    /**
     * Converts the endpoints of a Range to bit positions. A nil begin means 0. Negative endpoints
     * raise IndexError: unlike byte indexes, they do not count back from the end.
     */
    @CRuby(value = "str_bit_range_to_offsets", file = "string.c")
    private static BitRange bitRange(ThreadContext context, RubyRange range) {
        IRubyObject beginValue = range.begin(context);
        IRubyObject endValue = range.end(context);

        long begin = beginValue.isNil() ? 0 : bitOffset(context, toInteger(context, beginValue), range);
        if (endValue.isNil()) return new BitRange(begin, 0, true);

        long end = bitOffset(context, toInteger(context, endValue), range);
        boolean exclusive = range.exclude_end_p(context).isTrue();
        // An inclusive end of BEYOND_ANY_STRING is past every string, so it needs no + 1.
        long endExclusive = exclusive || end == BEYOND_ANY_STRING ? end : end + 1;

        return new BitRange(begin, endExclusive, false);
    }

    /**
     * The IndexError for a Range outside the string. The message shows the Range only when each
     * endpoint is nil or an Integer in the uint64_t range, because an endpoint may be any object that
     * responds to {@code to_int}.
     */
    @CRuby(value = "str_bit_range_out_of_string", file = "string.c")
    private static RaiseException rangeOutOfString(ThreadContext context, RubyRange range) {
        if (!endpointShown(range.begin(context)) || !endpointShown(range.end(context))) {
            return indexError(context, "bit range out of string");
        }
        return indexError(context, "bit range " + range.inspect(context) + " out of string");
    }

    private static String digits(ThreadContext context, RubyInteger integer) {
        return integer.asBigInteger(context).toString();
    }

    @CRuby(value = "str_bit_range_endpoint_shown_p", file = "string.c")
    private static boolean endpointShown(IRubyObject endpoint) {
        if (endpoint.isNil() || endpoint instanceof RubyFixnum) return true;
        if (!(endpoint instanceof RubyBignum bignum)) return false;

        BigInteger value = bignum.getValue();
        return value.signum() >= 0 && value.compareTo(UINT64_MAX) <= 0;
    }

    private static long totalBits(ByteList bytes) {
        return (long) bytes.realSize() * Byte.SIZE;
    }

    @CRuby(value = "str_bit_offset_out_of_range", file = "string.c")
    private static boolean outOfRange(ByteList bytes, long offset) {
        return offset >= totalBits(bytes);
    }

    /**
     * Maps a bit position to the position counted from the least significant bit of its byte.
     */
    @CRuby(value = "str_logical_to_physical_bit64", file = "string.c")
    private static long physicalBit(long logical, boolean lsbFirst) {
        return lsbFirst ? logical : (logical & ~7L) | (7 - (logical & 7));
    }

    /**
     * Returns 0 or 1 for the bit at {@code index}, or -1 when the position is past the end.
     */
    @CRuby(value = "str_bit_get", file = "string.c")
    public static int bitGet(ThreadContext context, RubyString str, IRubyObject index, IRubyObject opts) {
        boolean lsbFirst = lsbFirst(context, opts);
        long offset = bitOffset(context, index);

        ByteList bytes = str.getByteList();
        if (outOfRange(bytes, offset)) return -1;

        long physical = physicalBit(offset, lsbFirst);
        return (bytes.get((int) (physical / Byte.SIZE)) >> (physical % Byte.SIZE)) & 1;
    }

    /**
     * Reads the bits of a region, given as a position and a length or as a Range, as a non-negative
     * Integer. A region that runs past the end reads as nil, because a clipped value would be wrong.
     *
     * @param length the length argument, or null for a Range
     * @param opts the keyword arguments, or null when none were given
     */
    @CRuby(value = "rb_str_bit_get", file = "string.c", note = "region form")
    public static IRubyObject bitGetRegion(ThreadContext context, RubyString str, IRubyObject first,
                                           IRubyObject length, IRubyObject opts) {
        boolean lsbFirst = lsbFirst(context, opts);

        // Convert the arguments before reading the size: to_int may change the string.
        BitRange bitRange = null;
        long begin = 0;
        long bitLength = 0;
        if (first instanceof RubyRange range) {
            if (length != null) throw argumentError(context, "bit length not allowed with a Range");
            bitRange = bitRange(context, range);
        } else {
            begin = bitOffset(context, first);
            bitLength = bitLength(context, length);
        }

        ByteList bytes = str.getByteList();
        long totalBits = totalBits(bytes);
        if (bitRange != null) {
            begin = bitRange.begin();
            if (begin > totalBits) return context.nil;
            bitLength = bitRange.length(totalBits);
        } else if (begin > totalBits) {
            return context.nil;
        }

        if (bitLength > totalBits - begin) return context.nil;
        if (bitLength == 0) return RubyFixnum.zero(context.runtime);

        return readRegion(context, bytes, begin, bitLength, lsbFirst);
    }

    /**
     * Reads {@code length} (at least 1) bits from {@code begin} as a non-negative Integer. With
     * {@code lsbFirst} the first bit of the region is the least significant bit of the result.
     * Otherwise it is the most significant bit.
     */
    @CRuby(value = "str_bit_region_read", file = "string.c")
    private static RubyInteger readRegion(ThreadContext context, ByteList bytes, long begin, long length,
                                          boolean lsbFirst) {
        byte[] unsafe = bytes.unsafeBytes();
        int start = bytes.begin();
        long end = begin + length;
        // Up to 63 bits fit in a long. Wider regions are gathered into a little-endian buffer.
        byte[] buffer = length < Long.SIZE ? null : new byte[(int) ((length + Byte.SIZE - 1) / Byte.SIZE)];
        long word = 0;

        for (long position = begin; position < end; ) {
            int byteIndex = (int) (position / Byte.SIZE);
            int low = (int) (position % Byte.SIZE);
            int high = (end - 1) / Byte.SIZE == byteIndex ? (int) ((end - 1) % Byte.SIZE) : 7;
            int count = high - low + 1;
            int value = Byte.toUnsignedInt(unsafe[start + byteIndex]);

            // The bits of this byte, with the lowest-valued bit of the result first.
            int chunk;
            long shift;
            if (lsbFirst) {
                chunk = (value >>> low) & ((1 << count) - 1);
                shift = position - begin;
            } else {
                chunk = (value >>> (7 - high)) & ((1 << count) - 1);
                shift = (end - 1) - (position + count - 1);
            }

            if (buffer == null) {
                word |= (long) chunk << shift;
            } else {
                int index = (int) (shift / Byte.SIZE);
                int offset = (int) (shift % Byte.SIZE);
                buffer[index] |= (byte) (chunk << offset);
                if (offset + count > Byte.SIZE) buffer[index + 1] |= (byte) (chunk >>> (Byte.SIZE - offset));
            }
            position += count;
        }

        if (buffer == null) return RubyFixnum.newFixnum(context.runtime, word);

        reverse(buffer);
        return RubyBignum.bignorm(context.runtime, new BigInteger(1, buffer));
    }

    private static void reverse(byte[] bytes) {
        for (int i = 0, j = bytes.length - 1; i < j; i++, j--) {
            byte tmp = bytes[i];
            bytes[i] = bytes[j];
            bytes[j] = tmp;
        }
    }

    /**
     * Implements {@code bit_set}, {@code bit_clear} and {@code bit_flip}. The target is a single bit
     * position, a position followed by a length, or a Range of positions.
     *
     * @param length the length argument, or null when it was not given
     * @param opts the keyword arguments, or null when none were given
     */
    @CRuby(value = "str_mutate_bit", file = "string.c", note = "argument handling and region checks")
    public static RubyString mutate(ThreadContext context, RubyString str, IRubyObject target,
                                    IRubyObject length, IRubyObject opts, Mutation mutation) {
        boolean lsbFirst = lsbFirst(context, opts);

        if (target instanceof RubyRange range) {
            if (length != null) throw argumentError(context, "bit length not allowed with a Range");

            BitRange bitRange = bitRange(context, range);
            // Even a zero-length write needs a mutable receiver. The frozen check may warn about a
            // chilled string, and a warning handler may change the string, so read its size after it.
            str.modifyCheck();
            long totalBits = totalBits(str.getByteList());
            long begin = bitRange.begin();
            long bitLength = bitRange.length(totalBits);
            if (begin > totalBits || bitLength > totalBits - begin) throw rangeOutOfString(context, range);

            return mutateRegion(str, begin, bitLength, lsbFirst, mutation);
        }

        if (length == null) return mutateSingleBit(context, str, target, lsbFirst, mutation);

        // The converted Integers are kept for the messages: an offset of 2**63 or more is saturated.
        RubyInteger beginValue = toInteger(context, target);
        long begin = bitOffset(context, beginValue, null);
        RubyInteger lengthValue = toInteger(context, length);
        long bitLength = bitLength(context, lengthValue);
        str.modifyCheck();
        long totalBits = totalBits(str.getByteList());
        if (begin > totalBits) {
            throw indexError(context, "bit offset " + digits(context, beginValue) + " out of string");
        }
        if (bitLength > totalBits - begin) {
            throw indexError(context, "bit offset " + digits(context, beginValue) + " with length " +
                    digits(context, lengthValue) + " out of string");
        }

        return mutateRegion(str, begin, bitLength, lsbFirst, mutation);
    }

    @CRuby(value = "str_mutate_single_bit", file = "string.c")
    private static RubyString mutateSingleBit(ThreadContext context, RubyString str, IRubyObject index,
                                              boolean lsbFirst, Mutation mutation) {
        RubyInteger offsetValue = toInteger(context, index);
        long offset = bitOffset(context, offsetValue, null);
        str.modifyCheck();
        if (outOfRange(str.getByteList(), offset)) {
            throw indexError(context, "bit offset " + digits(context, offsetValue) + " out of string");
        }

        str.modifyAndClearCodeRange();
        ByteList bytes = str.getByteList();
        long physical = physicalBit(offset, lsbFirst);
        applyMask(bytes, (int) (physical / Byte.SIZE), 1 << (physical % Byte.SIZE), mutation);

        return str;
    }

    /**
     * Changes {@code length} bits from {@code begin}. The caller has checked that the whole region lies
     * inside the string: writes do not clip it.
     */
    @CRuby(value = "str_mutate_bit", file = "string.c", note = "write")
    private static RubyString mutateRegion(RubyString str, long begin, long length, boolean lsbFirst,
                                           Mutation mutation) {
        if (length == 0) return str;

        str.modifyAndClearCodeRange();
        mutateBits(str.getByteList(), begin, length, lsbFirst, mutation);

        return str;
    }

    /**
     * Applies {@code mutation} to {@code length} (at least 1) bits from {@code begin}. The partial
     * bytes at both ends get a mask, and whole bytes between them are changed at once.
     */
    @CRuby(value = "str_mutate_bit_region", file = "string.c")
    private static void mutateBits(ByteList bytes, long begin, long length, boolean lsbFirst, Mutation mutation) {
        long lastBit = begin + length - 1;
        int firstByte = (int) (begin / Byte.SIZE);
        int lastByte = (int) (lastBit / Byte.SIZE);
        int firstOffset = (int) (begin % Byte.SIZE);
        int lastOffset = (int) (lastBit % Byte.SIZE);

        if (firstByte == lastByte) {
            applyMask(bytes, firstByte, regionByteMask(firstOffset, lastOffset, lsbFirst), mutation);
            return;
        }

        applyMask(bytes, firstByte, regionByteMask(firstOffset, 7, lsbFirst), mutation);
        mutateWholeBytes(bytes.unsafeBytes(), bytes.begin() + firstByte + 1, bytes.begin() + lastByte, mutation);
        applyMask(bytes, lastByte, regionByteMask(0, lastOffset, lsbFirst), mutation);
    }

    private static void mutateWholeBytes(byte[] bytes, int from, int to, Mutation mutation) {
        switch (mutation) {
            case SET -> Arrays.fill(bytes, from, to, (byte) 0xFF);
            case CLEAR -> Arrays.fill(bytes, from, to, (byte) 0);
            case FLIP -> {
                for (int i = from; i < to; i++) bytes[i] = (byte) ~bytes[i];
            }
        }
    }

    private static void applyMask(ByteList bytes, int index, int mask, Mutation mutation) {
        byte[] unsafe = bytes.unsafeBytes();
        int i = bytes.begin() + index;
        unsafe[i] = mutation.apply(unsafe[i], mask);
    }

    /**
     * Writes {@code value} to one bit, or to a region given as a position and a length or as a Range.
     * The region rules are those of {@code bit_set}: the whole region must lie inside the string. The
     * value must be a non-negative Integer that fits in the region, and is never truncated.
     *
     * @param length the length argument, or null when it was not given
     * @param opts the keyword arguments, or null when none were given
     */
    @CRuby(value = "rb_str_bit_put", file = "string.c", note = "argument handling and region checks")
    public static RubyString bitPut(ThreadContext context, RubyString str, IRubyObject target,
                                    IRubyObject length, IRubyObject value, IRubyObject opts) {
        boolean lsbFirst = lsbFirst(context, opts);

        // Convert the arguments before reading the size: to_int may change the string.
        BitRange bitRange = null;
        long begin = 0;
        long bitLength = 1;
        if (target instanceof RubyRange range) {
            if (length != null) throw argumentError(context, "bit length not allowed with a Range");
            bitRange = bitRange(context, range);
        } else {
            begin = bitOffset(context, target);
            if (length != null) bitLength = bitLength(context, length);
        }
        RubyInteger integer = toInteger(context, value);

        // Even a zero-length write needs a mutable receiver.
        str.modifyCheck();
        long totalBits = totalBits(str.getByteList());
        if (bitRange != null) {
            begin = bitRange.begin();
            if (begin > totalBits) throw indexError(context, "bit range out of range");
            bitLength = bitRange.length(totalBits);
        } else if (length == null) {
            if (begin >= totalBits) throw indexError(context, "bit index out of range");
        } else if (begin > totalBits) {
            throw indexError(context, "bit range out of range");
        }
        if (bitLength > totalBits - begin) throw indexError(context, "bit range out of range");

        // The value is checked before anything is written.
        byte[] buffer = packValue(context, integer, bitLength);
        if (bitLength == 0) return str;

        str.modifyAndClearCodeRange();
        writeRegion(str.getByteList(), begin, bitLength, lsbFirst, buffer);

        return str;
    }

    /**
     * Returns the {@code length} low bits of {@code value} as little-endian bytes. Raises RangeError
     * if the value is negative or needs more than {@code length} bits.
     */
    @CRuby(value = "rb_str_bit_put", file = "string.c", note = "value packing")
    private static byte[] packValue(ThreadContext context, RubyInteger value, long length) {
        byte[] buffer = new byte[(int) ((length + Byte.SIZE - 1) / Byte.SIZE)];

        if (value instanceof RubyFixnum fixnum) {
            long number = fixnum.getValue();
            // A shift by 64 or more would wrap, but any non-negative long fits in 64 bits.
            if (number < 0 || length < Long.SIZE && number >>> length != 0) {
                throw rangeError(context, number + " out of " + length + "-bit range");
            }
            for (int i = 0; i < buffer.length && i < Long.BYTES; i++) {
                buffer[i] = (byte) (number >>> (i * Byte.SIZE));
            }
            return buffer;
        }

        BigInteger number = ((RubyBignum) value).getValue();
        if (number.signum() < 0 || number.bitLength() > length) {
            throw rangeError(context, "bignum out of " + length + "-bit range");
        }
        byte[] bigEndian = number.toByteArray();
        for (int i = 0; i < buffer.length && i < bigEndian.length; i++) {
            buffer[i] = bigEndian[bigEndian.length - 1 - i];
        }
        return buffer;
    }

    /**
     * Writes {@code length} (at least 1) bits from {@code begin}, taken from the little-endian
     * {@code buffer}. With {@code lsbFirst} the least significant bit of the value goes to the first
     * bit of the region. Otherwise the most significant of the {@code length} bits goes there.
     */
    @CRuby(value = "str_bit_region_write", file = "string.c")
    private static void writeRegion(ByteList bytes, long begin, long length, boolean lsbFirst, byte[] buffer) {
        byte[] unsafe = bytes.unsafeBytes();
        int start = bytes.begin();
        long end = begin + length;

        for (long position = begin; position < end; ) {
            int byteIndex = (int) (position / Byte.SIZE);
            int low = (int) (position % Byte.SIZE);
            int high = (end - 1) / Byte.SIZE == byteIndex ? (int) ((end - 1) % Byte.SIZE) : 7;
            int count = high - low + 1;
            int field = (1 << count) - 1;

            // Where the bits for this byte sit in the value, as in readRegion.
            long shift = lsbFirst ? position - begin : (end - 1) - (position + count - 1);
            int index = (int) (shift / Byte.SIZE);
            int offset = (int) (shift % Byte.SIZE);
            int chunk = Byte.toUnsignedInt(buffer[index]) >>> offset;
            if (offset + count > Byte.SIZE) chunk |= Byte.toUnsignedInt(buffer[index + 1]) << (Byte.SIZE - offset);
            chunk &= field;

            // The position in the byte of the lowest bit of the chunk.
            int physical = lsbFirst ? low : 7 - high;
            int i = start + byteIndex;
            unsafe[i] = (byte) ((unsafe[i] & ~(field << physical)) | (chunk << physical));
            position += count;
        }
    }

    /**
     * The mask for bits {@code low} to {@code high} (0 to 7, both included) of one byte, numbered as
     * {@code lsbFirst} says. A run of bits stays a run under both numberings; MSB-first mirrors it.
     */
    @CRuby(value = "str_bit_region_byte_mask", file = "string.c")
    private static int regionByteMask(int low, int high, boolean lsbFirst) {
        return lsbFirst ?
                (0xFF >>> (7 - high)) & (0xFF << low) :
                (0xFF >>> low) & (0xFF << (7 - high));
    }

    /**
     * Counts the set bits of the whole string, or of a region given as a position and a length or as a
     * Range. A region that runs past the end is clipped to the bits that exist.
     *
     * @param first the first positional argument, or null for a whole-string count
     * @param length the length argument, or null when it was not given
     * @param opts the keyword arguments, or null when none were given
     */
    @CRuby(value = "rb_str_bit_count", file = "string.c", note = "argument handling")
    public static long bitCount(ThreadContext context, RubyString str, IRubyObject first, IRubyObject length,
                                IRubyObject opts) {
        // lsb_first does not change a whole-string count, but it is still checked.
        boolean lsbFirst = lsbFirst(context, opts);
        if (first == null) return countBits(str.getByteList());

        if (first instanceof RubyRange range) {
            if (length != null) throw argumentError(context, "bit length not allowed with a Range");

            BitRange bitRange = bitRange(context, range);
            long totalBits = totalBits(str.getByteList());
            if (bitRange.begin() > totalBits) return 0;

            return countRegion(str.getByteList(), bitRange.begin(), bitRange.length(totalBits), lsbFirst);
        }

        if (length == null) throw argumentError(context, "no bit length given");

        long begin = bitOffset(context, first);
        long bitLength = bitLength(context, length);
        if (outOfRange(str.getByteList(), begin)) return 0;

        return countRegion(str.getByteList(), begin, bitLength, lsbFirst);
    }

    /**
     * Counts the set bits in {@code length} bits from {@code begin}, clipped to the end of the string.
     * {@code begin} must be at most the string size in bits.
     */
    @CRuby(value = "rb_str_bit_count", file = "string.c", note = "clipping a region")
    private static long countRegion(ByteList bytes, long begin, long length, boolean lsbFirst) {
        long available = totalBits(bytes) - begin;
        if (length > available) length = available;
        if (length == 0) return 0;

        return countBits(bytes, begin, length, lsbFirst);
    }

    @CRuby(value = "str_count_bits_region", file = "string.c")
    private static long countBits(ByteList bytes, long begin, long length, boolean lsbFirst) {
        long lastBit = begin + length - 1;
        int firstByte = (int) (begin / Byte.SIZE);
        int lastByte = (int) (lastBit / Byte.SIZE);
        int firstOffset = (int) (begin % Byte.SIZE);
        int lastOffset = (int) (lastBit % Byte.SIZE);

        if (firstByte == lastByte) {
            return Integer.bitCount(bytes.get(firstByte) & regionByteMask(firstOffset, lastOffset, lsbFirst));
        }

        long count = Integer.bitCount(bytes.get(firstByte) & regionByteMask(firstOffset, 7, lsbFirst));
        count += countBits(bytes.unsafeBytes(), bytes.begin() + firstByte + 1, bytes.begin() + lastByte);
        count += Integer.bitCount(bytes.get(lastByte) & regionByteMask(0, lastOffset, lsbFirst));
        return count;
    }

    private static long countBits(ByteList bytes) {
        return countBits(bytes.unsafeBytes(), bytes.begin(), bytes.begin() + bytes.realSize());
    }

    /**
     * Counts the set bits in {@code bytes[from]} to {@code bytes[to - 1]}, eight bytes at a time.
     */
    @CRuby(value = "str_count_bits", file = "string.c")
    private static long countBits(byte[] bytes, int from, int to) {
        long count = 0;
        int i = from;
        for (int wordsEnd = to - 7; i < wordsEnd; i += Long.BYTES) {
            count += Long.bitCount((long) BYTES_AS_LONGS.get(bytes, i));
        }
        for (; i < to; i++) {
            count += Integer.bitCount(Byte.toUnsignedInt(bytes[i]));
        }
        return count;
    }

    /**
     * Finds the first bit equal to {@code bit}, from a position to the end of the string, or in a window
     * given as a position and a length or as a Range. A window that runs past the end is clipped to the
     * bits that exist.
     *
     * @param first the position or Range argument, or null when it was not given
     * @param length the length argument, or null when it was not given
     * @param opts the keyword arguments, or null when none were given
     * @return the position of the bit, counted from the start of the string, or -1 if none matches
     */
    @CRuby(value = "rb_str_bit_index", file = "string.c", note = "argument handling and window")
    public static long bitIndex(ThreadContext context, RubyString str, IRubyObject bit, IRubyObject first,
                                IRubyObject length, IRubyObject opts) {
        boolean lsbFirst = lsbFirst(context, opts);
        int bitValue = bitArgument(context, bit);

        // Convert the arguments before reading the size: to_int may change the string.
        BitRange bitRange = null;
        long begin = 0;
        long bitLength = 0;
        if (first instanceof RubyRange range) {
            if (length != null) throw argumentError(context, "bit length not allowed with a Range");
            bitRange = bitRange(context, range);
        } else if (first != null) {
            begin = bitOffset(context, first);
            if (length != null) bitLength = bitLength(context, length);
        }

        ByteList bytes = str.getByteList();
        long totalBits = totalBits(bytes);
        if (bitRange != null) {
            begin = bitRange.begin();
            if (begin > totalBits) return -1;
            bitLength = bitRange.length(totalBits);
        } else {
            if (begin >= totalBits) return -1;
            if (length == null) bitLength = totalBits - begin;
        }

        long available = totalBits - begin;
        if (bitLength > available) bitLength = available;
        if (bitLength == 0) return -1;

        return findBit(bytes, begin, begin + bitLength, bitValue, lsbFirst);
    }

    /**
     * Converts the bit argument of {@code bit_index} with {@code to_int}. It must be 0 or 1.
     */
    @CRuby(value = "str_bit_arg", file = "string.c")
    private static int bitArgument(ThreadContext context, IRubyObject bit) {
        RubyInteger integer = toInteger(context, bit);
        if (!(integer instanceof RubyFixnum fixnum)) throw argumentError(context, "expected 0 or 1 as bit");

        long value = fixnum.getValue();
        if (value != 0 && value != 1) throw argumentError(context, "expected 0 or 1 as bit: " + value);

        return (int) value;
    }

    /**
     * Returns the position of the first bit from {@code begin} to {@code end - 1} that equals
     * {@code bit}, or -1. The window must be in the string and not empty.
     */
    @CRuby(value = "str_bit_index", file = "string.c")
    private static long findBit(ByteList bytes, long begin, long end, int bit, boolean lsbFirst) {
        byte[] unsafe = bytes.unsafeBytes();
        int start = bytes.begin();
        int invert = bit == 1 ? 0 : 0xFF;
        long noMatch = bit == 1 ? 0 : -1;
        int byteIndex = (int) (begin / Byte.SIZE);
        int lastByte = (int) ((end - 1) / Byte.SIZE);
        int low = (int) (begin % Byte.SIZE);

        for (; byteIndex <= lastByte; byteIndex++, low = 0) {
            // Skip words with no matching bit. Every byte before lastByte is a whole byte of the window.
            while (low == 0 && lastByte - byteIndex >= Long.BYTES) {
                if ((long) BYTES_AS_LONGS.get(unsafe, start + byteIndex) != noMatch) break;
                byteIndex += Long.BYTES;
            }

            int high = byteIndex == lastByte ? (int) ((end - 1) % Byte.SIZE) : 7;
            int value = Byte.toUnsignedInt(unsafe[start + byteIndex]) ^ invert;
            int matching = value & regionByteMask(low, high, lsbFirst);
            if (matching == 0) continue;

            // MSB-first numbers the highest bit of the byte as its first.
            int logical = lsbFirst ?
                    Integer.numberOfTrailingZeros(matching) :
                    Integer.numberOfLeadingZeros(matching) - 24;
            return (long) byteIndex * Byte.SIZE + logical;
        }
        return -1;
    }

    /**
     * Returns a new BINARY string with every bit of {@code str} inverted.
     */
    @CRuby(value = "rb_str_bitwise_not", file = "string.c")
    public static RubyString bitwiseNot(ThreadContext context, RubyString str) {
        ByteList bytes = str.getByteList();
        byte[] result = new byte[bytes.realSize()];
        not(bytes.unsafeBytes(), bytes.begin(), result, 0, result.length);

        return Create.newString(context, new ByteList(result, ASCIIEncoding.INSTANCE, false));
    }

    /**
     * Inverts every bit of {@code str} in place. The encoding does not change.
     */
    @CRuby(value = "rb_str_bitwise_not_bang", file = "string.c")
    public static RubyString bitwiseNotBang(RubyString str) {
        str.modifyAndClearCodeRange();
        ByteList bytes = str.getByteList();
        not(bytes.unsafeBytes(), bytes.begin(), bytes.unsafeBytes(), bytes.begin(), bytes.realSize());

        return str;
    }

    /**
     * Returns a new BINARY string with {@code operator} applied to each byte of {@code str} and the
     * byte at the same index of {@code other}, which is converted with {@code to_str}.
     */
    @CRuby(value = "STR_DEFINE_BINARY_BITWISE_METHOD", file = "string.c", note = "new string")
    public static RubyString bitwise(ThreadContext context, RubyString str, IRubyObject other, Bitwise operator) {
        RubyString otherString = RubyString.stringValue(other);
        checkSameLength(context, str, otherString);

        ByteList left = str.getByteList();
        ByteList right = otherString.getByteList();
        byte[] result = new byte[left.realSize()];
        apply(operator, left.unsafeBytes(), left.begin(), right.unsafeBytes(), right.begin(), result, 0, result.length);

        return Create.newString(context, new ByteList(result, ASCIIEncoding.INSTANCE, false));
    }

    /**
     * Applies {@code operator} to each byte of {@code str} and the byte at the same index of
     * {@code other}, in place. The encoding of {@code str} does not change.
     */
    @CRuby(value = "STR_DEFINE_BINARY_BITWISE_METHOD", file = "string.c", note = "bang method")
    public static RubyString bitwiseBang(ThreadContext context, RubyString str, IRubyObject other, Bitwise operator) {
        RubyString otherString = RubyString.stringValue(other);
        checkSameLength(context, str, otherString);
        str.modifyAndClearCodeRange();

        // Read both after modify, which may copy the bytes of str (and of other when it is str).
        ByteList left = str.getByteList();
        ByteList right = otherString.getByteList();
        byte[] bytes = left.unsafeBytes();
        apply(operator, bytes, left.begin(), right.unsafeBytes(), right.begin(), bytes, left.begin(), left.realSize());

        return str;
    }

    @CRuby(value = "str_check_bitwise_length", file = "string.c")
    private static void checkSameLength(ThreadContext context, RubyString str, RubyString other) {
        int length = str.getByteList().realSize();
        int otherLength = other.getByteList().realSize();
        if (length != otherLength) {
            throw argumentError(context, "operands must have the same length (" + length + " vs " + otherLength + ")");
        }
    }

    /**
     * Writes the complement of {@code length} bytes from {@code src} to {@code dst}, eight bytes at a
     * time. {@code src} and {@code dst} may be the same bytes.
     */
    @CRuby(value = "str_bitwise_not", file = "string.c")
    private static void not(byte[] src, int srcBegin, byte[] dst, int dstBegin, int length) {
        int i = 0;
        for (; i + Long.BYTES <= length; i += Long.BYTES) {
            BYTES_AS_LONGS.set(dst, dstBegin + i, ~(long) BYTES_AS_LONGS.get(src, srcBegin + i));
        }
        for (; i < length; i++) {
            dst[dstBegin + i] = (byte) ~src[srcBegin + i];
        }
    }

    /**
     * Writes {@code operator} applied to {@code length} pairs of bytes from {@code left} and
     * {@code right} to {@code dst}, eight bytes at a time. {@code dst} may be the same bytes as an
     * operand.
     */
    @CRuby(value = "STR_DEFINE_BINARY_BITWISE_KERNEL", file = "string.c")
    private static void apply(Bitwise operator, byte[] left, int leftBegin, byte[] right, int rightBegin,
                              byte[] dst, int dstBegin, int length) {
        int i = 0;
        for (; i + Long.BYTES <= length; i += Long.BYTES) {
            long leftWord = (long) BYTES_AS_LONGS.get(left, leftBegin + i);
            long rightWord = (long) BYTES_AS_LONGS.get(right, rightBegin + i);
            BYTES_AS_LONGS.set(dst, dstBegin + i, operator.apply(leftWord, rightWord));
        }
        for (; i < length; i++) {
            dst[dstBegin + i] = (byte) operator.apply(left[leftBegin + i], right[rightBegin + i]);
        }
    }
}
