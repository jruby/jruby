package org.jruby;

import com.kenai.jffi.PageManager;
import jnr.ffi.NativeType;
import jnr.ffi.Platform;
import jnr.ffi.Runtime;
import jnr.ffi.Type;
import org.jcodings.Encoding;
import org.jcodings.specific.ASCIIEncoding;
import org.jruby.anno.CRuby;
import org.jruby.anno.JRubyConstant;
import org.jruby.anno.JRubyMethod;
import org.jruby.runtime.Arity;
import org.jruby.runtime.Block;
import org.jruby.runtime.Helpers;
import org.jruby.runtime.ObjectAllocator;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.ByteList;
import org.jruby.util.io.ChannelFD;
import org.jruby.util.io.OpenFile;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.Arrays;

import static org.jruby.api.Access.encodingService;
import static org.jruby.api.Convert.*;
import static org.jruby.api.Create.*;
import static org.jruby.api.Error.argumentError;
import static org.jruby.api.Error.runtimeError;
import static org.jruby.api.Error.typeError;
import static org.jruby.api.Warn.warnExperimental;

public class RubyIOBuffer extends RubyObject {

    private static final ByteBuffer EMPTY_BASE = ByteBuffer.allocate(0);
    private static final BigInteger MIN_S128 = BigInteger.ONE.shiftLeft(127).negate();
    private static final BigInteger MAX_S128 = BigInteger.ONE.shiftLeft(127).subtract(BigInteger.ONE);

    public static RubyClass createIOBufferClass(ThreadContext context, RubyClass Object, RubyModule Comparable, RubyClass IO) {
        return IO.defineClassUnder(context, "Buffer", Object, ObjectAllocator.NOT_ALLOCATABLE_ALLOCATOR).
                include(context, Comparable).
                defineMethods(context, RubyIOBuffer.class).
                defineConstants(context, RubyIOBuffer.class);
    }

    public static RubyClass createIOBufferStorageClass(ThreadContext context, RubyClass Buffer) {
        return Buffer.defineClassUnder(context, "Storage", Buffer, RubyIOBuffer::new).
                defineMethods(context, Storage.class);
    }

    public static RubyClass createIOBufferSliceClass(ThreadContext context, RubyClass Buffer) {
        RubyClass Slice = Buffer.defineClassUnder(context, "Slice", Buffer, RubyIOBuffer::newSlice).
                defineMethods(context, Slice.class);

        // Slices are views of a parent, so the storage factories make no sense on Slice.
        RubyClass singleton = Slice.singletonClass(context);
        singleton.undefMethods(context, "for", "string", "map");

        return Slice;
    }

    // The page size to assume where the operating system's can't be read: jffi's native library isn't available,
    // or native support is turned off. 4096 bytes is the smallest page size of the platforms JRuby runs on.
    private static final int FALLBACK_PAGE_SIZE = 4096;

    // The default size where RUBY_IO_BUFFER_DEFAULT_SIZE doesn't set one, as in CRuby: 64 KiB, or the page size if
    // that's larger.
    private static final int PLATFORM_AGNOSTIC_DEFAULT_SIZE = 64 * 1024;

    /**
     * The IO::Buffer interface version. Version 3 made reads and writes take (offset, length) and do one IO operation
     * per call. Version 4 split buffers into IO::Buffer::Storage and IO::Buffer::Slice.
     */
    @JRubyConstant
    public static final int VERSION = 4;

    /** The operating system page size. Used for efficient page-aligned memory allocations. */
    @JRubyConstant
    public static final int PAGE_SIZE = pageSize();

    /**
     * The alignment required for file mapping offsets. CRuby uses the allocation granularity on Windows; JRuby maps
     * through FileChannel, which does not need it, so it uses the page size everywhere.
     */
    @JRubyConstant
    public static final int MAP_ALIGNMENT = PAGE_SIZE;

    /**
     * The default buffer size, typically a (small) multiple of the PAGE_SIZE. Can be explicitly specified by setting
     * the RUBY_IO_BUFFER_DEFAULT_SIZE environment variable.
     */
    @JRubyConstant
    public static final int DEFAULT_SIZE = defaultSize(System.getenv("RUBY_IO_BUFFER_DEFAULT_SIZE"), PAGE_SIZE);

    @JRubyConstant
    public static final int EXTERNAL = 1;
    @JRubyConstant
    public static final int INTERNAL = 2;
    @JRubyConstant
    public static final int MAPPED = 4;
    @JRubyConstant
    public static final int SHARED = 8;
    @JRubyConstant
    public static final int PRIVATE = 64;
    @JRubyConstant
    public static final int READONLY = 128;
    @JRubyConstant
    public static final int LITTLE_ENDIAN = 4;
    @JRubyConstant
    public static final int BIG_ENDIAN = 8;
    @JRubyConstant
    public static final int HOST_ENDIAN = Platform.getNativePlatform().isBigEndian() ? BIG_ENDIAN : LITTLE_ENDIAN;
    @JRubyConstant
    public static final int NETWORK_ENDIAN = BIG_ENDIAN;

    // The buffer is backed by a file. Shown by inspect, not a public flag.
    private static final int FILE = 256;

    // Marks an IO::Buffer::Slice. Never accepted or returned as a public flag.
    private static final int SLICE = 1 << 9;

    private static final int FLAGS_MASK = EXTERNAL | INTERNAL | MAPPED | SHARED | PRIVATE | READONLY;
    private static final int ALLOCATION_FLAGS = INTERNAL | MAPPED;
    private static final int MAPPING_FLAGS = SHARED | PRIVATE;

    private static final int HEXDUMP_DEFAULT_WIDTH = 16;
    private static final int HEXDUMP_MAXIMUM_WIDTH = 1024;
    private static final int INSPECT_HEXDUMP_MAXIMUM_SIZE = 256;
    private static final int INSPECT_HEXDUMP_WIDTH = 16;

    // tryGetBytes's result for a view whose range no longer fits in its source.
    private static final ByteBuffer INVALID = ByteBuffer.allocate(0);

    @CRuby(value = "rb_io_buffer_new", file = "io_buffer.c")
    public static RubyIOBuffer newBuffer(ThreadContext context, ByteBuffer base, int size, int flags) {
        return newBuffer(context.runtime, base, size, flags);
    }

    public static RubyIOBuffer newBuffer(Ruby runtime, ByteBuffer base, int size, int flags) {
        RubyIOBuffer buffer = new RubyIOBuffer(runtime, runtime.getIOBufferStorage());

        buffer.initializeStorage(runtime, base, size, flags, null);

        return buffer;
    }

    public static RubyIOBuffer newBuffer(Ruby runtime, int size, int flags) {
        return newBuffer(runtime, null, size, flags);
    }

    /**
     * A buffer with a lock count of one, for wrapping borrowed memory for a short time. Pair it with
     * {@link #freeLocked(ThreadContext)}.
     */
    @CRuby(value = "rb_io_buffer_new_locked", file = "io_buffer.c")
    public static RubyIOBuffer newBufferLocked(ThreadContext context, ByteBuffer base, int size, int flags) {
        RubyIOBuffer buffer = newBuffer(context, base, size, flags);

        buffer.lock(context);

        return buffer;
    }

    public RubyIOBuffer(Ruby runtime, RubyClass metaClass) {
        super(runtime, metaClass);
    }

    public RubyIOBuffer(Ruby runtime, RubyClass metaClass, ByteBuffer base, int size, int flags) {
        super(runtime, metaClass);

        this.base = base;
        this.size = size;
        this.flags = flags & ~SLICE;
    }

    private static RubyIOBuffer newSlice(Ruby runtime, RubyClass metaClass) {
        RubyIOBuffer slice = new RubyIOBuffer(runtime, metaClass);
        slice.flags = SLICE;
        return slice;
    }

    @CRuby(value = "io_buffer_s_new", file = "io_buffer.c")
    @JRubyMethod(name = "new", meta = true, rest = true, keywords = true)
    public static IRubyObject rbNew(ThreadContext context, IRubyObject self, IRubyObject[] args, Block block) {
        RubyClass klass = (RubyClass) self;
        if (klass == context.runtime.getIOBuffer()) klass = context.runtime.getIOBufferStorage();

        return klass.newInstance(context, args, block);
    }

    @CRuby(value = "io_buffer_storage_class", file = "io_buffer.c")
    private static RubyClass storageClass(ThreadContext context, IRubyObject self) {
        RubyClass klass = (RubyClass) self;
        RubyClass Storage = context.runtime.getIOBufferStorage();

        if (klass == context.runtime.getIOBuffer()) return Storage;
        if (klass.isKindOfModule(Storage)) return klass;

        throw typeError(context, "Storage factory requires IO::Buffer::Storage!");
    }

    @CRuby(value = "io_buffer_for_make_instance", file = "io_buffer.c")
    private static RubyIOBuffer forMakeInstance(ThreadContext context, RubyClass klass, RubyString string, int flags) {
        RubyIOBuffer instance = new RubyIOBuffer(context.runtime, klass);

        flags |= EXTERNAL;

        if (string.isFrozen()) flags |= READONLY;

        if ((flags & READONLY) == 0) string.modifyAndClearCodeRange();

        // The whole String, starting at offset zero.
        instance.initializeStorage(context.runtime, null, string.size(), flags, string);

        return instance;
    }

    @CRuby(value = "rb_io_buffer_type_for", file = "io_buffer.c")
    @JRubyMethod(name = "for", meta = true)
    public static IRubyObject rbFor(ThreadContext context, IRubyObject self, IRubyObject _string, Block block) {
        RubyClass klass = storageClass(context, self);
        RubyString string = _string.convertToString();

        if (!block.isGiven()) {
            // A frozen snapshot, so later changes to the string don't show through the buffer.
            return forMakeInstance(context, klass, string.newFrozen(), READONLY);
        }

        return forYieldInstance(context, klass, string, block);
    }

    @CRuby(value = "io_buffer_for_yield_instance", file = "io_buffer.c")
    private static IRubyObject forYieldInstance(ThreadContext context, RubyClass klass, RubyString string, Block block) {
        RubyIOBuffer instance = null;

        try {
            instance = forMakeInstance(context, klass, string, 0);

            return block.yieldSpecific(context, instance);
        } finally {
            if (instance != null) instance.free(context);
        }
    }

    @CRuby(value = "rb_io_buffer_type_string", file = "io_buffer.c")
    @JRubyMethod(meta = true)
    public static IRubyObject string(ThreadContext context, IRubyObject self, IRubyObject _length, Block block) {
        RubyClass klass = storageClass(context, self);
        int size = toInt(context, _length);
        if (size < 0) throw argumentError(context, "negative string size (or size too big)");

        RubyString string = newString(context, new byte[size]);

        forYieldInstance(context, klass, string, block);

        return string;
    }

    @JRubyMethod(name = "map", meta = true)
    public static IRubyObject map(ThreadContext context, IRubyObject self, IRubyObject _file) {
        return map(context, self, new IRubyObject[] { _file });
    }

    private static RubyFile checkFile(ThreadContext context, IRubyObject _file) {
        RubyIO io = RubyIO.convertToIO(context, _file);

        if (!(io instanceof RubyFile)) throw typeError(context, _file, "File");

        return (RubyFile) io;
    }

    @JRubyMethod(name = "map", meta = true)
    public static IRubyObject map(ThreadContext context, IRubyObject self, IRubyObject _file, IRubyObject _size) {
        return map(context, self, new IRubyObject[] { _file, _size });
    }

    @JRubyMethod(name = "map", meta = true)
    public static IRubyObject map(ThreadContext context, IRubyObject self, IRubyObject _file, IRubyObject _size, IRubyObject _offset) {
        return map(context, self, new IRubyObject[] { _file, _size, _offset });
    }

    @CRuby(value = "io_buffer_map", file = "io_buffer.c")
    @JRubyMethod(name = "map", required = 1, optional = 3, meta = true, checkArity = false)
    public static IRubyObject map(ThreadContext context, IRubyObject self, IRubyObject[] args) {
        RubyClass klass = storageClass(context, self);
        int argc = Arity.checkArgumentCount(context, args, 1, 4);
        ioBufferExperimental(context);

        RubyFile file = checkFile(context, args[0]);
        long fileSize = file.getSize(context);

        if (fileSize <= 0) throw argumentError(context, "Invalid negative or zero file size!");
        if (fileSize > Integer.MAX_VALUE) throw argumentError(context, "File larger than address space!");

        int size = (int) fileSize;
        if (argc >= 2 && !args[1].isNil()) {
            size = extractSize(context, args[1]);
            if (size == 0) throw argumentError(context, "Size can't be zero!");
            if (size > fileSize) {
                throw argumentError(context, "Size (" + size + ") can't be larger than file size (" + fileSize + ")");
            }
        }

        // This is the file offset, not the buffer offset:
        long offset = 0;
        if (argc >= 3) {
            offset = toLong(context, args[2]);
            if (offset < 0) throw argumentError(context, "Offset (" + offset + ") can't be negative!");
            if (offset >= fileSize) {
                throw argumentError(context, "Offset (" + offset + ") can't be larger than file size (" + fileSize + ")");
            }

            if (args[1].isNil()) {
                // Decrease size if it's set from the actual file size:
                size = (int) (fileSize - offset);
            } else if (fileSize - offset < size) {
                long maximumOffset = (fileSize - size) / MAP_ALIGNMENT * MAP_ALIGNMENT;
                throw argumentError(context, "Offset (" + offset + ") can't be larger than " + maximumOffset +
                        " for requested size (" + size + ")");
            }
        }

        int flags = 0;
        if (argc >= 4) flags = extractFlags(context, args[3]);

        return storageMap(context, klass, file, size, offset, flagsForMap(context, flags));
    }

