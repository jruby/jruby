package org.jruby.ext.socket;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ByteChannel;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.spi.AbstractInterruptibleChannel;
import java.util.Map;

/**
 * A ByteChannel over a raw fd through FFM read(2)/write(2), for fds JEP-380 cannot wrap: socketpair ends when the
 * JDK wrap is not available, fds from SCM_RIGHTS, and raw datagram sockets. As an AbstractInterruptibleChannel,
 * Thread#kill interrupts a blocked read the usual way. Closing shuts the socket down before close(2), which wakes
 * a thread blocked in read(2) without racing fd reuse.
 *
 * @author Troy Mallory (CufeHaco) - JEP-380/FFM unix socket support (jruby/jruby#9040)
 */
public final class UnixFdChannel extends AbstractInterruptibleChannel implements ByteChannel {
    // Helpers#errnoFromMessage maps these JDK messages back to Errno classes (rescue Errno::EPIPE); Linux values.
    private static final Map<Integer, String> ERRNO_MESSAGES = Map.ofEntries(
            Map.entry(9,   "Bad file descriptor"),       // EBADF
            Map.entry(13,  "Permission denied"),         // EACCES
            Map.entry(28,  "No space left on device"),   // ENOSPC
            Map.entry(32,  "Broken pipe"),                // EPIPE
            Map.entry(89,  "Destination address required"), // EDESTADDRREQ
            Map.entry(90,  "Message too long"),          // EMSGSIZE
            Map.entry(103, "An established connection was aborted by the software in your host machine"), // ECONNABORTED
            Map.entry(104, "Connection reset by peer"),  // ECONNRESET
            Map.entry(107, "Transport endpoint is not connected"), // ENOTCONN
            Map.entry(110, "Operation timed out")        // ETIMEDOUT
    );

    private final int fd;

    // SO_TYPE never changes for a socket, so ask once.
    private int cachedSockType = Integer.MIN_VALUE;

    UnixFdChannel(int fd) {
        this.fd = fd;
    }

    public int fd() { return fd; }

    int sockType() {
        if (cachedSockType == Integer.MIN_VALUE) {
            cachedSockType = UnixDomainNative.socketType(fd);
        }
        return cachedSockType;
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        boolean completed = false;
        try {
            begin();
            long n = rawRead(fd, dst);
            completed = true;
            return readResult(n);
        } finally {
            end(completed);
        }
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        boolean completed = false;
        try {
            begin();
            long n = writeChunk(src);
            completed = true;
            return writeResult(n);
        } finally {
            end(completed);
        }
    }

    // Not selectable, so OpenFile can't make it nonblocking: these do one read(2)/write(2) with O_NONBLOCK set.
    /** Non-blocking read. Channel contract: bytes read, 0 if none available, -1 at EOF. */
    public int readNonBlocking(ByteBuffer dst) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        int oldFlags = flags();
        setFlags(oldFlags | UnixDomainNative.O_NONBLOCK);
        try {
            return readResult(rawRead(fd, dst));
        } finally {
            setFlags(oldFlags);
        }
    }

    /** Non-blocking write. Channel contract: bytes written, 0 if the socket buffer is full. */
    public int writeNonBlocking(ByteBuffer src) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        int oldFlags = flags();
        setFlags(oldFlags | UnixDomainNative.O_NONBLOCK);
        try {
            return writeResult(writeChunk(src));
        } finally {
            setFlags(oldFlags);
        }
    }

    private int flags() throws IOException {
        try {
            return UnixDomainNative.getFlags(fd);
        } catch (UnixDomainNative.NativeException e) {
            throw toIOException(e);
        }
    }

    private void setFlags(int flags) throws IOException {
        try {
            UnixDomainNative.setFlags(fd, flags);
        } catch (UnixDomainNative.NativeException e) {
            throw toIOException(e);
        }
    }

    /**
     * rawRead/rawWrite's result for EAGAIN on a non-blocking fd. It needs its
     * own value: read(2)'s 0 already means EOF.
     */
    static final long WOULD_BLOCK = -2;

    /** rawRead result to Channel contract: -1 at EOF, 0 if nothing available yet. */
    static int readResult(long n) {
        if (n == WOULD_BLOCK) return 0;
        return n == 0 ? -1 : (int) n;
    }

    /** rawWrite result to Channel contract: 0 if the socket buffer is full. */
    static int writeResult(long n) {
        return n == WOULD_BLOCK ? 0 : (int) n;
    }

    // The bare read(2)/write(2) with errno mapping and no begin()/end(): this class's read/write add that, and
    // UnixSocketNativeChannel calls these directly with MSG_DONTWAIT.
    static long rawRead(int fd, ByteBuffer dst) throws IOException {
        return rawRead(fd, dst, 0);
    }

    static long rawRead(int fd, ByteBuffer dst, int flags) throws IOException {
        if (!dst.hasRemaining()) return 0;
        try {
            return UnixDomainNative.read(fd, dst, flags);
        } catch (UnixDomainNative.NativeException e) {
            if (e.errno == UnixDomainNative.EAGAIN) return WOULD_BLOCK;
            throw toIOException(e);
        }
    }

    private static final int MAX_HEAP_WRITE = 2 * 1024 * 1024;

    // A heap buffer is copied to native memory in full on every write, and a partial write
    // retries with the rest, so large writes copy quadratically (#9896). Stream writes take
    // at most 2MB at a time; datagram and SEQPACKET messages are never split.
    private long writeChunk(ByteBuffer src) throws IOException {
        if (src.isDirect() || src.remaining() <= MAX_HEAP_WRITE || sockType() != UnixDomainNative.SOCK_STREAM) {
            return rawWrite(fd, src);
        }
        int limit = src.limit();
        src.limit(src.position() + MAX_HEAP_WRITE);
        try {
            return rawWrite(fd, src);
        } finally {
            src.limit(limit);
        }
    }

    static long rawWrite(int fd, ByteBuffer src) throws IOException {
        return rawWrite(fd, src, 0);
    }

    static long rawWrite(int fd, ByteBuffer src, int flags) throws IOException {
        if (!src.hasRemaining()) return 0;
        try {
            return UnixDomainNative.write(fd, src, flags);
        } catch (UnixDomainNative.NativeException e) {
            if (e.errno == UnixDomainNative.EAGAIN) return WOULD_BLOCK;
            throw toIOException(e);
        }
    }

    static IOException toIOException(UnixDomainNative.NativeException e) {
        String mapped = ERRNO_MESSAGES.get(e.errno);
        return new IOException(mapped != null ? mapped : e.getMessage(), e);
    }

    @Override
    protected void implCloseChannel() throws IOException {
        UnixDomainNative.shutdown(fd, UnixDomainNative.SHUT_RDWR);
        UnixDomainNative.close(fd);
    }
}
