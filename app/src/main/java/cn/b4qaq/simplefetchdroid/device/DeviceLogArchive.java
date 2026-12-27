package cn.b4qaq.simplefetchdroid.device;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 只读解析手环日志归档（tar.gz / zip），提取当前运行日志 offlinelog/tmp.log。
 *  设备提供的路径绝不写回磁盘，避免路径穿越。 */
public final class DeviceLogArchive {
    private DeviceLogArchive() {}

    public static byte[] extractCurrentDeviceLog(byte[] archive) {
        if (archive == null || archive.length < 2) return null;
        try {
            byte[] decoded = (archive[0] == 0x1f && archive[1] == 0x8b)
                    ? gunzip(archive) : archive;
            if (decoded.length >= 2 && decoded[0] == 0x50 && decoded[1] == 0x4b) {
                return fromZip(decoded);
            }
            return fromTar(decoded);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static byte[] gunzip(byte[] data) throws IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(data))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = gz.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] fromZip(byte[] data) throws IOException {
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                if (e.isDirectory()) continue;
                if (isTarget(e.getName())) return readAll(zis);
            }
        }
        return null;
    }

    private static byte[] fromTar(byte[] data) {
        int pos = 0;
        while (pos + 512 <= data.length) {
            byte[] block = new byte[512];
            System.arraycopy(data, pos, block, 0, 512);
            String name = cstr(block, 0, 100);
            if (name.isEmpty()) break; // 归档尾部全零块
            // 处理 GNU tar 长文件名前缀
            String prefix = cstr(block, 345, 155);
            String full = prefix.isEmpty() ? name : (prefix + "/" + name);
            long size = parseOctal(block, 124, 12);
            pos += 512;
            if (size < 0 || pos + size > data.length) break;
            if (isTarget(full)) {
                byte[] out = new byte[(int) size];
                System.arraycopy(data, pos, out, 0, out.length);
                return out;
            }
            pos += ((size + 511) / 512) * 512;
        }
        return null;
    }

    private static boolean isTarget(String entryName) {
        String normalized = entryName.replace('\\', '/').toLowerCase(Locale.US);
        return normalized.equals("offlinelog/tmp.log") || normalized.endsWith("/offlinelog/tmp.log");
    }

    private static String cstr(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && end < b.length && b[end] != 0) end++;
        return new String(b, off, end - off, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] b, int off, int len) {
        long v = 0;
        for (int i = off; i < off + len && i < b.length; i++) {
            int c = b[i] & 0xff;
            if (c == 0 || c == ' ') break;
            if (c < '0' || c > '7') return -1;
            v = v * 8 + (c - '0');
        }
        return v;
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
