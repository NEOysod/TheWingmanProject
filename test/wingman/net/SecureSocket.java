package wingman.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** For the attack tests: a stranger who got through the encrypted opening, and can then send any bytes at all. */
public final class SecureSocket extends Socket {
    private final Socket bare = new Socket();
    private final SecureIO io;

    public SecureSocket(String address, int port) throws IOException {
        bare.connect(new InetSocketAddress(address, port), 2000);
        io = SecureIO.join(new StreamIO(bare), "", null);
        bare.setSoTimeout(3000);
    }

    @Override public InputStream getInputStream() {
        return new InputStream() {
            public int read() throws IOException { byte[] b = new byte[1]; return read(b, 0, 1) < 0 ? -1 : b[0] & 0xFF; }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                try { return io.read(b, off, len); } catch (IOException e) { if ("closed".equals(e.getMessage())) return -1; throw e; }
            }
        };
    }
    @Override public OutputStream getOutputStream() {
        return new OutputStream() {
            public void write(int b) throws IOException { write(new byte[] { (byte) b }, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws IOException { io.write(b, off, len); }
        };
    }
    @Override public void setSoTimeout(int ms) throws java.net.SocketException { bare.setSoTimeout(ms); }
    @Override public boolean isClosed() { return bare.isClosed(); }
    @Override public void close() { io.close(); }
}
