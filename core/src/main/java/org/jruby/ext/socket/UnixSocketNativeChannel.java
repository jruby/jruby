package org.jruby.ext.socket;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channel;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;

/**
 * Reads and writes a connected JEP-380 unix SocketChannel through FFM on its real fd. SocketChannelImpl's own
 * read and write are interruptible channel calls, and an interrupt closes the channel, so Thread#raise or Timeout
 * would close the socket. These calls never block (MSG_DONTWAIT): the caller waits for readiness as for any
 * nonblocking channel, where Thread#kill can wake it. Open and closed state is the owning channel's.
 *
 * @author Troy Mallory (CufeHaco) - JEP-380/FFM unix socket support (jruby/jruby#9040)
 */
public final class UnixSocketNativeChannel implements ReadableByteChannel, WritableByteChannel {
    private final Channel owner;
    private final int fd;

    public UnixSocketNativeChannel(Channel owner, int fd) {
        this.owner = owner;
        this.fd = fd;
    }

    @Override
    public boolean isOpen() {
        return owner.isOpen();
    }

    @Override
    public void close() throws IOException {
        owner.close();
    }

    @Override
    public int read(ByteBuffer dst) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        // EAGAIN is possible: this fd is normally blocking, but recv_nonblock/
        // read_nonblock flip the owning SocketChannel (and so the shared fd)
        // non-blocking around the call. It used to surface as IOError.
        return UnixFdChannel.readResult(UnixFdChannel.rawRead(fd, dst));
    }

    @Override
    public int write(ByteBuffer src) throws IOException {
        if (!isOpen()) throw new ClosedChannelException();
        return UnixFdChannel.writeResult(UnixFdChannel.rawWrite(fd, src));
    }
}
