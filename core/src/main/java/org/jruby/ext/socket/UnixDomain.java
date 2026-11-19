package org.jruby.ext.socket;

import jnr.unixsocket.UnixSocketChannel;
import org.jruby.Ruby;
import org.jruby.RubyString;
import org.jruby.RubyThread;
import org.jruby.runtime.ThreadContext;
import org.jruby.util.ByteList;
import org.jruby.util.io.FilenoUtil;
import org.jruby.util.io.OpenFile;

import com.headius.backport9.modules.Modules;

import java.io.FileDescriptor;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.ProtocolFamily;
import java.net.SocketAddress;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channel;
import java.nio.channels.NetworkChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Unix domain sockets on the JDK's own channels (JEP 380). These come from the default selector provider, so
 * java.nio Selectors (and nio4r) can register them, unlike jnr-unixsocket's channels.
 *
 * UNIXSocket and UNIXServer open these channels and hand them to init_sock, which wraps them in an OpenFile like any
 * other IO. What JEP 380 can't do (socketpair, SCM_RIGHTS, raw datagram sockets) goes through UnixDomainNative.
 *
 * @author Troy Mallory (CufeHaco) - from the JEP-380 unix socket work in jruby/jruby#9874
 * @author Troy Mallory (CufeHaco) - JEP-380/FFM unix socket support (jruby/jruby#9040)
 */
public final class UnixDomain {
    static final ProtocolFamily UNIX = StandardProtocolFamily.UNIX;

    private static final int MAX_PATH = 103;

    private UnixDomain() {}

    /**
     * Whether this is a unix domain socket channel: a JDK one (JEP 380) or our FFM {@link UnixFdChannel}.
     */
    public static boolean isUnixChannel(Channel channel) {
        if (channel instanceof UnixFdChannel) return true;
        try {
            if (channel instanceof SocketChannel sc) {
                SocketAddress local = sc.getLocalAddress();
                SocketAddress remote = sc.getRemoteAddress();
                return local instanceof UnixDomainSocketAddress
                        || remote instanceof UnixDomainSocketAddress;
            }
            if (channel instanceof ServerSocketChannel ssc) {
                return ssc.getLocalAddress() instanceof UnixDomainSocketAddress;
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    public static String pathOf(SocketAddress addr) {
        if (addr instanceof UnixDomainSocketAddress u) {
            Path p = u.getPath();
            return p == null ? "" : p.toString();
        }
        if (addr instanceof jnr.unixsocket.UnixSocketAddress jnr) {
            String p = jnr.path();
            return p == null ? "" : p;
        }
        return "";
    }

    /**
     * Either unix address type: JEP-380's, or jnr's, which Sockaddr still builds and a last-resort jnr pair carries.
     */
    public static boolean isUnixAddress(SocketAddress addr) {
        return addr instanceof UnixDomainSocketAddress
                || addr instanceof jnr.unixsocket.UnixSocketAddress;
    }

    // Pair ends, unnamed like socketpair(2) ends, so both addresses read as "" (MRI). Weak keys.
    private static final java.util.Set<Channel> UNNAMED =
            java.util.Collections.newSetFromMap(new org.jruby.util.collections.ConcurrentWeakHashMap<>());

    public static SocketAddress localAddress(Channel channel) throws IOException {
        if (UNNAMED.contains(channel)) return UnixDomainSocketAddress.of("");
        // connected but unnamed: MRI reports ["AF_UNIX", ""], not ENOTCONN
        if (channel instanceof UnixFdChannel) return UnixDomainSocketAddress.of("");
        if (channel instanceof NetworkChannel net) return net.getLocalAddress();
        return null;
    }

    public static SocketAddress remoteAddress(Channel channel) throws IOException {
        if (UNNAMED.contains(channel)) return UnixDomainSocketAddress.of("");
        if (channel instanceof UnixFdChannel ufc) {
            // a socketpair end has a peer, a raw datagram socket that was only bound does not: getpeername(2)
            // tells them apart. Without it, assume connected.
            if (!UnixDomainNative.hasGetpeername()) return UnixDomainSocketAddress.of("");
            try {
                return UnixDomainSocketAddress.of(UnixDomainNative.peerPathOf(ufc.fd()));
            } catch (UnixDomainNative.NativeException ne) {
                if (ne.errno == UnixDomainNative.ENOTCONN) return null;
                return UnixDomainSocketAddress.of(""); // unexpected failure: don't regress prior behavior
            }
        }
        if (channel instanceof SocketChannel sc) return sc.getRemoteAddress();
        return null;
    }

    public static SocketChannel connect(String path) throws IOException {
        UnixDomainSocketAddress addr = UnixDomainSocketAddress.of(path);
        SocketChannel ch = SocketChannel.open(UNIX);
        ch.configureBlocking(true);
        ch.connect(addr);
        return ch;
    }

    public static ServerSocketChannel bind(String path) throws IOException {
        UnixDomainSocketAddress addr = UnixDomainSocketAddress.of(path);
        ServerSocketChannel ch = ServerSocketChannel.open(UNIX);
        ch.configureBlocking(true);
        ch.bind(addr);
        return ch;
    }

    /**
     * Wait until fd is ready for events (UnixDomainNative.POLLIN/POLLOUT), or timeoutMs passes (negative: no limit).
     * poll(2) runs as a RubyThread task, so Thread#kill, raise and Timeout wake it. Java can't interrupt poll(2), so it
     * waits in slices backing off from 1 ms to 100 ms: readiness is seen at once, an idle wait wakes about ten times a
     * second, and an interrupt is seen within one slice.
     *
     * @return true when the fd became ready, false on timeout
     */
    public static boolean waitFd(ThreadContext context, int fd, short events, long timeoutMs) {
        long deadline = timeoutMs < 0 ? Long.MAX_VALUE : System.nanoTime() + timeoutMs * 1_000_000L;
        try {
            Integer rc = context.getThread().executeTask(context, fd, new RubyThread.Task<Integer, Integer>() {
                private volatile boolean woken;

                @Override
                public Integer run(ThreadContext ctx, Integer f) {
                    int slice = 1;
                    while (!woken) {
                        long left = deadline == Long.MAX_VALUE ? slice : (deadline - System.nanoTime()) / 1_000_000L;
                        int rc = UnixDomainNative.poll(f, events, (int) Math.max(0, Math.min(left, slice)));
                        if (rc != 0 || (deadline != Long.MAX_VALUE && left <= slice)) return rc;
                        slice = Math.min(slice * 2, 100);
                    }
                    return 0;
                }

                @Override
                public void wakeup(RubyThread thread, Integer f) {
                    woken = true;
                }
            });
            return rc != null && rc > 0;
        } catch (InterruptedException ie) {
            return false; // executeTask's own pollThreadEvents raises any pending kill/raise
        }
    }

    public static SocketChannel accept(ServerSocketChannel server) throws IOException {
        SocketChannel ch = server.accept();
        if (ch != null) ch.configureBlocking(true);
        return ch;
    }

    /**
     * A connected stream pair, like socketpair(2). See {@link #pair(int)}.
     */
    public static Channel[] pair() throws IOException {
        return pair(UnixDomainNative.SOCK_STREAM);
    }

    /**
     * A connected pair of unix sockets of the given type (SOCK_STREAM, SOCK_DGRAM or SOCK_SEQPACKET), for
     * UNIXSocket.pair and Socket.socketpair. JDK channels when possible, so java.nio Selectors (nio4r) can use
     * them: socketpair(2) fds wrapped in the JDK's SocketChannel ({@link FdWrap}), else for a stream pair a
     * temporary-path pair. Otherwise FFM socketpair(2) gives {@link UnixFdChannel}s, and without native access a
     * stream pair falls back to jnr's socketpair(2).
     */
    public static Channel[] pair(int type) throws IOException {
        if (type == UnixDomainNative.SOCK_STREAM) {
            if (FdWrap.ready()) {
                try {
                    return wrappedPair(UnixDomainNative.SOCK_STREAM);
                } catch (IOException e) {
                    // fall back below
                }
            }
            if (RealFd.AVAILABLE) {
                try {
                    return jdkPair();
                } catch (IOException e) {
                    // fall back below
                }
            }
        } else if (!UnixDomainNative.hasPair()) {
            throw new UnsupportedOperationException("a non-stream socketpair needs native access");
        } else if (FdWrap.ready()) {
            try {
                return wrappedPair(type);
            } catch (IOException e) {
                // fall back below
            }
        }
        if (UnixDomainNative.hasPair()) {
            int[] fds = null;
            try {
                fds = UnixDomainNative.pair(type);
                return new Channel[] {
                    UnixDomainNative.channelFromFd(fds[0]),
                    UnixDomainNative.channelFromFd(fds[1])
                };
            } catch (Exception e) {
                if (fds != null) {
                    UnixDomainNative.close(fds[0]);
                    UnixDomainNative.close(fds[1]);
                }
                if (type != UnixDomainNative.SOCK_STREAM) throw new IOException(e.getMessage(), e);
            }
        }
        return UnixSocketChannel.pair();
    }

    // Probed on first pair() only, not when TCP sockets load this class through isUnixChannel.
    private static final class RealFd {
        static final boolean AVAILABLE = hasRealFd();
    }

    private static boolean hasRealFd() {
        try (SocketChannel probe = SocketChannel.open(UNIX)) {
            return !FilenoUtil.isFake(FilenoUtil.filenoFrom(probe));
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }

    /**
     * Wraps socketpair(2) fds in the JDK's own SocketChannel, as ServerSocketChannelImpl.accept wraps an accepted
     * fd. The constructor is JDK-internal, so it is looked up once and used only after a probe pair has carried a
     * byte each way and passed a Selector. If any of that fails, pairs fall back, and {@link #fdWrapStatus} says why.
     */
    private static final class FdWrap {
        static final MethodHandle NEW_FD;
        static final MethodHandle NEW_CHANNEL;
        static final String FAULT;
        static volatile String tripped;

        static {
            MethodHandle newFd = null, newChannel = null;
            String fault;
            try {
                if (!UnixDomainNative.hasPair()) throw new UnsupportedOperationException("no native socketpair(2)");
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                Class<?> ioUtil = Class.forName("sun.nio.ch.IOUtil");
                Class<?> channelImpl = Class.forName("sun.nio.ch.SocketChannelImpl");
                Method newFdMethod = ioUtil.getDeclaredMethod("newFD", int.class);
                Constructor<?> ctor = channelImpl.getDeclaredConstructor(
                        SelectorProvider.class, ProtocolFamily.class, FileDescriptor.class, SocketAddress.class);
                if (!Modules.trySetAccessible(newFdMethod, UnixDomain.class)
                        || !Modules.trySetAccessible(ctor, UnixDomain.class)) {
                    throw new IllegalAccessException("sun.nio.ch is not open to JRuby");
                }
                newFd = lookup.unreflect(newFdMethod);
                newChannel = lookup.unreflectConstructor(ctor);
                fault = roundTrip(newFd, newChannel);
            } catch (Throwable t) {
                fault = t.toString();
            }
            NEW_FD = newFd;
            NEW_CHANNEL = newChannel;
            FAULT = fault;
        }

        static boolean ready() {
            return FAULT == null && tripped == null;
        }

        // The probe rung: a wrapped pair must carry a byte each way, register with a Selector and report ready.
        private static String roundTrip(MethodHandle newFd, MethodHandle newChannel) throws Throwable {
            SocketChannel[] pair = wrap(newFd, newChannel, UnixDomainNative.pair(UnixDomainNative.SOCK_STREAM));
            try (SocketChannel a = pair[0]; SocketChannel b = pair[1]; Selector selector = Selector.open()) {
                if (FilenoUtil.isFake(FilenoUtil.filenoFrom(a))) return "wrapped channel has no real fd";
                ByteBuffer one = ByteBuffer.allocate(1);
                a.write(ByteBuffer.wrap(new byte[] { 1 }));
                if (b.read(one) != 1) return "byte did not arrive";
                b.configureBlocking(false);
                b.register(selector, SelectionKey.OP_READ);
                a.write(ByteBuffer.wrap(new byte[] { 2 }));
                if (selector.select(1000) != 1) return "selector did not report the pair ready";
                return null;
            }
        }

        static SocketChannel[] wrap(MethodHandle newFd, MethodHandle newChannel, int[] fds) throws Throwable {
            SocketChannel a = null;
            try {
                a = wrapOne(newFd, newChannel, fds[0]);
                return new SocketChannel[] { a, wrapOne(newFd, newChannel, fds[1]) };
            } catch (Throwable t) {
                if (a != null) closeQuietly(a);
                else UnixDomainNative.close(fds[0]);
                UnixDomainNative.close(fds[1]);
                throw t;
            }
        }

        private static SocketChannel wrapOne(MethodHandle newFd, MethodHandle newChannel, int fd) throws Throwable {
            FileDescriptor fdObj = (FileDescriptor) newFd.invoke(fd);
            return (SocketChannel) newChannel.invoke(SelectorProvider.provider(), UNIX, fdObj, UNNAMED_ADDRESS);
        }
    }

    private static final UnixDomainSocketAddress UNNAMED_ADDRESS = UnixDomainSocketAddress.of("");

    /**
     * "proven" when stream pairs wrap socketpair(2) fds in JDK channels, else why they don't.
     */
    public static String fdWrapStatus() {
        if (FdWrap.FAULT != null) return FdWrap.FAULT;
        String tripped = FdWrap.tripped;
        return tripped == null ? "proven" : tripped;
    }

    private static SocketChannel[] wrappedPair(int type) throws IOException {
        int[] fds;
        try {
            fds = UnixDomainNative.pair(type);
        } catch (UnixDomainNative.NativeException e) {
            throw new IOException(e.getMessage(), e);
        }
        SocketChannel[] pair;
        try {
            pair = FdWrap.wrap(FdWrap.NEW_FD, FdWrap.NEW_CHANNEL, fds);
        } catch (Throwable t) {
            // The probe passed but a real wrap failed: latch the fault so later pairs skip this rung.
            FdWrap.tripped = t.toString();
            throw new IOException(t);
        }
        UNNAMED.add(pair[0]);
        UNNAMED.add(pair[1]);
        return pair;
    }

    // Bind a server in a private temp directory, connect to it, accept, and remove the path and directory again.
    // The ends are unnamed to Ruby, like socketpair(2) ends (UNNAMED).
    private static SocketChannel[] jdkPair() throws IOException {
        Path dir = Files.createTempDirectory("jruby-unixpair");
        Path path = dir.resolve("s");
        ServerSocketChannel server = null;
        SocketChannel a = null;
        try {
            server = ServerSocketChannel.open(UNIX);
            server.bind(UnixDomainSocketAddress.of(path));
            a = SocketChannel.open(UNIX);
            a.connect(UnixDomainSocketAddress.of(path));
            SocketChannel b = server.accept();
            UNNAMED.add(a);
            UNNAMED.add(b);
            return new SocketChannel[] { a, b };
        } catch (IOException e) {
            closeQuietly(a);
            throw e;
        } finally {
            closeQuietly(server);
            try {
                Files.deleteIfExists(path);
                Files.deleteIfExists(dir);
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Channel channel) {
        if (channel != null) try { channel.close(); } catch (IOException ignored) {}
    }

    public static void checkPath(ThreadContext context, String path) {
        if (path.length() > MAX_PATH) {
            throw org.jruby.api.Error.argumentError(context,
                    "too long unix socket path (max: " + MAX_PATH + "bytes)");
        }
    }

    public static int fileno(Channel channel) {
        return FilenoUtil.filenoFrom(channel);
    }

    /** One received datagram: payload plus sender path ("" if the kernel gave none). */
    public static final class DgramReceived {
        public final RubyString data;
        public final String srcPath;
        DgramReceived(RubyString data, String srcPath) { this.data = data; this.srcPath = srcPath; }
    }

    /**
     * recvfrom(2) on a raw datagram UnixFdChannel, waiting while it would block. Shared by RubyUNIXSocket#recvfrom
     * and RubyUDPSocket.recvfrom.
     */
    public static DgramReceived recvFromBlocking(ThreadContext context, OpenFile fptr, int fd, int len) {
        if (len < 0) throw org.jruby.api.Error.argumentError(context, "negative length " + len + " given");
        Ruby runtime = context.runtime;
        UnixDomainNative.RecvFromResult result;
        while (true) {
            try {
                // MSG_DONTWAIT: wait in waitReadable, which Thread#kill can interrupt, not in the syscall
                result = UnixDomainContext.blocking(context, fd, "recvfrom",
                        () -> UnixDomainNative.recvFrom(fd, len, UnixDomainNative.MSG_DONTWAIT));
                break;
            } catch (Exception e) {
                int errno = UnixDomainContext.lastErrno(context);
                if (errno == UnixDomainNative.EAGAIN && fptr.waitReadable(context)) continue;
                throw runtime.newErrnoFromInt(errno, "recvfrom(2)");
            }
        }
        RubyString data = runtime.newString(new ByteList(result.data, false));
        return new DgramReceived(data, result.srcPath);
    }

    /**
     * One recvfrom(2) on a raw datagram UnixFdChannel with O_NONBLOCK set for the call (the channel isn't
     * selectable, so configureBlocking can't do it). null if it would block.
     */
    public static DgramReceived recvFromNonBlocking(ThreadContext context, int fd, int len) {
        if (len < 0) throw org.jruby.api.Error.argumentError(context, "negative length " + len + " given");
        Ruby runtime = context.runtime;
        int oldFlags = getFlagsOrRaise(runtime, fd);
        setFlagsOrRaise(runtime, fd, oldFlags | UnixDomainNative.O_NONBLOCK);
        try {
            UnixDomainNative.RecvFromResult result;
            try {
                result = UnixDomainContext.blocking(context, fd, "recvfrom",
                        () -> UnixDomainNative.recvFrom(fd, len));
            } catch (Exception e) {
                int errno = UnixDomainContext.lastErrno(context);
                if (errno == UnixDomainNative.EAGAIN) return null;
                throw runtime.newErrnoFromInt(errno, "recvfrom(2)");
            }
            return new DgramReceived(runtime.newString(new ByteList(result.data, false)), result.srcPath);
        } finally {
            setFlagsOrRaise(runtime, fd, oldFlags);
        }
    }

    private static int getFlagsOrRaise(Ruby runtime, int fd) {
        try {
            return UnixDomainNative.getFlags(fd);
        } catch (UnixDomainNative.NativeException ne) {
            throw runtime.newErrnoFromInt(ne.errno, "fcntl(2)");
        }
    }

    private static void setFlagsOrRaise(Ruby runtime, int fd, int flags) {
        try {
            UnixDomainNative.setFlags(fd, flags);
        } catch (UnixDomainNative.NativeException ne) {
            throw runtime.newErrnoFromInt(ne.errno, "fcntl(2)");
        }
    }
}