    @CRuby(value = "io_buffer_flags_for_map", file = "io_buffer.c")
    private static int flagsForMap(ThreadContext context, int flags) {
        if ((flags & INTERNAL) != 0) {
            throw argumentError(context, "IO::Buffer::INTERNAL can't be used with IO::Buffer.map!");
        }

        if ((flags & EXTERNAL) != 0) {
            throw argumentError(context, "IO::Buffer::EXTERNAL can't be used with IO::Buffer.map!");
        }

        if ((flags & MAPPING_FLAGS) == MAPPING_FLAGS) {
            throw argumentError(context, "Flags can't include both IO::Buffer::SHARED and IO::Buffer::PRIVATE!");
        }

        return flags;
    }

    @CRuby(value = "io_buffer_storage_map", file = "io_buffer.c")
    private static RubyIOBuffer storageMap(ThreadContext context, RubyClass klass, RubyFile file, int size, long offset, int flags) {
        if (offset % MAP_ALIGNMENT != 0) {
            throw argumentError(context, "Offset (" + offset + ") must be a multiple of IO::Buffer::MAP_ALIGNMENT (" +
                    MAP_ALIGNMENT + ")!");
        }

        RubyIOBuffer buffer = new RubyIOBuffer(context.runtime, klass);

        buffer.mapFile(context, file.getOpenFileChecked().fd(), size, offset, flags);

        return buffer;
    }

    @CRuby(value = "io_buffer_storage_map_file", file = "io_buffer.c")
    private void mapFile(ThreadContext context, ChannelFD descriptor, int size, long offset, int flags) {
        FileChannel.MapMode protect = FileChannel.MapMode.READ_ONLY;

        if ((flags & READONLY) != 0) {
            this.flags |= READONLY;
        } else {
            protect = FileChannel.MapMode.READ_WRITE;
        }

        if ((flags & PRIVATE) != 0) {
            this.flags |= PRIVATE;
            protect = FileChannel.MapMode.PRIVATE;
        } else {
            // This buffer refers to external buffer.
            this.flags |= EXTERNAL | SHARED;
        }

        if (descriptor.chFile == null) throw typeError(context, "Cannot map non-file resource: " + descriptor.ch);

        try {
            this.base = descriptor.chFile.map(protect, offset, size);
        } catch (IOException ioe) {
            throw Helpers.newIOErrorFromException(context.runtime, ioe);
        }

        this.size = size;
        this.flags |= MAPPED | FILE;
    }

    @CRuby(value = "io_buffer_flags_for_new", file = "io_buffer.c")
    private static int flagsForNew(ThreadContext context, int flags, int size) {
        // A null buffer has no allocation and therefore no allocation flags:
        if (size == 0) return 0;

        if ((flags & ALLOCATION_FLAGS) == 0) {
            // Mapping properties imply a mapped allocation, otherwise infer one from the size:
            flags |= (flags & MAPPING_FLAGS) != 0 ? MAPPED : flagsForSize(size);
        }

        int allocation = flags & ALLOCATION_FLAGS;

        if (allocation == ALLOCATION_FLAGS) {
            throw argumentError(context, "Flags can't include both IO::Buffer::INTERNAL and IO::Buffer::MAPPED!");
        }

        if ((flags & EXTERNAL) != 0) {
            throw argumentError(context, "IO::Buffer::EXTERNAL can't be used with IO::Buffer.new!");
        }

        if ((flags & MAPPING_FLAGS) != 0 && allocation != MAPPED) {
            throw argumentError(context, "IO::Buffer::SHARED and IO::Buffer::PRIVATE require IO::Buffer::MAPPED!");
        }

        if ((flags & MAPPING_FLAGS) == MAPPING_FLAGS) {
            throw argumentError(context, "Flags can't include both IO::Buffer::SHARED and IO::Buffer::PRIVATE!");
        }

        return flags;
    }

    @CRuby(value = "io_buffer_extract_flags", file = "io_buffer.c")
    private static int extractFlags(ThreadContext context, IRubyObject argument) {
        if (RubyNumeric.negativeInt(context, argument)) throw argumentError(context, "Flags can't be negative!");

        // Unknown flags are ignored, so any future flag exposed this way must be safe to ignore.
        return toInt(context, argument) & FLAGS_MASK;
    }

    @CRuby(value = "rb_io_buffer_initialize", file = "io_buffer.c")
    private void initialize(ThreadContext context, int size, int flags) {
        checkFrozen();
        ioBufferExperimental(context);

        flags = flagsForNew(context, flags, size);

        synchronized (this) {
            if (lockCount != 0) throw context.runtime.newBufferLockedError("Cannot initialize locked buffer!");

            releaseStorage();
            initializeStorage(context.runtime, null, size, flags, null);
        }
    }

    public void initialize(ThreadContext context, byte[] baseBytes, int size, int flags, IRubyObject source) {
        ioBufferExperimental(context);

        // An empty array leaves the buffer null, like CRuby.
        ByteBuffer base = baseBytes != null && size != 0 ? ByteBuffer.wrap(baseBytes) : null;

        initializeStorage(context.runtime, base, size, flags, source.isNil() ? null : source);
    }

    /**
     * Set up this storage. With a source (a String), base is ignored and the buffer starts at offset zero of the
     * source. Without one, base is the memory to use, or null to allocate size bytes according to flags.
     */
    @CRuby(value = "io_buffer_storage_initialize", file = "io_buffer.c")
    private void initializeStorage(Ruby runtime, ByteBuffer base, int size, int flags, IRubyObject source) {
        if (source != null) {
            base = null;
        } else if (base == null) {
            // Otherwise we don't do anything.
            if (size == 0) return;

            base = newBufferBase(runtime, size, flags);
        }

        this.base = base;
        this.offset = 0;
        this.size = size;
        // Public flags cannot change the payload's representation.
        this.flags = flags & ~SLICE;
        this.lockCount = 0;
        this.source = source;
    }

    // The JVM frees the memory once nothing refers to it.
    @CRuby(value = "io_buffer_storage_release", file = "io_buffer.c")
    private void releaseStorage() {
        base = null;
        offset = 0;
        size = 0;
        flags = 0;
        lockCount = 0;
        source = null;
    }

    static boolean warned = false;

    private static void ioBufferExperimental(ThreadContext context) {
        if (warned) return;

        warned = true;

        warnExperimental(context, "IO::Buffer is experimental and both the Ruby and native interface may change in the future!");
    }

    private static ByteBuffer newBufferBase(Ruby runtime, int size, int flags) {
        if ((flags & INTERNAL) != 0) return ByteBuffer.allocate(size);

        // SHARED and PRIVATE anonymous mappings have no JVM equivalent; both are plain direct memory.
        if ((flags & MAPPED) != 0) return ByteBuffer.allocateDirect(size);

        throw runtime.newBufferAllocationError("Could not allocate buffer!");
    }


    /**
     * The operating system's page size, as jffi reads it: sysconf(_SC_PAGESIZE) on Unix-like systems, and
     * GetSystemInfo on Windows, as CRuby does. FALLBACK_PAGE_SIZE where it can't be read.
     */
    private static int pageSize() {
        if (!RubyInstanceConfig.NATIVE_ENABLED) return FALLBACK_PAGE_SIZE;

        try {
            return validPageSize(PageManager.getInstance().pageSize());
        } catch (Throwable t) {
            // jffi's native library failed to load
            return FALLBACK_PAGE_SIZE;
        }
    }

    // A page size the operating system reported, if it's one: a power of two that fits in an int.
    private static int validPageSize(long size) {
        return size > 0 && size <= Integer.MAX_VALUE && Long.bitCount(size) == 1 ? (int) size : FALLBACK_PAGE_SIZE;
    }

    /**
     * The default buffer size: {@code setting} (RUBY_IO_BUFFER_DEFAULT_SIZE's value) where it's a positive integer,
     * or else PLATFORM_AGNOSTIC_DEFAULT_SIZE, or {@code pageSize} where that's larger.
     */
    @CRuby(value = "io_buffer_default_size", file = "io_buffer.c")
    private static int defaultSize(String setting, int pageSize) {
        if (setting != null) {
            try {
                int value = Integer.parseInt(setting.trim());
                if (value > 0) return value;
            } catch (NumberFormatException e) {
                // not an integer, so use the default
            }
        }

        return Math.max(PLATFORM_AGNOSTIC_DEFAULT_SIZE, pageSize);
    }

    @CRuby(value = "io_flags_for_size", file = "io_buffer.c")
    private static int flagsForSize(int size) {
        if (size >= PAGE_SIZE) {
            return MAPPED;
        }

        return INTERNAL;
    }

    @CRuby(value = "rb_io_buffer_inspect", file = "io_buffer.c")
    @JRubyMethod(name = "inspect")
    public IRubyObject inspect(ThreadContext context) {
        RubyString result = to_s(context);

        ByteBuffer bytes = tryGetBytes();
        if (bytes != INVALID && bytes != null) {
            // Limit the maximum size generated by inspect:
            int size = Math.min(this.size, INSPECT_HEXDUMP_MAXIMUM_SIZE);

            hexdump(result, INSPECT_HEXDUMP_WIDTH, bytes, size, 0, false);

            if (size < this.size) {
                result.cat(("\n(and " + (this.size - size) + " more bytes not printed)").getBytes());
            }
        }

        return result;
    }


    private boolean isSlice() {
        return (flags & SLICE) != 0;
    }

    // Whether this buffer owns its allocation. Slices, String-backed buffers and borrowed memory don't.
    @CRuby(value = "io_buffer_owning_p", file = "io_buffer.c")
    private boolean isOwning() {
        return !isSlice() && (flags & ALLOCATION_FLAGS) != 0;
    }

    /**
     * The bytes of this view, from index 0 to size. Follows the source chain, and checks each range against the
     * current size of its source, so a view survives its source moving and becomes valid again if the source grows
     * back. Returns {@link #INVALID} if the range does not fit, and null for a valid view with no memory.
     */
    @CRuby(value = "io_buffer_try_get_bytes", file = "io_buffer.c")
    private ByteBuffer tryGetBytes() {
        // Read once: another thread may resize this buffer while we resolve it.
        int size = this.size;
        RubyIOBuffer buffer = this;
        long offset = 0;

        while (buffer.source != null) {
            long relativeOffset = buffer.offset;

            if (buffer.source instanceof RubyString string) {
                // A String-backed buffer is rooted in its String.
                ByteList bytes = string.getByteList();
                int sourceSize = bytes.realSize();

                int length = buffer == this ? size : buffer.size;
                if (relativeOffset > sourceSize || length > sourceSize - relativeOffset) return INVALID;

                offset += relativeOffset;

                return ByteBuffer.wrap(bytes.unsafeBytes()).slice(bytes.begin() + (int) offset, size);
            }

            RubyIOBuffer sourceBuffer = (RubyIOBuffer) buffer.source;
            int sourceSize = sourceBuffer.size;

            int length = buffer == this ? size : buffer.size;
            if (relativeOffset > sourceSize || length > sourceSize - relativeOffset) return INVALID;

            offset += relativeOffset;
            buffer = sourceBuffer;
        }

        // A slice with no source can only be an uninitialized object.
        if (buffer.isSlice()) return INVALID;

        ByteBuffer base = buffer.base;
        if (base == null) return offset == 0 && size == 0 ? null : INVALID;

        // Another thread may be resizing or freeing the storage, so check against the memory itself too.
        if (offset + size > base.capacity()) return INVALID;

        // Plain storage is the common case: hand out its memory as it is.
        if (buffer == this && base.capacity() == size) return base;

        return base.slice((int) offset, size);
    }

    @CRuby(value = "io_buffer_validate", file = "io_buffer.c")
    private boolean validate() {
        return tryGetBytes() != INVALID;
    }

    @CRuby(value = "io_buffer_extract_amount", file = "io_buffer.c")
    private static int extractAmount(ThreadContext context, IRubyObject _amount) {
        if (RubyNumeric.negativeInt(context, _amount)) throw argumentError(context, "Amount can't be negative!");

        return toInt(context, _amount);
    }

