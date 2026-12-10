package io.github.bootimginspector;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

public class BootParser {

    public interface Progress {
        void on(String msg);
    }

    public interface Source {
        long size();

        String name();

        InputStream open(long offset, long length) throws IOException;
    }

    public static class Row {
        public final String key;
        public final String value;
        public final boolean big;

        Row(String key, String value) {
            this(key, value, false);
        }

        Row(String key, String value, boolean big) {
            this.key = key;
            this.value = value;
            this.big = big;
        }
    }

    public static class Section {
        public final String title;
        public final List<Row> rows = new ArrayList<>();

        Section(String title) {
            this.title = title;
        }

        Section add(String k, String v) {
            rows.add(new Row(k, v, false));
            return this;
        }

        Section add(String k, String v, boolean big) {
            rows.add(new Row(k, v, big));
            return this;
        }
    }

    public static class Report {
        public final List<Section> sections = new ArrayList<>();
        public String release = "";
        public String buildDate = "";

        public String plainText() {
            StringBuilder sb = new StringBuilder();
            for (Section s : sections) {
                sb.append("[").append(s.title).append("]\n");
                for (Row r : s.rows) sb.append(r.key).append(": ").append(r.value).append("\n");
                sb.append("\n");
            }
            return sb.toString().trim();
        }
    }

    private static final byte[] MAGIC_BOOT = "ANDROID!".getBytes();
    private static final byte[] MAGIC_VENDOR = "VNDRBOOT".getBytes();
    private static final byte[] NEEDLE = "Linux version ".getBytes();

