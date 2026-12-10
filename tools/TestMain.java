import io.github.bootimginspector.BootParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.zip.GZIPOutputStream;

public class TestMain {

    static class FileSource implements BootParser.Source {
        final File f;

        FileSource(File f) {
            this.f = f;
        }

        public long size() {
            return f.length();
        }

        public String name() {
            return f.getName();
        }

        public InputStream open(long off, long len) throws java.io.IOException {
            final RandomAccessFile raf = new RandomAccessFile(f, "r");
            raf.seek(off);
            final long[] left = {len};
            return new FilterInputStream(new java.io.BufferedInputStream(new java.io.FileInputStream(raf.getFD()), 65536)) {
                public int read() throws java.io.IOException {
                    if (left[0] <= 0) return -1;
                    int v = super.read();
                    if (v >= 0) left[0]--;
                    return v;
                }

                public int read(byte[] b, int o, int l) throws java.io.IOException {
                    if (left[0] <= 0) return -1;
                    int n = super.read(b, o, (int) Math.min(l, left[0]));
                    if (n > 0) left[0] -= n;
                    return n;
                }
            };
        }
    }

    static class ByteSource implements BootParser.Source {
        final byte[] data;
        final String name;

        ByteSource(byte[] data, String name) {
            this.data = data;
            this.name = name;
        }

        public long size() {
            return data.length;
        }

        public String name() {
            return name;
        }

        public InputStream open(long off, long len) {
            int o = (int) off;
            int l = (int) Math.min(len, data.length - off);
            return new ByteArrayInputStream(data, o, Math.max(l, 0));
        }
    }

    static final String FAKE_RELEASE = "5.15.144-android13-8-00007-gabc123def456-ab99999999";

    static byte[] fakeImage(boolean gzip) throws Exception {
        ByteArrayOutputStream ks = new ByteArrayOutputStream();
        ks.write(new byte[0x300]);
        String banner = "Linux version " + FAKE_RELEASE
                + " (build-user@build-host) (Android (8508608) clang version 14.0.7)"
                + " #1 SMP PREEMPT Tue Feb 13 18:52:32 UTC 2024";
        ks.write(banner.getBytes("UTF-8"));
        ks.write(new byte[]{0});
        byte[] kernel = ks.toByteArray();
        kernel[0x38] = 'A';
        kernel[0x39] = 'R';
        kernel[0x3A] = 'M';
        kernel[0x3B] = 0x64;

        byte[] payload = gzip ? gz(kernel) : kernel;
        byte[] img = new byte[4096 + payload.length];
        byte[] hdr = new byte[1584];
        System.arraycopy("ANDROID!".getBytes(), 0, hdr, 0, 8);
        putInt(hdr, 0x08, payload.length);
        putInt(hdr, 0x14, 1584);
        putInt(hdr, 0x28, 4);
        System.arraycopy(hdr, 0, img, 0, hdr.length);
        System.arraycopy(payload, 0, img, 4096, payload.length);
        return img;
    }

    static byte[] gz(byte[] in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(bos)) {
            g.write(in);
        }
        return bos.toByteArray();
    }

    static void putInt(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    static void selftest() throws Exception {
        int fails = 0;
        for (boolean gz : new boolean[]{false, true}) {
            BootParser.Report r = BootParser.parse(new ByteSource(fakeImage(gz), gz ? "gzip.img" : "raw.img"), m -> { });
            boolean ok = FAKE_RELEASE.equals(r.release) && r.buildDate.contains("2024-02-13 18:52:32");
            System.out.println((ok ? "PASS" : "FAIL") + "  " + (gz ? "gzip" : "raw ") + "  ->  " + r.release);
            if (!ok) {
                fails++;
                System.out.println(r.plainText());
            }
        }
        if (fails > 0) {
            System.out.println(fails + " case(s) failed");
            System.exit(1);
        }
        System.out.println("all cases passed");
    }

    public static void main(String[] a) throws Exception {
        if (a.length == 1 && "--selftest".equals(a[0])) {
            selftest();
            return;
        }
        if (a.length != 1) {
            System.out.println("usage: TestMain <image> | --selftest");
            System.exit(2);
        }
        BootParser.Report r = BootParser.parse(new FileSource(new File(a[0])), m -> { });
        System.out.println(r.plainText());
    }
}