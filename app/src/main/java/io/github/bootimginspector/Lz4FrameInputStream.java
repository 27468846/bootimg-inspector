package io.github.bootimginspector;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

public class Lz4FrameInputStream extends InputStream {

    private static final int MAGIC = 0x184D2204;
    private static final int SKIPPABLE_MIN = 0x184D2A50;
    private static final int SKIPPABLE_MAX = 0x184D2A5F;

    private final InputStream src;
    private byte[] out = new byte[0];
    private int outPos = 0;
    private int outLen = 0;
    private byte[] hist = new byte[0];
    private boolean finished = false;
    private boolean blockChecksum = false;
    private boolean contentChecksum = false;
    private int maxBlock = 4 << 20;

    public Lz4FrameInputStream(InputStream in) throws IOException {
        this.src = in;
        readFrameHeader();
    }

    private void readFrameHeader() throws IOException {
        int magic = readInt();
        while (magic >= SKIPPABLE_MIN && magic <= SKIPPABLE_MAX) {
            long len = readInt() & 0xFFFFFFFFL;
            skipFully(src, len);
            magic = readInt();
        }
        if (magic != MAGIC) throw new IOException("not an lz4 frame stream");

        int flg = readByte();
        int bd = readByte();
        boolean contentSize = (flg & 0x08) != 0;
        blockChecksum = (flg & 0x10) != 0;
        contentChecksum = (flg & 0x04) != 0;
        boolean dictId = (flg & 0x01) != 0;

        int b = (bd >>> 4) & 0x07;
        if (b == 4) maxBlock = 64 << 10;
        else if (b == 5) maxBlock = 256 << 10;
        else if (b == 6) maxBlock = 1 << 20;
        else maxBlock = 4 << 20;

        if (contentSize) readLong();
        if (dictId) readInt();
        readByte();
    }

    private boolean loadBlock() throws IOException {
        if (finished) return false;
        int size;
        try {
            size = readInt();
        } catch (EOFException e) {
            finished = true;
            return false;
        }
        if (size == 0) {
            if (contentChecksum) readInt();
            finished = true;
            return false;
        }
        boolean raw = (size & 0x80000000) != 0;
        int len = size & 0x7FFFFFFF;
        byte[] block = new byte[len];
        readFully(src, block, 0, len);
        if (blockChecksum) readInt();

        int start = hist.length;
        byte[] dst = new byte[start + maxBlock];
        System.arraycopy(hist, 0, dst, 0, start);
        int op;
        if (raw) {
            System.arraycopy(block, 0, dst, start, len);
            op = start + len;
        } else {
            op = decodeBlock(block, len, dst, start);
        }
        int keep = Math.min(65536, op);
        byte[] nh = new byte[keep];
        System.arraycopy(dst, op - keep, nh, 0, keep);
        hist = nh;
        out = dst;
        outPos = start;
        outLen = op;
        return true;
    }

    private int decodeBlock(byte[] in, int inLen, byte[] dst, int start) throws IOException {
        int ip = 0;
        int op = start;
        while (ip < inLen) {
            int token = in[ip++] & 0xFF;
            int lit = token >>> 4;
            if (lit == 15) {
                int s;
                do {
                    s = in[ip++] & 0xFF;
                    lit += s;
                } while (s == 255);
            }
            if (lit > 0) {
                if (op + lit > dst.length || ip + lit > inLen) throw new IOException("bad lz4 literal");
                System.arraycopy(in, ip, dst, op, lit);
                ip += lit;
                op += lit;
            }
            if (ip >= inLen) break;
            int offset = (in[ip] & 0xFF) | ((in[ip + 1] & 0xFF) << 8);
            ip += 2;
            if (offset == 0 || offset > op) throw new IOException("bad lz4 offset");
            int match = token & 0x0F;
            if (match == 15) {
                int s;
                do {
                    s = in[ip++] & 0xFF;
                    match += s;
                } while (s == 255);
            }
            match += 4;
            int from = op - offset;
            if (op + match > dst.length) throw new IOException("bad lz4 match length");
            for (int i = 0; i < match; i++) dst[op + i] = dst[from + i];
            op += match;
        }
        return op;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n < 0 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        while (outPos >= outLen) {
            if (!loadBlock()) return -1;
        }
        int n = Math.min(len, outLen - outPos);
        System.arraycopy(out, outPos, b, off, n);
        outPos += n;
        return n;
    }

    @Override
    public void close() throws IOException {
        src.close();
    }

    private int readByte() throws IOException {
        int v = src.read();
        if (v < 0) throw new EOFException();
        return v;
    }

    private int readInt() throws IOException {
        byte[] b = new byte[4];
        readFully(src, b, 0, 4);
        return (b[0] & 0xFF) | ((b[1] & 0xFF) << 8) | ((b[2] & 0xFF) << 16) | ((b[3] & 0xFF) << 24);
    }

    private long readLong() throws IOException {
        byte[] b = new byte[8];
        readFully(src, b, 0, 8);
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (b[i] & 0xFF);
        return v;
    }

    static void readFully(InputStream in, byte[] b, int off, int len) throws IOException {
        int done = 0;
        while (done < len) {
            int n = in.read(b, off + done, len - done);
            if (n < 0) throw new EOFException();
            done += n;
        }
    }

    static void skipFully(InputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) return;
                s = 1;
            }
            n -= s;
        }
    }
}