    private static RubyIOBuffer castToBuffer(ThreadContext context, IRubyObject object) {
        if (!(object instanceof RubyIOBuffer buffer)) throw typeError(context, object, context.runtime.getIOBuffer());

        return buffer;
    }

    @CRuby(value = "rb_io_buffer_hexdump", file = "io_buffer.c")
    @JRubyMethod(name = "hexdump", optional = 3, checkArity = false)
    public IRubyObject hexdump(ThreadContext context, IRubyObject[] args) {
        int argc = Arity.checkArgumentCount(context, args, 0, 3);

        int offset = argc >= 1 ? extractOptionalOffset(context, args[0]) : 0;
        int length = argc >= 2 ? extractLength(context, args[1], offset) : defaultLength(context, offset);
        int width = argc >= 3 ? extractWidth(context, args[2], 1) : HEXDUMP_DEFAULT_WIDTH;

        // This may raise an exception if the offset/length is invalid:
        validateRange(context, offset, length);

        ByteBuffer bytes = tryGetBytes();
        if (bytes == INVALID || bytes == null) return context.nil;

        return hexdump(newString(context, ""), width, bytes, offset + length, offset, true);
    }

    @CRuby(value = "io_buffer_extract_width", file = "io_buffer.c")
    private static int extractWidth(ThreadContext context, IRubyObject argument, int minimum) {
        if (RubyNumeric.negativeInt(context, argument)) throw argumentError(context, "Width can't be negative!");

        long width = toLong(context, argument);
        if (width < minimum) throw argumentError(context, "Width must be at least " + minimum + "!");
        if (width > HEXDUMP_MAXIMUM_WIDTH) {
            throw argumentError(context, "Width must be at most " + HEXDUMP_MAXIMUM_WIDTH + "!");
        }

        return (int) width;
    }

    // Append a hexdump of bytes offset to length, width bytes per line. Each line after the first starts with a newline.
    @CRuby(value = "io_buffer_hexdump", file = "io_buffer.c")
    private static RubyString hexdump(RubyString string, int width, ByteBuffer base, int length, int offset, boolean first) {
        byte[] text = new byte[width];

        for (; offset < length; offset += width) {
            string.cat(String.format(first ? "0x%08x " : "\n0x%08x ", offset).getBytes());
            first = false;

            int textLength = 0;
            for (int i = 0; i < width; i += 1) {
                if (offset + i < length) {
                    int value = Byte.toUnsignedInt(base.get(offset + i));

                    text[textLength++] = value >= 32 && value < 127 ? (byte) value : (byte) '.';

                    string.cat(String.format(" %02x", value).getBytes());
                } else {
                    string.cat("   ".getBytes());
                }
            }

            string.cat(' ');
            string.cat(text, 0, textLength);
        }

        return string;
    }


    @CRuby(value = "rb_io_buffer_to_s", file = "io_buffer.c")
    @JRubyMethod(name = "to_s")
    public RubyString to_s(ThreadContext context) {
        RubyString result = newString(context, "#<");

        result.append(getMetaClass().name(context));

        // Resolve the current memory (following slice indirection) for display:
        ByteBuffer bytes = tryGetBytes();
        if (bytes == INVALID) bytes = null;

        result.cat(String.format(" %d+%d", bytes == null ? 0 : address(bytes), size).getBytes());

        if (bytes == null) result.cat(" NULL".getBytes());
        if ((flags & EXTERNAL) != 0) result.cat(" EXTERNAL".getBytes());
        if ((flags & INTERNAL) != 0) result.cat(" INTERNAL".getBytes());
        if ((flags & MAPPED) != 0) result.cat(" MAPPED".getBytes());
        if ((flags & FILE) != 0) result.cat(" FILE".getBytes());
        if ((flags & SHARED) != 0) result.cat(" SHARED".getBytes());
        if (isLocked()) result.cat(" LOCKED".getBytes());
        if ((flags & PRIVATE) != 0) result.cat(" PRIVATE".getBytes());
        if (isReadonly()) result.cat(" READONLY".getBytes());
        if (source != null) result.cat(" SLICE".getBytes());
        if (!validate()) result.cat(" INVALID".getBytes());

        return result.cat(">".getBytes());
    }

    // Stands in for CRuby's pointer: the same memory at the same offset shows the same number.
    private long address(ByteBuffer bytes) {
        if (bytes.hasArray()) return System.identityHashCode(bytes.array()) + (long) bytes.arrayOffset();

        long offset = 0;
        RubyIOBuffer buffer = this;
        while (buffer.source instanceof RubyIOBuffer sourceBuffer) {
            offset += buffer.offset;
            buffer = sourceBuffer;
        }

        return System.identityHashCode(buffer.base) + offset;
    }

    @JRubyMethod(name = "size")
    public IRubyObject size(ThreadContext context) {
        return asFixnum(context, size);
    }

    @JRubyMethod(name = "valid?")
    public IRubyObject valid_p(ThreadContext context) {
        return asBoolean(context, validate());
    }

    @CRuby(value = "rb_io_buffer_transfer", file = "io_buffer.c")
    public IRubyObject transfer(ThreadContext context) {
        checkStorage(context);

        RubyIOBuffer instance = new RubyIOBuffer(context.runtime, getMetaClass());

        synchronized (this) {
            if (lockCount != 0) throw context.runtime.newBufferLockedError("Cannot transfer ownership of locked buffer!");

            instance.base = base;
            instance.offset = offset;
            instance.size = size;
            instance.flags = flags;
            instance.source = source;

            releaseStorage();
        }

        return instance;
    }

    @CRuby(value = "rb_io_buffer_null_p", file = "io_buffer.c")
    @JRubyMethod(name = "null?")
    public IRubyObject null_p(ThreadContext context) {
        ByteBuffer bytes = tryGetBytes();

        return asBoolean(context, bytes == null || bytes == INVALID);
    }

    @JRubyMethod(name = "empty?")
    public IRubyObject empty_p(ThreadContext context) {
        return asBoolean(context, size == 0);
    }

    @JRubyMethod(name = "locked?")
    public IRubyObject locked_p(ThreadContext context) {
        return asBoolean(context, isLocked());
    }

    @CRuby(value = "io_buffer_locked", file = "io_buffer.c")
    private boolean isLocked() {
        RubyIOBuffer buffer = this;

        while (buffer.isSlice()) {
            if (buffer.source == null) return false;

            buffer = (RubyIOBuffer) buffer.source;
        }

        return buffer.lockCount > 0;
    }

    @JRubyMethod(name = "readonly?")
    public IRubyObject readonly_p(ThreadContext context) {
        return asBoolean(context, isReadonly());
    }

    // Read-only here, or through a frozen or read-only source.
    @CRuby(value = "io_buffer_readonly_p", file = "io_buffer.c")
    private boolean isReadonly() {
        RubyIOBuffer buffer = this;

        while (true) {
            if ((buffer.flags & READONLY) != 0) return true;

            IRubyObject source = buffer.source;
            if (source == null) return false;
            if (source.isFrozen()) return true;
            if (source instanceof RubyString) return false;

            buffer = (RubyIOBuffer) source;
        }
    }

    @CRuby(value = "rb_io_buffer_locked", file = "io_buffer.c")
    @JRubyMethod(name = "locked")
    public IRubyObject locked(ThreadContext context, Block block) {
        // Only lock a valid view. In particular, an invalid slice should not lock its source.
        getBufferForReading(context);

        lock(context);

        try {
            return block.yield(context, this);
        } finally {
            unlock(context);
        }
    }

    // Follow the source chain to the storage that holds the allocation's lock count.
    @CRuby(value = "io_buffer_lock_owner", file = "io_buffer.c")
    private RubyIOBuffer lockOwner(ThreadContext context) {
        RubyIOBuffer buffer = this;

        while (buffer.isSlice()) {
            if (buffer.source == null) throw context.runtime.newBufferInvalidatedError("Uninitialized slice!");

            buffer = (RubyIOBuffer) buffer.source;
        }

        return buffer;
    }

    /**
     * Take a reference-counted lock on the allocation behind this buffer. Every lock needs exactly one
     * {@link #unlock(ThreadContext)}.
     */
    @CRuby(value = "rb_io_buffer_lock", file = "io_buffer.c")
    public IRubyObject lock(ThreadContext context) {
        RubyIOBuffer owner = lockOwner(context);

        synchronized (owner) {
            if (owner.lockCount == Integer.MAX_VALUE) {
                throw context.runtime.newBufferLockedError("It's locks all the way down!");
            }

            owner.lockCount++;
        }

        return this;
    }

    @CRuby(value = "rb_io_buffer_unlock", file = "io_buffer.c")
    public IRubyObject unlock(ThreadContext context) {
        RubyIOBuffer owner = lockOwner(context);

        synchronized (owner) {
            if (owner.lockCount == 0) throw context.runtime.newBufferLockedError("Buffer not locked!");

            owner.lockCount--;
        }

        return this;
    }

    @JRubyMethod(name = "source")
    public IRubyObject source(ThreadContext context) {
        return source == null ? context.nil : source;
    }

    @JRubyMethod(name = "slice")
    public IRubyObject slice(ThreadContext context) {
        return slice(context, 0, size);
    }