    public static Report parse(Source src, Progress p) throws Exception {
        long fileSize = src.size();

        byte[] head = new byte[8192];
        int headLen;
        try (InputStream in = src.open(0, 8192)) {
            if (in == null) throw new IOException("无法打开文件");
            headLen = readUpTo(in, head);
        }
        if (headLen < 512) throw new IOException("文件过小，不是有效镜像");

        p.on("计算 SHA-256…");
        String sha = sha256(src);

        long effSize = fileSize > 0 ? fileSize : (768L << 20);
        Report rep = new Report();
        Section kernel = new Section("内核");
        Section header = new Section("镜像头");
        Section file = new Section("文件");

        String banner = null;
        boolean isVendor = false;

        if (startsWith(head, MAGIC_BOOT)) {
            int hv = u32(head, 0x28);
            int hs = u32(head, 0x14);
            boolean modern = (hv == 3 || hv == 4) && hs >= 512 && hs <= 8192;

            int pageSize = modern ? 4096 : u32(head, 0x24);
            if (pageSize < 512 || (pageSize & (pageSize - 1)) != 0) pageSize = 2048;

            int kernelSize = u32(head, 0x08);
            int ramdiskSize = modern ? u32(head, 0x0C) : u32(head, 0x10);
            int secondSize = modern ? 0 : u32(head, 0x18);
            int osVersion = modern ? u32(head, 0x10) : u32(head, 0x2C);
            String cmdline = modern
                    ? cstr(head, 0x2C, 1536)
                    : (cstr(head, 0x40, 512) + " " + cstr(head, 0x260, 1024)).trim();
            String board = modern ? "" : cstr(head, 0x30, 16);

            long kernelOff = modern ? align(hs, 4096) : pageSize;
            if (kernelOff <= 0 || kernelOff > (1L << 24)) kernelOff = pageSize;

            header.add("类型", "ANDROID! · boot header v" + hv);
            header.add("页大小", pageSize + " bytes");
            header.add("内核长度", kernelSize > 0 ? kernelSize + " bytes (" + human(kernelSize) + ")" : "0");
            header.add("内核偏移", "0x" + Long.toHexString(kernelOff).toUpperCase(Locale.US));
            header.add("ramdisk",
                    ramdiskSize > 0 ? ramdiskSize + " bytes (" + human(ramdiskSize) + ")" : "无 · 已拆分到 vendor_boot");
            if (!modern && secondSize > 0) header.add("second", secondSize + " bytes");
            if (osVersion != 0) header.add("os_version", decodeOsVersion(osVersion));
            if (!board.isEmpty()) header.add("board", board);
            header.add("cmdline", cmdline.isEmpty() ? "（空）" : cmdline);

            if (kernelSize > 0 && effSize > kernelOff) {
                p.on("识别内核格式…");
                byte[] km = new byte[64];
                int kn;
                try (InputStream in = open(src, kernelOff, 64)) {
                    kn = readUpTo(in, km);
                }
                String comp = detectComp(km, kn);
                header.add("内核格式", comp);

                p.on("扫描内核 version banner…");
                banner = scanKernel(src, kernelOff, kernelSize, comp, p);
                if (banner == null) {
                    p.on("内核区内未命中，回退整文件扫描…");
                    banner = scanWhole(src, Math.min(effSize, 768L << 20), p);
                }
            }

            if (ramdiskSize > 0) {
                long rOff = kernelOff + align(kernelSize, pageSize);
                byte[] rm = new byte[16];
                int rn;
                try (InputStream in = open(src, rOff, 16)) {
                    rn = readUpTo(in, rm);
                }
                header.add("ramdisk 格式", detectComp(rm, rn));
            }
        } else if (startsWith(head, MAGIC_VENDOR)) {
            isVendor = true;
            int hv = u32(head, 0x08);
            int pageSize = u32(head, 0x0C);
            int vSize = u32(head, 0x18);
            String cmdline = cstr(head, 0x1C, 2048);
            String board = cstr(head, 0x820, 16);
            int hs = u32(head, 0x830);
            int dtbSize = u32(head, 0x834);
            if (pageSize <= 0) pageSize = 4096;

            header.add("类型", "VNDRBOOT · vendor_boot v" + hv);
            header.add("页大小", pageSize + " bytes");
            header.add("头长度", hs + " bytes");
            header.add("vendor_ramdisk", vSize > 0 ? vSize + " bytes (" + human(vSize) + ")" : "无");
            header.add("dtb", dtbSize > 0 ? dtbSize + " bytes" : "无");
            if (!board.isEmpty()) header.add("board", board);
            header.add("cmdline", cmdline.isEmpty() ? "（空）" : cmdline);

            if (vSize > 0) {
                byte[] rm = new byte[16];
                int rn;
                try (InputStream in = open(src, align(hs, pageSize), 16)) {
                    rn = readUpTo(in, rm);
                }
                header.add("ramdisk 格式", detectComp(rm, rn));
            }

            p.on("全文件扫描 version banner…");
            banner = scanWhole(src, Math.min(effSize, 768L << 20), p);
        } else {
            header.add("类型", "未识别 boot 头 · 按原始内核 / 分区镜像处理");
            String comp = detectComp(head, headLen);
            if (!comp.startsWith("未识别")) header.add("文件格式", comp);
            p.on("扫描 version banner…");
            banner = scanWhole(src, Math.min(effSize, 768L << 20), p);
        }

        if (banner != null && !banner.isEmpty()) {
            fillKernel(kernel, banner);
            for (Row r : kernel.rows) if (r.big) rep.release = r.value;
            for (Row r : kernel.rows) if (r.key.startsWith("构建时间 (UTC)")) rep.buildDate = r.value;
            kernel.add("完整 banner", banner);
        } else {
            kernel.add("状态", "未找到 Linux version banner");
            kernel.add("提示", isVendor ? "vendor_boot 分区不含内核，请同时选择 boot 分区镜像" : "可能为加密镜像、未知压缩方式，或不含内核的分区");
        }

        p.on("检查 AVB 签名…");
        String avb = avbInfo(src, fileSize);
        if (avb != null) header.add("AVB", avb);

        file.add("文件名", src.name());
        file.add("大小", fileSize > 0 ? fileSize + " bytes (" + human(fileSize) + ")" : "未知");
        file.add("SHA-256", sha);

        rep.sections.add(kernel);
        rep.sections.add(header);
        rep.sections.add(file);
        return rep;
    }

