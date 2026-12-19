package com.li.lipicturecloud.infrastructure.document;

import javax.xml.stream.XMLStreamException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

/** 读超过 max 字节即抛 LimitExceeded，防 zip 炸弹（需求038 D-05）。 */
final class LimitedInputStream extends FilterInputStream {
    static final class LimitExceeded extends IOException {
        LimitExceeded() { super("limit exceeded"); }
    }

    private final long max;
    private long count;

    LimitedInputStream(InputStream in, long max) {
        super(in);
        this.max = max;
    }

    @Override public int read() throws IOException {
        int b = super.read();
        if (b >= 0 && ++count > max) throw new LimitExceeded();
        return b;
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException {
        int n = super.read(buffer, offset, length);
        if (n > 0 && (count += n) > max) throw new LimitExceeded();
        return n;
    }

    /** StAX 会把底层 IOException 包进 XMLStreamException，这里沿着 cause 和 nested 往下找。 */
    static boolean causedBy(Throwable error) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = error; t != null && seen.add(t); ) {
            if (t instanceof LimitExceeded) return true;
            Throwable next = t.getCause();
            if (next == null && t instanceof XMLStreamException x) next = x.getNestedException();
            t = next;
        }
        return false;
    }
}