    @JRubyMethod(name = "slice")
    public IRubyObject slice(ThreadContext context, IRubyObject _offset) {
        int offset = extractOptionalOffset(context, _offset);

        return slice(context, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "slice")
    public IRubyObject slice(ThreadContext context, IRubyObject _offset, IRubyObject _length) {
        int offset = extractOptionalOffset(context, _offset);

        return slice(context, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_slice", file = "io_buffer.c")
    public IRubyObject slice(ThreadContext context, int offset, int length) {
        validateRange(context, offset, length);

        RubyIOBuffer slice = newSlice(context.runtime, context.runtime.getIOBufferSlice());

        // Keep the immediate parent and an offset into its current view. Each access resolves the bytes again.
        slice.offset = offset;
        slice.size = length;
        slice.source = this;

        return slice;
    }

    // Check that length bytes from offset are inside this valid buffer.
    @CRuby(value = "io_buffer_validate_range", file = "io_buffer.c", note = "validity and range check")
    private void validateRange(ThreadContext context, int offset, int length) {
        checkRange(context, getBufferForReading(context), offset, length);
    }

    // The range check of validateRange, against memory the caller has just resolved. Its size, not this.size,
    // is what can be accessed: Ruby code or another thread may have resized the view since.
    @CRuby(value = "io_buffer_validate_range", file = "io_buffer.c", note = "range check")
    private static void checkRange(ThreadContext context, ByteBuffer buffer, int offset, int length) {
        if ((long) offset + length > buffer.capacity()) {
            throw argumentError(context, "Specified offset+length is bigger than the buffer size!");
        }
    }

    @CRuby(value = "rb_io_buffer_compare", file = "io_buffer.c")
    @JRubyMethod(name = "<=>")
    public IRubyObject op_cmp(ThreadContext context, IRubyObject other) {
        return asFixnum(context, compare(context, castToBuffer(context, other)));
    }

    private IRubyObject resize(ThreadContext context, IRubyObject size) {
        checkFrozen();

        resize(context, extractSize(context, size));

        return this;
    }

    private int compare(ThreadContext context, RubyIOBuffer other) {
        ByteBuffer base = getBufferForReading(context);
        ByteBuffer otherBase = other.getBufferForReading(context);

        if (size != other.size) return size < other.size ? -1 : 1;

        int mismatch = base.mismatch(otherBase);
        if (mismatch < 0 || mismatch >= size) return 0;

        return Integer.compare(Byte.toUnsignedInt(base.get(mismatch)), Byte.toUnsignedInt(otherBase.get(mismatch)));
    }

    @CRuby(value = "io_buffer_equal", file = "io_buffer.c")
    @JRubyMethod(name = "==")
    public IRubyObject op_equal(ThreadContext context, IRubyObject other) {
        if (!(other instanceof RubyIOBuffer otherBuffer)) return context.fals;

        return asBoolean(context, compare(context, otherBuffer) == 0);
    }

    @CRuby(value = "io_buffer_advance", file = "io_buffer.c")
    @JRubyMethod(name = "advance")
    public IRubyObject advance(ThreadContext context, IRubyObject _amount) {
        checkFrozen();

        int amount = extractAmount(context, _amount);

        // Argument conversion may call Ruby code which freezes the receiver.
        checkFrozen();

        advance(context, amount);

        return this;
    }

    // Move the start of a buffer that doesn't own its memory forward by amount bytes.
    @CRuby(value = "rb_io_buffer_advance", file = "io_buffer.c")
    public void advance(ThreadContext context, int amount) {
        if (isOwning()) throw context.runtime.newBufferAccessError("Cannot advance an owning buffer!");

        if (!validate()) throw context.runtime.newBufferInvalidatedError("Buffer has been invalidated!");

        if (amount > size) throw argumentError(context, "Advance amount exceeds buffer size!");

        if (source != null) {
            // Source-backed buffers keep an offset into their immediate source.
            offset += amount;
        } else if (base != null) {
            // Source-less borrowed buffers keep their memory directly.
            base = base.slice(amount, size - amount);
        }

        size -= amount;
    }

    @CRuby(value = "io_buffer_resize_slice", file = "io_buffer.c")
    private void resizeSlice(ThreadContext context, int size) {
        if (source == null) throw context.runtime.newBufferInvalidatedError("Uninitialized slice!");

        RubyIOBuffer sourceBuffer = (RubyIOBuffer) source;
        if (!sourceBuffer.validate()) throw context.runtime.newBufferInvalidatedError("Buffer is invalid!");

        int sourceSize = sourceBuffer.size;
        if (offset > sourceSize) throw context.runtime.newBufferInvalidatedError("Buffer is invalid!");

        // Check the requested range, not the current one, so shrinking can make the slice valid again.
        if (size > sourceSize - offset) throw argumentError(context, "Resized slice exceeds its source buffer!");

        this.size = size;
    }

    @CRuby(value = "io_buffer_storage_resize", file = "io_buffer.c")
    private void resizeStorage(ThreadContext context, int size) {
        getBufferForReading(context);

        synchronized (this) {
            if (lockCount != 0) throw context.runtime.newBufferLockedError("Cannot resize locked buffer!");

            // Checked before the empty case: a String-backed buffer has no base of its own.
            if ((flags & EXTERNAL) != 0) throw context.runtime.newBufferAccessError("Cannot resize external buffer!");

            if (base == null) {
                initializeStorage(context.runtime, null, size, flagsForSize(size), null);
                return;
            }

            if (size == 0) {
                releaseStorage();
                return;
            }

            // The JVM can't grow memory in place, so allocate and copy. CRuby keeps the type when it can
            // reallocate in place: INTERNAL buffers everywhere, and MAPPED ones with mremap (Linux).
            int flags = keepsTypeOnResize() ? this.flags : flagsForSize(size) | (this.flags & READONLY);
            ByteBuffer resized = newBufferBase(context.runtime, size, flags);

            resized.put(0, base, 0, Math.min(size, this.size));

            this.base = resized;
            this.size = size;
            this.flags = flags;
        }
    }

    @CRuby(value = "rb_io_buffer_resize", file = "io_buffer.c")
    // CRuby resizes MAPPED buffers with mremap where it exists.
    private static final boolean MREMAP_AVAILABLE = org.jruby.platform.Platform.IS_LINUX;

    @CRuby(value = "rb_io_buffer_resize", file = "io_buffer.c", note = "realloc and mremap cases")
    private boolean keepsTypeOnResize() {
        if ((flags & INTERNAL) != 0) return true;

        return (flags & MAPPED) != 0 && MREMAP_AVAILABLE;
    }

    public void resize(ThreadContext context, int size) {
        if (isSlice()) {
            resizeSlice(context, size);
        } else {
            resizeStorage(context, size);
        }
    }

    // Allocation lifecycle operations need Storage.
    @CRuby(value = "io_buffer_storage_from_view", file = "io_buffer.c")
    private void checkStorage(ThreadContext context) {
        if (isSlice()) throw context.runtime.newBufferAccessError("Slice does not manage an allocation!");
    }

    /**
     * Release the only lock of a buffer made by {@link #newBufferLocked(ThreadContext, ByteBuffer, int, int)} and
     * free it, so nothing can reach the borrowed memory afterwards.
     */
    @CRuby(value = "rb_io_buffer_free_locked", file = "io_buffer.c")
    public IRubyObject freeLocked(ThreadContext context) {
        checkStorage(context);

        synchronized (this) {
            int count = lockCount;

            // Release first, so the borrowed memory is unreachable even if a hook left a lock behind.
            releaseStorage();

            if (count != 1) throw new IllegalStateException("expected lock count 1, got " + count);
        }

        return this;
    }

    @CRuby(value = "rb_io_buffer_initialize_copy", file = "io_buffer.c")
    private IRubyObject initializeCopy(ThreadContext context, RubyIOBuffer other) {
        if (this == other) return this;

        checkFrozen();
        other.lock(context);
        try {
            ByteBuffer otherBytes = other.getBufferForReading(context);
            int size = otherBytes.capacity();

            synchronized (this) {
                if (lockCount != 0) throw context.runtime.newBufferLockedError("Cannot initialize locked buffer!");

                releaseStorage();
                initializeStorage(context.runtime, null, size, flagsForSize(size), null);
            }

            if (size != 0) base.put(0, otherBytes, 0, size);
        } finally {
            other.unlock(context);
        }

        return this;
    }

    @CRuby(value = "io_buffer_slice_initialize", file = "io_buffer.c")
    private IRubyObject initializeSlice(ThreadContext context, IRubyObject[] args) {
        checkFrozen();
        Arity.checkArgumentCount(context, args, 1, 3);

        if (source != null) throw runtimeError(context, "Slice is already initialized!");

        RubyIOBuffer parent = castToBuffer(context, args[0]);
        int offset = args.length >= 2 ? extractOptionalOffset(context, args[1]) : 0;
        int length = args.length >= 3 ?
                parent.extractLength(context, args[2], offset) :
                parent.defaultLength(context, offset);
        parent.validateRange(context, offset, length);

        // Argument conversion may call Ruby code which initializes the receiver.
        if (source != null) throw runtimeError(context, "Slice is already initialized!");

        this.offset = offset;
        this.size = length;
        this.source = parent;

        return this;
    }

    @CRuby(value = "io_buffer_slice_initialize_copy", file = "io_buffer.c")
    private IRubyObject initializeSliceCopy(ThreadContext context, IRubyObject other) {
        if (this == other) return this;

        checkFrozen();

        RubyIOBuffer original = castToBuffer(context, other);
        if (!original.isSlice()) throw typeError(context, "Expected IO::Buffer::Slice!");
        if (source != null) throw runtimeError(context, "Slice is already initialized!");

        this.offset = original.offset;
        this.size = original.size;
        this.flags = original.flags;
        this.source = original.source;

        return this;
    }

    /** IO::Buffer::Storage's methods: allocation management and its predicates. */
    public static class Storage {
        @JRubyMethod(name = "initialize")
        public static IRubyObject initialize(ThreadContext context, IRubyObject self) {
            ((RubyIOBuffer) self).initialize(context, DEFAULT_SIZE, 0);
            return self;
        }

        @JRubyMethod(name = "initialize")
        public static IRubyObject initialize(ThreadContext context, IRubyObject self, IRubyObject size) {
            ((RubyIOBuffer) self).initialize(context, extractSize(context, size), 0);
            return self;
        }

        @JRubyMethod(name = "initialize")
        public static IRubyObject initialize(ThreadContext context, IRubyObject self, IRubyObject size, IRubyObject flags) {
            ((RubyIOBuffer) self).initialize(context, extractSize(context, size), extractFlags(context, flags));
            return self;
        }

        @JRubyMethod(name = "initialize_copy")
        public static IRubyObject initialize_copy(ThreadContext context, IRubyObject self, IRubyObject other) {
            return ((RubyIOBuffer) self).initializeCopy(context, castToBuffer(context, other));
        }

        @JRubyMethod(name = "external?")
        public static IRubyObject external_p(ThreadContext context, IRubyObject self) {
            return asBoolean(context, (((RubyIOBuffer) self).flags & EXTERNAL) != 0);
        }

        @JRubyMethod(name = "internal?")
        public static IRubyObject internal_p(ThreadContext context, IRubyObject self) {
            return asBoolean(context, (((RubyIOBuffer) self).flags & INTERNAL) != 0);
        }

        @JRubyMethod(name = "mapped?")
        public static IRubyObject mapped_p(ThreadContext context, IRubyObject self) {
            return asBoolean(context, (((RubyIOBuffer) self).flags & MAPPED) != 0);
        }

        @JRubyMethod(name = "shared?")
        public static IRubyObject shared_p(ThreadContext context, IRubyObject self) {
            return asBoolean(context, (((RubyIOBuffer) self).flags & SHARED) != 0);
        }

        @JRubyMethod(name = "private?")
        public static IRubyObject private_p(ThreadContext context, IRubyObject self) {
            return asBoolean(context, (((RubyIOBuffer) self).flags & PRIVATE) != 0);
        }

        @JRubyMethod(name = "resize")
        public static IRubyObject resize(ThreadContext context, IRubyObject self, IRubyObject size) {
            return ((RubyIOBuffer) self).resize(context, size);
        }

        @JRubyMethod(name = "free")
        public static IRubyObject free(ThreadContext context, IRubyObject self) {
            ((RubyIOBuffer) self).checkFrozen();
            return ((RubyIOBuffer) self).free(context);
        }

        @JRubyMethod(name = "transfer")
        public static IRubyObject transfer(ThreadContext context, IRubyObject self) {
            ((RubyIOBuffer) self).checkFrozen();
            return ((RubyIOBuffer) self).transfer(context);
        }
    }

    /** IO::Buffer::Slice's methods: a view relative to its parent. */
    public static class Slice {
        @JRubyMethod(name = "initialize", required = 1, optional = 2, checkArity = false)
        public static IRubyObject initialize(ThreadContext context, IRubyObject self, IRubyObject[] args) {
            return ((RubyIOBuffer) self).initializeSlice(context, args);
        }

        @JRubyMethod(name = "initialize_copy")
        public static IRubyObject initialize_copy(ThreadContext context, IRubyObject self, IRubyObject other) {
            return ((RubyIOBuffer) self).initializeSliceCopy(context, other);
        }

        @JRubyMethod(name = "resize")
        public static IRubyObject resize(ThreadContext context, IRubyObject self, IRubyObject size) {
            return ((RubyIOBuffer) self).resize(context, size);
        }
    }

    @CRuby(value = "io_buffer_memmove", file = "io_buffer.c", note = "range checks")
    private static void validateCopyRange(ThreadContext context, ByteBuffer destBuffer, int offset, int sourceOffset,
                                          int sourceSize, int length) {
        checkRange(context, destBuffer, offset, length);

        if ((long) sourceOffset + length > sourceSize) {
            throw argumentError(context, "The computed source range exceeds the size of the source buffer!");
        }
    }

    @JRubyMethod(name = "clear")
    public IRubyObject clear(ThreadContext context) {
        return clear(context, 0, 0, size);
    }

    @JRubyMethod(name = "clear")
    public IRubyObject clear(ThreadContext context, IRubyObject value) {
        return clear(context, toInt(context, value), 0, size);
    }

    @JRubyMethod(name = "clear")
    public IRubyObject clear(ThreadContext context, IRubyObject _value, IRubyObject _offset) {
        int value = toInt(context, _value);
        int offset = extractOptionalOffset(context, _offset);

        return clear(context, value, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "clear")
    public IRubyObject clear(ThreadContext context, IRubyObject _value, IRubyObject _offset, IRubyObject _length) {
        int value = toInt(context, _value);
        int offset = extractOptionalOffset(context, _offset);

        return clear(context, value, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_clear", file = "io_buffer.c")
    private IRubyObject clear(ThreadContext context, int value, int offset, int length) {
        checkFrozen();
        ByteBuffer buffer = getBufferForWriting(context);
        checkRange(context, buffer, offset, length);

        for (int i = offset; i < offset + length; i++) buffer.put(i, (byte) value);

        return this;
    }

    @CRuby(value = "io_buffer_get_bytes_for_writing", file = "io_buffer.c")
    private ByteBuffer getBufferForWriting(ThreadContext context) {
        checkFrozen();

        if (isReadonly()) throw context.runtime.newBufferAccessError("Buffer is not writable!");

        ByteBuffer bytes = tryGetBytes();
        if (bytes == INVALID) throw context.runtime.newBufferInvalidatedError("Buffer is invalid!");

        return bytes == null ? EMPTY_BASE : bytes;
    }

    @CRuby(value = "io_buffer_get_bytes_for_reading", file = "io_buffer.c")
    private ByteBuffer getBufferForReading(ThreadContext context) {
        ByteBuffer bytes = tryGetBytes();
        if (bytes == INVALID) throw context.runtime.newBufferInvalidatedError("Buffer has been invalidated!");

        return bytes == null ? EMPTY_BASE : bytes;
    }

    @CRuby(value = "rb_io_buffer_free", file = "io_buffer.c")
    public IRubyObject free(ThreadContext context) {
        checkStorage(context);

        synchronized (this) {
            if (lockCount != 0) throw context.runtime.newBufferLockedError("Buffer is locked!");

            releaseStorage();
        }

        return this;
    }

    @JRubyMethod(name = "bit_count")
    public IRubyObject bit_count(ThreadContext context) {
        return bitCount(context, 0, size);
    }

    @JRubyMethod(name = "bit_count")
    public IRubyObject bit_count(ThreadContext context, IRubyObject _offset) {
        int offset = extractOptionalOffset(context, _offset);

        return bitCount(context, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "bit_count")
    public IRubyObject bit_count(ThreadContext context, IRubyObject _offset, IRubyObject _length) {
        int offset = extractOptionalOffset(context, _offset);

        return bitCount(context, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "io_buffer_bit_count", file = "io_buffer.c")
    private IRubyObject bitCount(ThreadContext context, int offset, int length) {
        ByteBuffer base = getBufferForReading(context);
        checkRange(context, base, offset, length);

        int end = offset + length;
        long count = 0;

        // Eight bytes at a time, then the rest one by one:
        int i = offset;
        for (; i + 8 <= end; i += 8) count += Long.bitCount(base.getLong(i));
        for (; i < end; i++) count += Integer.bitCount(Byte.toUnsignedInt(base.get(i)));

        return asFixnum(context, count);
    }

    @JRubyMethod(name = "size_of", meta = true)
    public static IRubyObject size_of(ThreadContext context, IRubyObject self, IRubyObject dataType) {
        long total;
        if (dataType instanceof RubyArray array) {
            total = 0;
            int size = array.size();
            for (int i = 0; i < size; i++) {
                IRubyObject elt = array.eltOk(i);
                total += getDataType(elt).size;
            }
        } else {
            total = getDataType(dataType).size;
        }

        return asFixnum(context, total);
    }

    private boolean isBigEndian() {
        return (flags & BIG_ENDIAN) == BIG_ENDIAN;
    }

    private boolean isLittleEndian() {
        return (flags & LITTLE_ENDIAN) == LITTLE_ENDIAN;
    }

    private boolean isHostEndian() {
        return (flags & (BIG_ENDIAN | LITTLE_ENDIAN)) == HOST_ENDIAN;
    }

    private static DataType getDataType(IRubyObject dataType) {
        return DataType.valueOf(RubySymbol.objectToSymbolString(dataType));
    }

    private static byte readByte(ThreadContext context, ByteBuffer buffer, int offset) {
        return buffer.get(offset);
    }

    private static int readUnsignedByte(ThreadContext context, ByteBuffer buffer, int offset) {
        return Byte.toUnsignedInt(buffer.get(offset));
    }

    private static void writeByte(ThreadContext context, ByteBuffer buffer, int offset, byte value) {
        buffer.put(offset, (byte) value);
    }

    private static void writeUnsignedByte(ThreadContext context, ByteBuffer buffer, int offset, int value) {
        buffer.put(offset, (byte) value);
    }

    private static short readShort(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        short s = buffer.getShort(offset);

        if (order == ByteOrder.BIG_ENDIAN) return s;

        return Short.reverseBytes(s);
    }

    private static int readUnsignedShort(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        return Short.toUnsignedInt(readShort(context, buffer, offset, order));
    }

    private static void writeShort(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, short value) {
        if (order == ByteOrder.BIG_ENDIAN) {
            buffer.putShort(offset, value);
            return;
        }

        buffer.putShort(offset, Short.reverseBytes(value));
    }

    private static void writeUnsignedShort(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, int value) {
        writeShort(context, buffer, offset, order, (short) value);
    }

    private static int readInt(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        int i = buffer.getInt(offset);

        if (order == ByteOrder.BIG_ENDIAN) return i;

        return Integer.reverseBytes(i);
    }

    private static long readUnsignedInt(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        return Integer.toUnsignedLong(readInt(context, buffer, offset, order));
    }

    private static void writeInt(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, int value) {
        if (order == ByteOrder.BIG_ENDIAN) {
            buffer.putInt(offset, value);
            return;
        }

        buffer.putInt(offset, Integer.reverseBytes(value));
    }

    private static void writeUnsignedInt(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, long value) {
        writeInt(context, buffer, offset, order, (int) value);
    }

    private static long readLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        long l = buffer.getLong(offset);

        if (order == ByteOrder.BIG_ENDIAN) return l;

        return Long.reverseBytes(l);
    }

    private static BigInteger readUnsignedLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        long l = readLong(context, buffer, offset, order);
        if (l > 0L) return BigInteger.valueOf(l);

        byte[] bytes = new byte[8];
        for (int i = 7; i >= 0; i--) {
            bytes[i] = (byte)(l & 0xFF);
            l >>= 8;
        }

        return new BigInteger(1, bytes);
    }

    private static void writeLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, long value) {
        if (order == ByteOrder.BIG_ENDIAN) {
            buffer.putLong(offset, value);
            return;
        }

        buffer.putLong(offset, Long.reverseBytes(value));
    }

    private static BigInteger readLongLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        if (order == ByteOrder.BIG_ENDIAN) {
            // Read 16 bytes (big-endian)
            byte[] bytes = new byte[16];
            for (int i = 0; i < 16; i++) {
                bytes[i] = buffer.get(offset + i);
            }

            return new BigInteger(bytes);
        }

        byte[] bytes = new byte[16];
        for (int i = 0; i < 16; i++) {
            bytes[15 - i] = buffer.get(offset + i);
        }

        return new BigInteger(bytes);
    }

    private static BigInteger readUnsignedLongLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        // Read 16 bytes (big-endian)
        byte[] bytes = new byte[16];
        buffer.get(offset, bytes);

        if (order == ByteOrder.LITTLE_ENDIAN) {
            reverseBytes(bytes);
        }

        return new BigInteger(1, bytes);
    }

    private static byte[] reverseBytes(byte[] bytes) {
        for (int i = 0; i < bytes.length / 2; i++) {
            byte tmp = bytes[i];
            bytes[i] = bytes[bytes.length - i - 1];
            bytes[bytes.length - i - 1] = tmp;
        }
        return bytes;
    }

    private static void writeUnsignedLongLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, BigInteger value) {
        if (value.signum() < 0) {
            throw argumentError(context, "Value must be non-negative");
        }
        if (value.bitLength() > 128) {
            throw argumentError(context, "Value exceeds 128 bits");
        }

        writeLongLongBytes(buffer, offset, order, value.signum(), value.toByteArray());
    }

    private static void writeLongLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, BigInteger value) {
        if (value.compareTo(MIN_S128) < 0 || value.compareTo(MAX_S128) > 0) {
            throw argumentError(context, "Value exceeds signed 128-bit range");
        }

        writeLongLongBytes(buffer, offset, order, value.signum(), value.toByteArray());
    }

    private static void writeLongLongBytes(ByteBuffer buffer, int offset, ByteOrder order, int signum, byte[] bytes) {
        // Convert to byte array (big-endian, two's complement)
        int byteLength = bytes.length;
        int paddingNeeded = 16 - byteLength;

        // Sign-extend padding byte if needed
        byte paddingByte = (signum < 0) ? (byte) 0xFF : (byte) 0x00;

        if (order == ByteOrder.BIG_ENDIAN) {// Validate the value fits in 128 bits (signed range)
            if (byteLength <= 16) {
                writePadding(buffer, offset, paddingNeeded, paddingByte);
                buffer.put(offset + paddingNeeded, bytes);
            } else {
                // drop sign byte
                buffer.put(offset, bytes, 1, bytes.length - 1);
            }
            return;
        }

        reverseBytes(bytes);
        if (byteLength <= 16) {
            buffer.put(offset, bytes);
            writePadding(buffer, offset + byteLength, paddingNeeded, paddingByte);
        } else {
            // drop sign byte
            buffer.put(offset, bytes, 0, 16);
        }
    }

    private static void writePadding(ByteBuffer buffer, int offset, int paddingNeeded, byte paddingByte) {
        for (int i = 0; i < paddingNeeded; i++) {
            buffer.put(offset + i, paddingByte);
        }
    }

    private static void writeUnsignedLong(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, long value) {
        writeLong(context, buffer, offset, order, value);
    }

    private static float readFloat(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        float f = buffer.getFloat(offset);

        if (order == ByteOrder.BIG_ENDIAN) return f;

        return Float.intBitsToFloat(Integer.reverseBytes(Float.floatToIntBits(f)));
    }

    private static void writeFloat(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, float value) {
        if (order == ByteOrder.BIG_ENDIAN) {
            buffer.putFloat(offset, value);
            return;
        }

        buffer.putFloat(offset, Float.intBitsToFloat(Integer.reverseBytes(Float.floatToIntBits(value))));
    }

    private static double readDouble(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order) {
        double f = buffer.getDouble(offset);

        if (order == ByteOrder.BIG_ENDIAN) return f;

        return Double.longBitsToDouble(Long.reverseBytes(Double.doubleToLongBits(f)));
    }

    private static void writeDouble(ThreadContext context, ByteBuffer buffer, int offset, ByteOrder order, double value) {
        if (order == ByteOrder.BIG_ENDIAN) {
            buffer.putDouble(offset, value);
            return;
        }

        buffer.putDouble(offset, Double.longBitsToDouble(Long.reverseBytes(Double.doubleToLongBits(value))));
    }

    private static IRubyObject wrap(ThreadContext context, long value) {
        return asFixnum(context, value);
    }

    private static IRubyObject wrap(ThreadContext context, BigInteger value) {
        return RubyBignum.newBignum(context.runtime, value);
    }

    private static IRubyObject wrap(ThreadContext context, double value) {
        return asFloat(context, value);
    }

    private static double unwrapDouble(ThreadContext context, IRubyObject value) {
        return value.convertToFloat().asDouble(context);
    }

    private static long unwrapUnsignedLong(IRubyObject value) {
        return RubyNumeric.num2ulong(value);
    }

    private static BigInteger unwrapUnsignedLongLong(ThreadContext context, IRubyObject value) {
        return value.convertToInteger().asBigInteger(context);
    }

    @JRubyMethod(name = "get_value")
    public IRubyObject get_value(ThreadContext context, IRubyObject type, IRubyObject _offset) {
        ByteBuffer buffer = getBufferForReading(context);

        DataType dataType = getDataType(type);
        int offset = toInt(context, _offset);

        return getValue(context, buffer, buffer.capacity(), dataType, offset);
    }

    private static IRubyObject getValue(ThreadContext context, ByteBuffer buffer, int size, DataType dataType, int offset) {
        if (offset < 0) throw argumentError(context, "Offset can't be negative!");
        if (offset == size || size - dataType.size < offset) throw argumentError(context, "Type extends beyond end of buffer! (offset=" + offset + " > size=" + size + ")");

        switch (dataType) {
            case S8:
                return wrap(context, readByte(context, buffer, offset));
            case U8:
                return wrap(context, readUnsignedByte(context, buffer, offset));
            case u16:
                return wrap(context, readUnsignedShort(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case U16:
                return wrap(context, readUnsignedShort(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case s16:
                return wrap(context, readShort(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case S16:
                return wrap(context, readShort(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case u32:
                return wrap(context, readUnsignedInt(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case U32:
                return wrap(context, readUnsignedInt(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case s32:
                return wrap(context, readInt(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case S32:
                return wrap(context, readInt(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case u64:
                return wrap(context, readUnsignedLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case U64:
                return wrap(context, readUnsignedLong(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case s64:
                return wrap(context, readLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case S64:
                return wrap(context, readLong(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case u128:
                return wrap(context, readUnsignedLongLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case U128:
                return wrap(context, readUnsignedLongLong(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case s128:
                return wrap(context, readLongLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case S128:
                return wrap(context, readLongLong(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case f32:
                return wrap(context, readFloat(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case F32:
                return wrap(context, readFloat(context, buffer, offset, ByteOrder.BIG_ENDIAN));
            case f64:
                return wrap(context, readDouble(context, buffer, offset, ByteOrder.LITTLE_ENDIAN));
            case F64:
                return wrap(context, readDouble(context, buffer, offset, ByteOrder.BIG_ENDIAN));
        }

        throw argumentError(context, "Unknown data_type: " + dataType); // should never happen
    }

    @JRubyMethod(name = "get_values")
    public IRubyObject get_values(ThreadContext context, IRubyObject dataTypes, IRubyObject _offset) {
        int offset = toInt(context, _offset);
        ByteBuffer buffer = getBufferForReading(context);
        int size = buffer.capacity();

        if (!(dataTypes instanceof RubyArray dataTypesArray)) {
            throw argumentError(context, "Argument data_types should be an array!");
        }

        int dataTypesSize = dataTypesArray.size();
        var values = allocArray(context, dataTypesSize);

        for (long i = 0; i < dataTypesSize; i++) {
            IRubyObject type = dataTypesArray.eltOk(i);
            DataType dataType = getDataType(type);
            IRubyObject value = getValue(context, buffer, size, dataType, offset);

            offset += dataType.size;

            values.append(context, value);
        }

        return values;
    }

    @JRubyMethod(name = "each")
    public IRubyObject each(ThreadContext context, IRubyObject _dataType, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each", _dataType);

        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);

        return each(context, buffer, dataType, 0, defaultCount(context, buffer, dataType, 0), block);
    }

    @JRubyMethod(name = "each")
    public IRubyObject each(ThreadContext context, IRubyObject _dataType, IRubyObject _offset, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each", Helpers.arrayOf(_dataType, _offset));

        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);
        int offset = toInt(context, _offset);

        return each(context, buffer, dataType, offset, defaultCount(context, buffer, dataType, offset), block);
    }

    @JRubyMethod(name = "each")
    public IRubyObject each(ThreadContext context, IRubyObject _dataType, IRubyObject _offset, IRubyObject _count, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each", Helpers.arrayOf(_dataType, _offset, _count));

        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);
        int offset = toInt(context, _offset);
        int count = toInt(context, _count);

        return each(context, buffer, dataType, offset, count, block);
    }

    // The number of whole values from offset to the end of the resolved memory.
    @CRuby(value = "io_buffer_extract_offset_count", file = "io_buffer.c", note = "default count")
    private static int defaultCount(ThreadContext context, ByteBuffer buffer, DataType dataType, int offset) {
        if (offset > buffer.capacity()) throw argumentError(context, "The given offset is bigger than the buffer size!");

        return (buffer.capacity() - offset) / dataType.size;
    }

    private IRubyObject each(ThreadContext context, ByteBuffer buffer, DataType dataType, int offset, int count, Block block) {
        // Lock so free, resize and transfer can't release or replace the memory while the block runs.
        lock(context);
        try {
            for (int i = 0 ; i < count; i++) {
                int currentOffset = offset;
                IRubyObject value = getValue(context, buffer, buffer.capacity(), dataType, offset);
                offset += dataType.size;
                block.yieldSpecific(context, asFixnum(context, currentOffset), value);
            }
        } finally {
            unlock(context);
        }

        return this;
    }

    @JRubyMethod(name = "values")
    public IRubyObject values(ThreadContext context, IRubyObject _dataType) {
        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);

        return values(context, buffer, dataType, 0, defaultCount(context, buffer, dataType, 0));
    }

    @JRubyMethod(name = "values")
    public IRubyObject values(ThreadContext context, IRubyObject _dataType, IRubyObject _offset) {
        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);
        int offset = toInt(context, _offset);

        return values(context, buffer, dataType, offset, defaultCount(context, buffer, dataType, offset));
    }

    @JRubyMethod(name = "values")
    public IRubyObject values(ThreadContext context, IRubyObject _dataType, IRubyObject _offset, IRubyObject _count) {
        ByteBuffer buffer = getBufferForReading(context);
        DataType dataType = getDataType(_dataType);
        int offset = toInt(context, _offset);
        int count = toInt(context, _count);

        return values(context, buffer, dataType, offset, count);
    }

    private RubyArray values(ThreadContext context, ByteBuffer buffer, DataType dataType, int offset, int count) {
        var values = allocArray(context, count);

        for (int i = 0 ; i < count; i++) {
            IRubyObject value = getValue(context, buffer, buffer.capacity(), dataType, offset);
            offset += dataType.size;
            values.push(context, value);
        }

        return values;
    }

    @JRubyMethod(name = "each_byte")
    public IRubyObject each_byte(ThreadContext context, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each_byte");

        ByteBuffer buffer = getBufferForReading(context);

        return eachByte(context, buffer, 0, size, block);
    }

    @JRubyMethod(name = "each_byte")
    public IRubyObject each_byte(ThreadContext context, IRubyObject _offset, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each_byte", Helpers.arrayOf(_offset));

        ByteBuffer buffer = getBufferForReading(context);
        int offset = toInt(context, _offset);

        return eachByte(context, buffer, offset, size - offset, block);
    }

    @JRubyMethod(name = "each_byte")
    public IRubyObject each_byte(ThreadContext context, IRubyObject _offset, IRubyObject _count, Block block) {
        if (!block.isGiven()) return RubyEnumerator.enumeratorize(context.runtime, this, "each_byte", Helpers.arrayOf(_offset, _count));

        ByteBuffer buffer = getBufferForReading(context);
        int offset = toInt(context, _offset);
        int count = toInt(context, _count);

        return eachByte(context, buffer, offset, count, block);
    }

    @CRuby(value = "io_buffer_each_byte", file = "io_buffer.c")
    private IRubyObject eachByte(ThreadContext context, ByteBuffer buffer, int offset, int count, Block block) {
        if (offset < 0) throw argumentError(context, "Offset can't be negative!");
        if ((long) offset + count > buffer.capacity()) {
            throw argumentError(context, "Specified offset+count is bigger than the buffer size!");
        }

        // Lock so free, resize and transfer can't release or replace the memory while the block runs.
        lock(context);
        try {
            for (int i = 0 ; i < count; i++) {
                IRubyObject value = wrap(context, readByte(context, buffer, offset + i));
                block.yieldSpecific(context, value);
            }
        } finally {
            unlock(context);
        }

        return this;
    }

    private static void setValue(ThreadContext context, ByteBuffer buffer, int size, DataType dataType, int offset, IRubyObject value) {
        if (offset < 0) throw argumentError(context, "Offset can't be negative!");
        if (size == 0) throw argumentError(context, "Size can't be zero!");
        if (offset == size || size - dataType.size < offset) throw argumentError(context, "Specified offset+length is bigger than the buffer size!");

        switch (dataType) {
            case S8:
                writeByte(context, buffer, offset, (byte) toLong(context, value));
                return;
            case U8:
                writeUnsignedByte(context, buffer, offset, (int) toLong(context, value));
                return;
            case u16:
                writeUnsignedShort(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, (int) toLong(context, value));
                return;
            case U16:
                writeUnsignedShort(context, buffer, offset, ByteOrder.BIG_ENDIAN, (int) toLong(context, value));
                return;
            case s16:
                writeShort(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, (short) toLong(context, value));
                return;
            case S16:
                writeShort(context, buffer, offset, ByteOrder.BIG_ENDIAN, (short) toLong(context, value));
                return;
            case u32:
                writeUnsignedInt(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, toLong(context, value));
                return;
            case U32:
                writeUnsignedInt(context, buffer, offset, ByteOrder.BIG_ENDIAN, toLong(context, value));
                return;
            case s32:
                writeInt(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, (int) toLong(context, value));
                return;
            case S32:
                writeInt(context, buffer, offset, ByteOrder.BIG_ENDIAN, (int) toLong(context, value));
                return;
            case u64:
                writeUnsignedLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, unwrapUnsignedLong(value));
                return;
            case U64:
                writeUnsignedLong(context, buffer, offset, ByteOrder.BIG_ENDIAN, unwrapUnsignedLong(value));
                return;
            case s64:
                writeLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, toLong(context, value));
                return;
            case S64:
                writeLong(context, buffer, offset, ByteOrder.BIG_ENDIAN, toLong(context, value));
                return;
            case u128:
                writeUnsignedLongLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, unwrapUnsignedLongLong(context, value));
                return;
            case U128:
                writeUnsignedLongLong(context, buffer, offset, ByteOrder.BIG_ENDIAN, unwrapUnsignedLongLong(context, value));
                return;
            case s128:
                writeLongLong(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, toLongLong(context, value));
                return;
            case S128:
                writeLongLong(context, buffer, offset, ByteOrder.BIG_ENDIAN, toLongLong(context, value));
                return;
            case f32:
                writeFloat(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, (float) unwrapDouble(context, value));
                return;
            case F32:
                writeFloat(context, buffer, offset, ByteOrder.BIG_ENDIAN, (float) unwrapDouble(context, value));
                return;
            case f64:
                writeDouble(context, buffer, offset, ByteOrder.LITTLE_ENDIAN, unwrapDouble(context, value));
                return;
            case F64:
                writeDouble(context, buffer, offset, ByteOrder.BIG_ENDIAN, unwrapDouble(context, value));
                return;
        }

        throw argumentError(context, "Unknown data_type: " + dataType); // should never happen
    }

    @JRubyMethod(name = "set_value")
    public IRubyObject set_value(ThreadContext context, IRubyObject _dataType, IRubyObject _offset, IRubyObject _value) {
        ByteBuffer buffer = getBufferForWriting(context);

        DataType dataType = getDataType(_dataType);
        int offset = toInt(context, _offset);

        setValue(context, buffer, buffer.capacity(), dataType, offset, _value);

        return asFixnum(context, offset + dataType.size);
    }

    @JRubyMethod(name = "set_values")
    public IRubyObject set_values(ThreadContext context, IRubyObject _dataTypes, IRubyObject _offset, IRubyObject _values) {
        int offset = toInt(context, _offset);
        ByteBuffer buffer = getBufferForWriting(context);
        int size = buffer.capacity();

        if (!(_dataTypes instanceof RubyArray dataTypes)) {
            throw argumentError(context, "Argument data_types should be an array!");
        }

        if (!(_values instanceof RubyArray values)) {
            throw argumentError(context, "Argument values should be an array!");
        }

        if (dataTypes.size() != values.size()) {
            throw argumentError(context, "Argument data_types and values should have the same length!");
        }

        int dataTypesSize = dataTypes.size();

        for (long i = 0; i < dataTypesSize; i++) {
            IRubyObject type = dataTypes.eltOk(i);
            DataType dataType = getDataType(type);
            IRubyObject value = values.eltOk(i);

            setValue(context, buffer, size, dataType, offset, value);

            offset += dataType.size;
        }

        return asFixnum(context, offset);
    }

    @JRubyMethod(name = "copy")
    public IRubyObject copy(ThreadContext context, IRubyObject source) {
        return copyFrom(context, castToBuffer(context, source), null, null, null);
    }

    @JRubyMethod(name = "copy")
    public IRubyObject copy(ThreadContext context, IRubyObject source, IRubyObject _offset) {
        return copyFrom(context, castToBuffer(context, source), _offset, null, null);
    }

    @JRubyMethod(name = "copy")
    public IRubyObject copy(ThreadContext context, IRubyObject source, IRubyObject _offset, IRubyObject _length) {
        return copyFrom(context, castToBuffer(context, source), _offset, _length, null);
    }

    @JRubyMethod(name = "copy", required = 1, optional = 3, checkArity = false)
    public IRubyObject copy(ThreadContext context, IRubyObject[] args) {
        Arity.checkArgumentCount(context, args, 1, 4);

        switch (args.length) {
            case 1:
                return copy(context, args[0]);
            case 2:
                return copy(context, args[0], args[1]);
            case 3:
                return copy(context, args[0], args[1], args[2]);
            case 4:
                return copy(context, args[0], args[1], args[2], args[3]);
        }

        return context.nil;
    }

    public IRubyObject copy(ThreadContext context, IRubyObject source, IRubyObject _offset, IRubyObject _length, IRubyObject _sourceOffset) {
        return copyFrom(context, castToBuffer(context, source), _offset, _length, _sourceOffset);
    }

    public IRubyObject copy(ThreadContext context, RubyIOBuffer source, int offset, int length, int sourceOffset) {
        return copyFrom(context, source, asFixnum(context, offset), asFixnum(context, length), asFixnum(context, sourceOffset));
    }

    public IRubyObject copy(ThreadContext context, RubyString source, int offset, int length, int sourceOffset) {
        return setString(context, source, asFixnum(context, offset), asFixnum(context, length), asFixnum(context, sourceOffset));
    }

    // Arguments that were not given are null.
    @CRuby(value = "io_buffer_copy", file = "io_buffer.c", note = "argument extraction, without locking the source")
    private IRubyObject copyFrom(ThreadContext context, RubyIOBuffer source, IRubyObject _offset, IRubyObject _length,
                                 IRubyObject _sourceOffset) {
        ByteBuffer sourceBuffer = source.getBufferForReading(context);
        int sourceSize = sourceBuffer.capacity();
        int offset = _offset == null ? 0 : extractOffset(context, _offset);
        int sourceOffset = extractSourceOffset(context, _sourceOffset, sourceSize);
        int length = extractCopyLength(context, _length, sourceSize, sourceOffset);

        bufferCopy(context, offset, sourceBuffer, sourceOffset, sourceSize, length);

        return asFixnum(context, length);
    }

    @CRuby(value = "io_buffer_extract_copy_arguments", file = "io_buffer.c", note = "source offset")
    private static int extractSourceOffset(ThreadContext context, IRubyObject _sourceOffset, int sourceSize) {
        if (_sourceOffset == null) return 0;

        int sourceOffset = extractOffset(context, _sourceOffset);

        if (sourceOffset > sourceSize) {
            throw argumentError(context, "The given source offset is bigger than the source itself!");
        }

        return sourceOffset;
    }

    // A missing or nil length copies the rest of the source.
    @CRuby(value = "io_buffer_extract_copy_arguments", file = "io_buffer.c", note = "length")
    private static int extractCopyLength(ThreadContext context, IRubyObject _length, int sourceSize, int sourceOffset) {
        if (_length == null || _length.isNil()) return sourceSize - sourceOffset;

        return extractCount(context, _length, "Length can't be negative!");
    }

    @CRuby(value = "io_buffer_memmove", file = "io_buffer.c")
    private void bufferCopy(ThreadContext context, int offset, ByteBuffer sourceBuffer, int sourceOffset, int sourceSize, int length) {
        ByteBuffer destBuffer = getBufferForWriting(context);
        validateCopyRange(context, destBuffer, offset, sourceOffset, sourceSize, length);

        destBuffer.put(offset, sourceBuffer, sourceOffset, length);
    }

    private void bufferCopy(ThreadContext context, int offset, ByteList sourceBuffer, int sourceOffset, int sourceSize, int length) {
        ByteBuffer destBuffer = getBufferForWriting(context);
        validateCopyRange(context, destBuffer, offset, sourceOffset, sourceSize, length);

        destBuffer.put(offset, sourceBuffer.getUnsafeBytes(), sourceBuffer.begin() + sourceOffset, length);
    }

    @JRubyMethod(name = "get_string")
    public IRubyObject get_string(ThreadContext context) {
        return getString(context, 0, size, ASCIIEncoding.INSTANCE);
    }

    @JRubyMethod(name = "get_string")
    public IRubyObject get_string(ThreadContext context, IRubyObject _offset) {
        int offset = extractOptionalOffset(context, _offset);

        return getString(context, offset, defaultLength(context, offset), ASCIIEncoding.INSTANCE);
    }

    @JRubyMethod(name = "get_string")
    public IRubyObject get_string(ThreadContext context, IRubyObject _offset, IRubyObject _length) {
        int offset = extractOptionalOffset(context, _offset);
        int length = extractLength(context, _length, offset);

        return getString(context, offset, length, ASCIIEncoding.INSTANCE);
    }

    @JRubyMethod(name = "get_string")
    public IRubyObject get_string(ThreadContext context, IRubyObject _offset, IRubyObject _length, IRubyObject _encoding) {
        int offset = extractOptionalOffset(context, _offset);
        int length = extractLength(context, _length, offset);
        Encoding encoding = encodingService(context).getEncodingFromObject(_encoding);

        return getString(context, offset, length, encoding);
    }

    private IRubyObject getString(ThreadContext context, int offset, int length, Encoding encoding) {
        ByteBuffer buffer = getBufferForReading(context);

        checkRange(context, buffer, offset, length);

        byte[] bytes = new byte[length];
        buffer.get(offset, bytes, 0, length);

        return RubyString.newStringNoCopy(context.runtime, bytes, 0, length, encoding);
    }

    @JRubyMethod(name = "set_string")
    public IRubyObject set_string(ThreadContext context, IRubyObject _string) {
        return setString(context, _string, null, null, null);
    }

    @JRubyMethod(name = "set_string")
    public IRubyObject set_string(ThreadContext context, IRubyObject _string, IRubyObject _offset) {
        return setString(context, _string, _offset, null, null);
    }

    @JRubyMethod(name = "set_string")
    public IRubyObject set_string(ThreadContext context, IRubyObject _string, IRubyObject _offset, IRubyObject _length) {
        return setString(context, _string, _offset, _length, null);
    }

    @JRubyMethod(name = "set_string", required = 1, optional = 3, checkArity = false)
    public IRubyObject set_string(ThreadContext context, IRubyObject[] args) {
        Arity.checkArgumentCount(context, args, 1, 4);

        switch (args.length) {
            case 1:
                return set_string(context, args[0]);
            case 2:
                return set_string(context, args[0], args[1]);
            case 3:
                return set_string(context, args[0], args[1], args[2]);
            case 4:
                return set_string(context, args[0], args[1], args[2], args[3]);
        }

        return context.nil;
    }

    public IRubyObject set_string(ThreadContext context, IRubyObject _string, IRubyObject _offset, IRubyObject _length, IRubyObject _stringOffset) {
        return setString(context, _string, _offset, _length, _stringOffset);
    }

    // Arguments that were not given are null.
    @CRuby(value = "io_buffer_set_string", file = "io_buffer.c")
    private IRubyObject setString(ThreadContext context, IRubyObject _string, IRubyObject _offset, IRubyObject _length,
                                  IRubyObject _stringOffset) {
        checkFrozen();

        RubyString string = _string.convertToString();
        int sourceSize = string.size();
        int offset = _offset == null ? 0 : extractOffset(context, _offset);
        int sourceOffset = extractSourceOffset(context, _stringOffset, sourceSize);
        int length = extractCopyLength(context, _length, sourceSize, sourceOffset);

        bufferCopy(context, offset, string.getByteList(), sourceOffset, sourceSize, length);

        return asFixnum(context, length);
    }

    @JRubyMethod(name = "&")
    public IRubyObject op_and(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        ByteBuffer base = getBufferForReading(context);
        ByteBuffer maskBase = mask.getBufferForReading(context);
        checkMask(context, mask);

        RubyIOBuffer output = newBuffer(context.runtime, size, flagsForSize(size));
        bufferAnd(output.getBufferForWriting(context), base, size, maskBase, mask.size);

        return output;
    }

    @JRubyMethod(name = "|")
    public IRubyObject op_or(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        ByteBuffer base = getBufferForReading(context);
        ByteBuffer maskBase = mask.getBufferForReading(context);
        checkMask(context, mask);

        RubyIOBuffer output = newBuffer(context.runtime, size, flagsForSize(size));
        bufferOr(output.getBufferForWriting(context), base, size, maskBase, mask.size);

        return output;
    }

    @JRubyMethod(name = "^")
    public IRubyObject op_xor(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        ByteBuffer base = getBufferForReading(context);
        ByteBuffer maskBase = mask.getBufferForReading(context);
        checkMask(context, mask);

        RubyIOBuffer output = newBuffer(context.runtime, size, flagsForSize(size));
        bufferXor(output.getBufferForWriting(context), base, size, maskBase, mask.size);

        return output;
    }

    @JRubyMethod(name = "~")
    public IRubyObject op_not(ThreadContext context) {
        ByteBuffer base = getBufferForReading(context);

        RubyIOBuffer output = newBuffer(context.runtime, size, flagsForSize(size));
        bufferNot(output.getBufferForWriting(context), base, size);

        return output;
    }

    @JRubyMethod(name = "and!")
    public IRubyObject and_bang(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        checkFrozen();
        getBufferForWriting(context);
        checkMask(context, mask);
        checkOverlaps(context, mask);

        bufferAndInPlace(getBufferForWriting(context), size, mask.getBufferForReading(context), mask.size);

        return this;
    }

    @JRubyMethod(name = "or!")
    public IRubyObject or_bang(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        checkFrozen();
        getBufferForWriting(context);
        checkMask(context, mask);
        checkOverlaps(context, mask);

        bufferOrInPlace(getBufferForWriting(context), size, mask.getBufferForReading(context), mask.size);

        return this;
    }

    @JRubyMethod(name = "xor!")
    public IRubyObject xor_bang(ThreadContext context, IRubyObject _mask) {
        RubyIOBuffer mask = castToMaskData(context, _mask);
        checkFrozen();
        getBufferForWriting(context);
        checkMask(context, mask);
        checkOverlaps(context, mask);

        bufferXorInPlace(getBufferForWriting(context), size, mask.getBufferForReading(context), mask.size);

        return this;
    }

    private static RubyIOBuffer castToMaskData(ThreadContext context, IRubyObject _mask) {
        if (!(_mask instanceof RubyIOBuffer)) throw typeError(context, _mask, context.runtime.getIOBuffer());
        return (RubyIOBuffer) _mask;
    }

    @JRubyMethod(name = "not!")
    public IRubyObject not_bang(ThreadContext context) {
        checkFrozen();

        bufferNotInPlace(getBufferForWriting(context), size);

        return this;
    }

    @CRuby(value = "io_buffer_check_mask_size", file = "io_buffer.c")
    private static void checkMask(ThreadContext context, RubyIOBuffer buffer) {
        if (buffer.size == 0) {
            throw context.runtime.newBufferMaskError("Zero-length mask given!");
        }
    }

    @CRuby(value = "io_buffer_check_overlaps", file = "io_buffer.c")
    private void checkOverlaps(ThreadContext context, RubyIOBuffer other) {
        if (bufferOverlaps(other)) {
            throw context.runtime.newBufferMaskError("Mask overlaps source buffer!");
        }
    }

    @CRuby(value = "io_buffer_overlaps", file = "io_buffer.c")
    private boolean bufferOverlaps(RubyIOBuffer other) {
        if (!validate() || !other.validate()) return false;
        if (size == 0 || other.size == 0 || memoryOwner() != other.memoryOwner()) return false;

        long start = memoryOffset(), otherStart = other.memoryOffset();
        if (start <= otherStart) return otherStart - start < size;
        return start - otherStart < other.size;
    }

    // The object whose memory this view uses: the byte array of a String, or the memory of the root Storage.
    private Object memoryOwner() {
        RubyIOBuffer buffer = this;
        while (buffer.source instanceof RubyIOBuffer sourceBuffer) buffer = sourceBuffer;

        if (buffer.source instanceof RubyString string) return string.getByteList().unsafeBytes();
        return buffer.base;
    }

    // The offset of this view into the memory of memoryOwner().
    private long memoryOffset() {
        RubyIOBuffer buffer = this;
        long offset = 0;

        while (buffer.source instanceof RubyIOBuffer sourceBuffer) {
            offset += buffer.offset;
            buffer = sourceBuffer;
        }

        if (buffer.source instanceof RubyString string) offset += buffer.offset + string.getByteList().begin();
        return offset;
    }

    private static void bufferAnd(ByteBuffer output, ByteBuffer base, int size, ByteBuffer mask, int maskSize) {
        for (int offset = 0; offset < size; offset += 1) {
            output.put(offset, (byte) (base.get(offset) & mask.get(offset % maskSize)));
        }
    }

    private static void bufferAndInPlace(ByteBuffer a, int aSize, ByteBuffer b, int bSize) {
        bufferAnd(a, a, aSize, b, bSize);
    }

    private static void bufferOr(ByteBuffer output, ByteBuffer base, int size, ByteBuffer mask, int maskSize) {
        for (int offset = 0; offset < size; offset += 1) {
            output.put(offset, (byte) (base.get(offset) | mask.get(offset % maskSize)));
        }
    }

    private static void bufferOrInPlace(ByteBuffer a, int aSize, ByteBuffer b, int bSize) {
        bufferOr(a, a, aSize, b, bSize);
    }

    private static void bufferXor(ByteBuffer output, ByteBuffer base, int size, ByteBuffer mask, int maskSize) {
        for (int offset = 0; offset < size; offset += 1) {
            output.put(offset, (byte) (base.get(offset) ^ mask.get(offset % maskSize)));
        }
    }

    private static void bufferXorInPlace(ByteBuffer a, int aSize, ByteBuffer b, int bSize) {
        bufferXor(a, a, aSize, b, bSize);
    }

    private static void bufferNot(ByteBuffer output, ByteBuffer base, int size) {
        for (int offset = 0; offset < size; offset += 1) {
            output.put(offset, (byte) ~base.get(offset));
        }
    }

    private static void bufferNotInPlace(ByteBuffer a, int aSize) {
        bufferNot(a, a, aSize);
    }

    @JRubyMethod(name = "read")
    public IRubyObject read(ThreadContext context, IRubyObject io) {
        return read(context, io, 0, defaultLength(context, 0));
    }

    @JRubyMethod(name = "read")
    public IRubyObject read(ThreadContext context, IRubyObject io, IRubyObject _offset) {
        int offset = extractOptionalOffset(context, _offset);

        return read(context, io, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "read")
    public IRubyObject read(ThreadContext context, IRubyObject io, IRubyObject _offset, IRubyObject _length) {
        int offset = extractOptionalOffset(context, _offset);

        return read(context, io, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_read", file = "io_buffer.c")
    public IRubyObject read(ThreadContext context, IRubyObject io, int offset, int length) {
        RubyIO rubyIO = RubyIO.convertToIO(context, io);
        checkRange(context, getBufferForWriting(context), offset, length);

        if (length == 0) return asFixnum(context, 0);

        IRubyObject scheduler = context.getFiberCurrentThread().getSchedulerCurrent();
        if (!scheduler.isNil()) {
            IRubyObject result = FiberScheduler.ioRead(context, scheduler, rubyIO, this, offset, length);

            if (result != null) return result;
        }

        // Lock so free, resize and transfer can't release or replace the memory while the IO runs. Resolve it
        // again after locking: the scheduler's respond_to? check, or another thread, may have changed it.
        lock(context);
        try {
            ByteBuffer buffer = getBufferForWriting(context);
            checkRange(context, buffer, offset, length);

            return readInternal(context, rubyIO, buffer, offset, length);
        } finally {
            unlock(context);
        }
    }

    /**
     * Perform one read of at most size bytes from the given io into the given buffer base at the given offset.
     */
    @CRuby(value = "io_buffer_read_internal", file = "io_buffer.c")
    private static IRubyObject readInternal(ThreadContext context, RubyIO io, ByteBuffer base, int offset, int size) {
        OpenFile fptr = io.getOpenFileChecked();
        final boolean locked = fptr.lock();
        try {
            // Other threads may use the same memory, so move the position and limit of a private view.
            base = base.duplicate().position(offset).limit(offset + size);
            int result = OpenFile.readInternal(context, fptr, fptr.fd(), base, offset, size);
            return FiberScheduler.result(context, result, fptr.errno());
        } finally {
            if (locked) fptr.unlock();
        }
    }

    @JRubyMethod(name = "pread")
    public IRubyObject pread(ThreadContext context, IRubyObject io, IRubyObject _from) {
        return pread(context, io, toLong(context, _from), 0, defaultLength(context, 0));
    }

    @JRubyMethod(name = "pread")
    public IRubyObject pread(ThreadContext context, IRubyObject io, IRubyObject _from, IRubyObject _offset) {
        long from = toLong(context, _from);
        int offset = extractOptionalOffset(context, _offset);

        return pread(context, io, from, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "pread", required = 2, optional = 2, checkArity = false)
    public IRubyObject pread(ThreadContext context, IRubyObject[] args) {
        switch (Arity.checkArgumentCount(context, args, 2, 4)) {
            case 2:
                return pread(context, args[0], args[1]);
            case 3:
                return pread(context, args[0], args[1], args[2]);
            default:
                return pread(context, args[0], args[1], args[2], args[3]);
        }
    }

    public IRubyObject pread(ThreadContext context, IRubyObject io, IRubyObject _from, IRubyObject _offset, IRubyObject _length) {
        long from = toLong(context, _from);
        int offset = extractOptionalOffset(context, _offset);

        return pread(context, io, from, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_pread", file = "io_buffer.c")
    public IRubyObject pread(ThreadContext context, IRubyObject io, long from, int offset, int length) {
        RubyIO rubyIO = RubyIO.convertToIO(context, io);
        checkRange(context, getBufferForWriting(context), offset, length);

        if (length == 0) return asFixnum(context, 0);

        IRubyObject scheduler = context.getFiberCurrentThread().getSchedulerCurrent();
        if (!scheduler.isNil()) {
            IRubyObject result = FiberScheduler.ioPRead(context, scheduler, rubyIO, this, from, offset, length);

            if (result != null) return result;
        }

        // Lock so free, resize and transfer can't release or replace the memory while the IO runs. Resolve it
        // again after locking: the scheduler's respond_to? check, or another thread, may have changed it.
        lock(context);
        try {
            ByteBuffer buffer = getBufferForWriting(context);
            checkRange(context, buffer, offset, length);

            return preadInternal(context, rubyIO, buffer, from, offset, length);
        } finally {
            unlock(context);
        }
    }

    /**
     * Perform one read of at most size bytes from the given io at the given from position into the given buffer
     * base at the given offset. The io's position is not changed.
     */
    @CRuby(value = "io_buffer_pread_internal", file = "io_buffer.c")
    private static IRubyObject preadInternal(ThreadContext context, RubyIO io, ByteBuffer base, long from, int offset, int size) {
        // The IO layer takes an int position.
        int position = checkInt(context, from);
        OpenFile fptr = io.getOpenFileChecked();
        final boolean locked = fptr.lock();
        try {
            // Other threads may use the same memory, so move the position and limit of a private view.
            base = base.duplicate().position(offset).limit(offset + size);
            int result = OpenFile.preadInternal(context, fptr, fptr.fd(), base, position, size);
            return FiberScheduler.result(context, result, fptr.errno());
        } finally {
            if (locked) fptr.unlock();
        }
    }

    @CRuby(value = "io_buffer_extract_offset_length", file = "io_buffer.c", note = "length with nil defaulting")
    private int extractLength(ThreadContext context, IRubyObject _length, int offset) {
        if (!_length.isNil()) return extractCount(context, _length, "Length can't be negative!");

        return defaultLength(context, offset);
    }

    @CRuby(value = "io_buffer_default_length", file = "io_buffer.c")
    private int defaultLength(ThreadContext context, int offset) {
        if (offset > size) throw argumentError(context, "The given offset is bigger than the buffer size!");

        return size - offset;
    }

    @CRuby(value = "io_buffer_extract_offset", file = "io_buffer.c")
    private static int extractOffset(ThreadContext context, IRubyObject _offset) {
        return extractCount(context, _offset, "Offset can't be negative!");
    }

    @CRuby(value = "io_buffer_extract_offset_length", file = "io_buffer.c", note = "offset, where nil means zero")
    private static int extractOptionalOffset(ThreadContext context, IRubyObject _offset) {
        return _offset.isNil() ? 0 : extractOffset(context, _offset);
    }

    // An Integer that is not negative. Like rb_int_negative_p, other types are not converted.
    private static int extractCount(ThreadContext context, IRubyObject value, String negativeMessage) {
        if (!(value instanceof RubyInteger integer)) throw typeError(context, "not an Integer");
        if (integer.isNegativeNumber(context)) throw argumentError(context, negativeMessage);

        return toInt(context, integer);
    }

    @CRuby(value = "io_buffer_extract_size", file = "io_buffer.c")
    private static int extractSize(ThreadContext context, IRubyObject _size) {
        if (RubyNumeric.negativeInt(context, _size)) throw argumentError(context, "Size can't be negative!");

        return toInt(context, _size);
    }

    @JRubyMethod(name = "write")
    public IRubyObject write(ThreadContext context, IRubyObject io) {
        return write(context, io, 0, defaultLength(context, 0));
    }

    @JRubyMethod(name = "write")
    public IRubyObject write(ThreadContext context, IRubyObject io, IRubyObject _offset) {
        int offset = extractOptionalOffset(context, _offset);

        return write(context, io, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "write")
    public IRubyObject write(ThreadContext context, IRubyObject io, IRubyObject _offset, IRubyObject _length) {
        int offset = extractOptionalOffset(context, _offset);

        return write(context, io, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_write", file = "io_buffer.c")
    public IRubyObject write(ThreadContext context, IRubyObject io, int offset, int length) {
        RubyIO rubyIO = RubyIO.convertToIO(context, io).GetWriteIO();
        checkRange(context, getBufferForReading(context), offset, length);

        if (length == 0) return asFixnum(context, 0);

        IRubyObject scheduler = context.getFiberCurrentThread().getSchedulerCurrent();
        if (!scheduler.isNil()) {
            IRubyObject result = FiberScheduler.ioWrite(context, scheduler, rubyIO, this, offset, length);

            if (result != null) return result;
        }

        // Lock so free, resize and transfer can't release or replace the memory while the IO runs. Resolve it
        // again after locking: the scheduler's respond_to? check, or another thread, may have changed it.
        lock(context);
        try {
            ByteBuffer buffer = getBufferForReading(context);
            checkRange(context, buffer, offset, length);

            return writeInternal(context, rubyIO, buffer, offset, length);
        } finally {
            unlock(context);
        }
    }

    /**
     * Perform one write of at most size bytes from the given buffer base at the given offset to the given io.
     */
    @CRuby(value = "io_buffer_write_internal", file = "io_buffer.c")
    private static IRubyObject writeInternal(ThreadContext context, RubyIO io, ByteBuffer base, int offset, int size) {
        OpenFile fptr = io.getOpenFileChecked();
        final boolean locked = fptr.lock();
        try {
            // Other threads may use the same memory, so move the position and limit of a private view.
            base = base.duplicate().position(offset).limit(offset + size);
            int result = OpenFile.writeInternal(context, fptr, base, offset, size);
            return FiberScheduler.result(context, result, fptr.errno());
        } finally {
            if (locked) fptr.unlock();
        }
    }

    @JRubyMethod(name = "pwrite")
    public IRubyObject pwrite(ThreadContext context, IRubyObject io, IRubyObject _from) {
        return pwrite(context, io, toLong(context, _from), 0, defaultLength(context, 0));
    }

    @JRubyMethod(name = "pwrite")
    public IRubyObject pwrite(ThreadContext context, IRubyObject io, IRubyObject _from, IRubyObject _offset) {
        long from = toLong(context, _from);
        int offset = extractOptionalOffset(context, _offset);

        return pwrite(context, io, from, offset, defaultLength(context, offset));
    }

    @JRubyMethod(name = "pwrite", required = 2, optional = 2, checkArity = false)
    public IRubyObject pwrite(ThreadContext context, IRubyObject[] args) {
        switch (Arity.checkArgumentCount(context, args, 2, 4)) {
            case 2:
                return pwrite(context, args[0], args[1]);
            case 3:
                return pwrite(context, args[0], args[1], args[2]);
            default:
                return pwrite(context, args[0], args[1], args[2], args[3]);
        }
    }

    public IRubyObject pwrite(ThreadContext context, IRubyObject io, IRubyObject _from, IRubyObject _offset, IRubyObject _length) {
        long from = toLong(context, _from);
        int offset = extractOptionalOffset(context, _offset);

        return pwrite(context, io, from, offset, extractLength(context, _length, offset));
    }

    @CRuby(value = "rb_io_buffer_pwrite", file = "io_buffer.c")
    public IRubyObject pwrite(ThreadContext context, IRubyObject io, long from, int offset, int length) {
        RubyIO rubyIO = RubyIO.convertToIO(context, io).GetWriteIO();
        checkRange(context, getBufferForReading(context), offset, length);

        if (length == 0) return asFixnum(context, 0);

        IRubyObject scheduler = context.getFiberCurrentThread().getSchedulerCurrent();
        if (!scheduler.isNil()) {
            IRubyObject result = FiberScheduler.ioPWrite(context, scheduler, rubyIO, this, from, offset, length);

            if (result != null) return result;
        }

        // Lock so free, resize and transfer can't release or replace the memory while the IO runs. Resolve it
        // again after locking: the scheduler's respond_to? check, or another thread, may have changed it.
        lock(context);
        try {
            ByteBuffer buffer = getBufferForReading(context);
            checkRange(context, buffer, offset, length);

            return pwriteInternal(context, rubyIO, buffer, from, offset, length);
        } finally {
            unlock(context);
        }
    }

    /**
     * Perform one write of at most size bytes from the given buffer base at the given offset to the given io at the
     * given from position. The io's position is not changed.
     */
    @CRuby(value = "io_buffer_pwrite_internal", file = "io_buffer.c")
    private static IRubyObject pwriteInternal(ThreadContext context, RubyIO io, ByteBuffer base, long from, int offset, int size) {
        // The IO layer takes an int position.
        int position = checkInt(context, from);
        OpenFile fptr = io.getOpenFileChecked();
        final boolean locked = fptr.lock();
        try {
            // Other threads may use the same memory, so move the position and limit of a private view.
            base = base.duplicate().position(offset).limit(offset + size);
            int result = OpenFile.pwriteInternal(context, fptr, fptr.fd(), base, position, size);
            return FiberScheduler.result(context, result, fptr.errno());
        } finally {
            if (locked) fptr.unlock();
        }
    }

    enum DataType {
        U8(1, BIG_ENDIAN),
        S8(1, BIG_ENDIAN),
        u16(2, LITTLE_ENDIAN),
        U16(2, BIG_ENDIAN),
        s16(2, LITTLE_ENDIAN),
        S16(2, BIG_ENDIAN),
        u32(4, LITTLE_ENDIAN),
        U32(4, BIG_ENDIAN),
        s32(4, LITTLE_ENDIAN),
        S32(4, BIG_ENDIAN),
        u64(8, LITTLE_ENDIAN),
        U64(8, BIG_ENDIAN),
        s64(8, LITTLE_ENDIAN),
        S64(8, BIG_ENDIAN),
        u128(16, LITTLE_ENDIAN),
        U128(16, BIG_ENDIAN),
        s128(16, LITTLE_ENDIAN),
        S128(16, BIG_ENDIAN),
        f32(4, LITTLE_ENDIAN),
        F32(4, BIG_ENDIAN),
        f64(8, LITTLE_ENDIAN),
        F64(8, BIG_ENDIAN);

        DataType(int size, int endian) {
            this.size = size;
            this.endian = endian;
        }

        private final int size;
        private final int endian;
    }

    private static long swapAsInt(long l) {
        int s = (int) l;

        return (s >>> 16) | (int) (s << 16);
    }

    private static long swapAsLong(long l) {
        return (l >>> 32) | (l << 32);
    }

    private static long swapAsFloat(long l) {
        return swapAsInt(l);
    }

    private static long swapAsDouble(long l) {
        return swapAsLong(l);
    }

    // Without a source: the memory (owned or borrowed, see flags), or null. With a source: unused.
    private ByteBuffer base;
    // With a source (a String or an IO::Buffer): the byte offset of this view into it.
    private int offset;
    private int size;
    private int flags;
    private IRubyObject source;
    // Storage only: the reference-counted lock on the allocation, shared by every slice of it. Threads can lock
    // slices of the same Storage at the same time, so the count is only changed, and checked before releasing
    // the allocation, while holding the Storage's monitor.
    private volatile int lockCount;
}