    private static void fillKernel(Section k, String banner) {
        String rel = null;
        String user = null;
        String toolchain = null;
        String rest = "";

        Matcher m = Pattern.compile("Linux version (\\S+) \\(([^)]*)\\) \\(((?:[^()]|\\([^()]*\\))*)\\) (.*)").matcher(banner);
        if (m.find()) {
            rel = m.group(1);
            user = m.group(2);
            toolchain = m.group(3);
            rest = m.group(4).trim();
        } else {
            Matcher m2 = Pattern.compile("Linux version (\\S+)").matcher(banner);
            if (m2.find()) rel = m2.group(1);
        }
        if (rel == null) {
            k.add("状态", "banner 格式异常");
            return;
        }

        String dateStr = extractDate(rest);
        String verNoDate = dateStr == null ? rest : rest.replace(dateStr, "").replaceAll("\\s+", " ").trim();
        long t = parseDate(dateStr);

        k.add("uname -r", rel, true);
        if (t > 0) {
            k.add("构建时间 (UTC)", fmt(t, "UTC"));
            k.add("构建时间 (本地)", fmt(t, null));
        } else if (dateStr != null) {
            k.add("构建时间 (原始)", dateStr);
        }
        if (!verNoDate.isEmpty() && dateStr != null) {
            k.add("uname -v", (verNoDate + " " + dateStr).trim());
            String compact = verNoDate.replaceFirst("^#\\d+\\s+", "") + " " + dateStr;
            k.add("版本+时间串", compact.trim());
        }
        if (!verNoDate.isEmpty()) k.add("版本号", verNoDate);
        if (user != null && !user.isEmpty()) k.add("构建账号", user);
        if (toolchain != null) k.add("编译器", clean(toolchain));

        String uname = ("Linux localhost " + rel + " " + verNoDate + " " + (dateStr == null ? "" : dateStr) + " aarch64").replaceAll("\\s+", " ").trim();
        k.add("uname -a", uname);

        StringBuilder tag = new StringBuilder();
        Matcher tm = Pattern.compile("-android(\\d+)-(\\d+\\.\\d+)").matcher(rel);
        if (tm.find()) {
            String base = rel.substring(0, rel.indexOf("-android"));
            tag.append("Android ").append(tm.group(1)).append(" GKI ").append(base).append(" · 基线 ").append(base).append("-").append(tm.group(2));
        }
        Matcher cm = Pattern.compile("-g([0-9a-f]{8,40})").matcher(rel);
        if (cm.find()) tag.append(tag.length() > 0 ? "\n" : "").append("commit g").append(cm.group(1));
        Matcher bm = Pattern.compile("-ab(\\d+)").matcher(rel);
        if (bm.find()) tag.append(tag.length() > 0 ? "\n" : "").append("Android build ab").append(bm.group(1));
        if (tag.length() > 0) k.add("来源标识", tag.toString());
    }

    private static String extractDate(String s) {
        if (s == null) return null;
        Matcher m = Pattern.compile("[A-Z][a-z]{2} [A-Z][a-z]{2}\\s+\\d{1,2} \\d{2}:\\d{2}:\\d{2} [A-Za-z0-9/_+:\\-]+ \\d{4}").matcher(s);
        return m.find() ? m.group() : null;
    }

    private static long parseDate(String s) {
        if (s == null) return 0;
        String norm = s.replaceAll("\\s+", " ");
        for (String f : new String[]{"EEE MMM d HH:mm:ss zzz yyyy", "EEE MMM d HH:mm:ss Z yyyy"}) {
            try {
                SimpleDateFormat df = new SimpleDateFormat(f, Locale.US);
                df.setLenient(true);
                Date d = df.parse(norm);
                if (d != null) return d.getTime() / 1000;
            } catch (Exception ignored) {
            }
        }
        return 0;
    }

    private static String fmt(long epoch, String tz) {
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss (EEE)", Locale.US);
        df.setTimeZone(tz == null ? TimeZone.getDefault() : TimeZone.getTimeZone(tz));
        String zone = tz == null
                ? "UTC" + offsetOf(System.currentTimeMillis())
                : "UTC";
        return df.format(new Date(epoch * 1000L)) + " " + zone;
    }

    private static String offsetOf(long now) {
        int off = TimeZone.getDefault().getOffset(now) / 60000;
        int h = off / 60;
        int mi = Math.abs(off % 60);
        if (mi == 0) return (h >= 0 ? "+" : "") + h;
        return (h >= 0 ? "+" : "") + h + ":" + String.format(Locale.US, "%02d", mi);
    }

    private static String decodeOsVersion(int v) {
        int a = (v >> 25) & 0x7F;
        int b = (v >> 18) & 0x7F;
        int c = (v >> 11) & 0x7F;
        int y = ((v >> 4) & 0x7F) + 2000;
        int mo = v & 0x0F;
        String patch = (mo >= 1 && mo <= 12) ? String.format(Locale.US, "%d-%02d", y, mo) : "未设置";
        return a + "." + b + "." + c + " · 安全补丁 " + patch;
    }

    private static String scanKernel(Source src, long off, int size, String comp, Progress p) {
        InputStream raw = null;
        try {
            raw = open(src, off, size);
            InputStream in;
            if ("GZIP".equals(comp)) {
                in = new GZIPInputStream(new BufferedInputStream(raw, 1 << 16), 1 << 16);
            } else if ("LZ4".equals(comp)) {
                in = new Lz4FrameInputStream(new BufferedInputStream(raw, 1 << 16));
            } else if ("ARM64 Image（未压缩）".equals(comp) || comp.startsWith("未识别") || comp.startsWith("CPIO") || comp.startsWith("ELF")) {
                in = new BufferedInputStream(raw, 1 << 16);
            } else {
                return null;
            }
            try {
                return scanBanner(in, 1L << 31, p);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (raw != null) {
                try {
                    raw.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String scanWhole(Source src, long limit, Progress p) {
        try (InputStream in = new BufferedInputStream(src.open(0, limit), 1 << 16)) {
            return scanBanner(in, limit, p);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String scanBanner(InputStream in, long limit, Progress p) throws IOException {
        byte[] buf = new byte[1 << 17];
        int len = 0;
        long total = 0;
        long nextReport = 8L << 20;
        while (true) {
            int n = in.read(buf, len, buf.length - len);
            if (n < 0) return null;
            len += n;
            total += n;
            if (total > limit) return null;

            for (int i = 0; i + NEEDLE.length < len; i++) {
                if (!matchAt(buf, i, NEEDLE)) continue;
                int j = i + NEEDLE.length;
                byte c = buf[j];
                if (c < '0' || c > '9') continue;
                return readString(in, buf, i, len);
            }

            int keep = NEEDLE.length + 8;
            if (len > keep) {
                System.arraycopy(buf, len - keep, buf, 0, keep);
                len = keep;
            }
            if (p != null && total >= nextReport) {
                p.on("扫描中… 已读 " + human(total));
                nextReport += 8L << 20;
            }
        }
    }

    private static String readString(InputStream in, byte[] buf, int from, int len) throws IOException {
        StringBuilder sb = new StringBuilder();
        int i = from;
        byte[] one = new byte[1];
        while (sb.length() < 600) {
            byte b;
            if (i < len) {
                b = buf[i++];
            } else {
                if (in.read(one, 0, 1) < 0) break;
                b = one[0];
            }
            if (b == 0) break;
            sb.append((char) (b & 0xFF));
        }
        return sb.toString();
    }

    private static boolean matchAt(byte[] b, int off, byte[] pat) {
        for (int i = 0; i < pat.length; i++) if (b[off + i] != pat[i]) return false;
        return true;
    }

    private static String detectComp(byte[] b, int n) {
        if (n >= 2 && (b[0] & 0xFF) == 0x1F && (b[1] & 0xFF) == 0x8B) return "GZIP";
        if (n >= 4 && (b[0] & 0xFF) == 0x04 && (b[1] & 0xFF) == 0x22 && (b[2] & 0xFF) == 0x4D && (b[3] & 0xFF) == 0x18) return "LZ4";
        if (n >= 4 && (b[0] & 0xFF) == 0x02 && (b[1] & 0xFF) == 0x21 && (b[2] & 0xFF) == 0x4C && (b[3] & 0xFF) == 0x18) return "LZ4 (legacy)";
        if (n >= 4 && (b[0] & 0xFF) == 0x28 && (b[1] & 0xFF) == 0xB5 && (b[2] & 0xFF) == 0x2F && (b[3] & 0xFF) == 0xFD) return "ZSTD";
        if (n >= 6 && (b[0] & 0xFF) == 0xFD && b[1] == '7' && b[2] == 'z' && b[3] == 'X' && b[4] == 'Z' && b[5] == 0) return "XZ";
        if (n >= 3 && b[0] == 'B' && b[1] == 'Z' && b[2] == 'h') return "BZIP2";
        if (n >= 3 && (b[0] & 0xFF) == 0x5D && b[1] == 0 && b[2] == 0) return "LZMA";
        if (n >= 0x40 && b[0x38] == 'A' && b[0x39] == 'R' && b[0x3A] == 'M' && b[0x3B] == 0x64) return "ARM64 Image（未压缩）";
        if (n >= 4 && b[0] == 0x7F && b[1] == 'E' && b[2] == 'L' && b[3] == 'F') return "ELF";
        if (n >= 6 && b[0] == '0' && b[1] == '7' && b[2] == '0' && b[3] == '7' && b[4] == '0' && b[5] == '1') return "CPIO（ramdisk）";
        return "未识别（按未压缩处理）";
    }

    private static String avbInfo(Source src, long size) {
        if (size < 64) return null;
        try (InputStream in = open(src, size - 64, 64)) {
            byte[] b = new byte[64];
            if (readUpTo(in, b) < 64) return null;
            if (b[0] != 'A' || b[1] != 'V' || b[2] != 'B' || b[3] != 'f') return null;
            int maj = (int) u32be(b, 4);
            int min = (int) u32be(b, 8);
            long orig = u64be(b, 12);
            long vOff = u64be(b, 20);
            long vSize = u64be(b, 28);
            return "已签名 · footer v" + maj + "." + min + "\n原始镜像 " + orig + " bytes · vbmeta@" + vOff + " (" + vSize + " bytes)";
        } catch (Throwable t) {
            return null;
        }
    }

    private static String clean(String s) {
        String r = s.replaceAll("\\(https?://[^)]*\\)", " ")
                .replaceAll("\\s+", " ")
                .replaceAll("\\s+,", ",")
                .trim();
        return r;
    }

    private static long align(long v, int page) {
        if (v <= 0) return 0;
        long a = page <= 0 ? 4096 : page;
        return (v + a - 1) / a * a;
    }

    static String human(long n) {
        if (n < 1024) return n + " B";
        double v = n / 1024.0;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = 0;
        while (v >= 1024 && i < u.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.US, "%.2f %s", v, u[i]);
    }

    private static String sha256(Source src) {
        try (InputStream in = new BufferedInputStream(src.open(0, src.size()), 1 << 16)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "计算失败";
        }
    }

    private static InputStream open(Source src, long off, long len) throws IOException {
        InputStream in = src.open(off, len);
        if (in == null) throw new IOException("无法打开文件");
        return new Limited(in, len);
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

    private static int readUpTo(InputStream in, byte[] b) throws IOException {
        int done = 0;
        while (done < b.length) {
            int n = in.read(b, done, b.length - done);
            if (n < 0) break;
            done += n;
        }
        return done;
    }


    private static boolean startsWith(byte[] b, byte[] p) {
        if (b.length < p.length) return false;
        for (int i = 0; i < p.length; i++) if (b[i] != p[i]) return false;
        return true;
    }

    private static int u32(byte[] b, int off) {
        if (off + 4 > b.length) return 0;
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8) | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static long u32be(byte[] b, int off) {
        return ((long) (b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static long u64be(byte[] b, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }

    private static long u64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (b[off + i] & 0xFF);
        return v;
    }

    private static String cstr(byte[] b, int off, int max) {
        if (off >= b.length) return "";
        int end = Math.min(b.length, off + max);
        StringBuilder sb = new StringBuilder();
        int i = off;
        while (i < end && b[i] != 0) {
            sb.append((char) (b[i] & 0xFF));
            i++;
        }
        return sb.toString().trim();
    }

    static class Limited extends InputStream {
        private final InputStream in;
        private long left;

        Limited(InputStream in, long len) {
            this.in = in;
            this.left = len;
        }

        @Override
        public int read() throws IOException {
            if (left <= 0) return -1;
            int v = in.read();
            if (v >= 0) left--;
            return v;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (left <= 0) return -1;
            int n = in.read(b, off, (int) Math.min(len, left));
            if (n > 0) left -= n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = in.skip(Math.min(n, left));
            if (s > 0) left -= s;
            return s;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}