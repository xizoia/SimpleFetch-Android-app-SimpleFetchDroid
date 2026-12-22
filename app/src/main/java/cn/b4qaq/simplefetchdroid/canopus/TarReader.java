package cn.b4qaq.simplefetchdroid.canopus;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 精简 TAR (ustar) 读取器：只需要把 Canopus 模块包里的所有普通文件读进内存。
 * <p>
 * TAR 每条目 512 字节头：name[0,100)、size[124,136) 八进制、typeflag[156]，
 * 内容按 512 字节对齐；以两个全 0 块结束。不支持符号链接/目录（拒绝），
 * 防止路径穿越（拒绝绝对路径与 ..）。
 */
public final class TarReader {

    private TarReader() {}

    public static final class Entry {
        public final String name;
        public final byte[] data;
        Entry(String name, byte[] data) { this.name = name; this.data = data; }
    }

    /** 解析 tar 字节，返回规范化路径 → 内容。失败抛 FormatException。 */
    public static Map<String, byte[]> read(byte[] tar) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        int pos = 0;
        while (pos + 512 <= tar.length) {
            byte[] header = java.util.Arrays.copyOfRange(tar, pos, pos + 512);
            if (isAllZero(header)) break; // 结束块

            String rawName = readString(header, 0, 100);
            String prefix = readString(header, 345, 155);
            String name = prefix.isEmpty() ? rawName : prefix + "/" + rawName;
            long size = parseOctal(header, 124, 12);
            int typeFlag = header[156] & 0xff;

            if (size < 0 || size > Integer.MAX_VALUE) {
                throw new CpcProtocol.FormatException("Invalid tar entry size: " + name);
            }
            // 只接受普通文件（'0' 或 '\0'），拒绝目录/符号链接等
            if (typeFlag != 0 && typeFlag != '0') {
                throw new CpcProtocol.FormatException("Unsupported tar entry type " + typeFlag + ": " + name);
            }
            String canonical = canonical(name);
            if (files.containsKey(canonical)) {
                throw new CpcProtocol.FormatException("Duplicate tar entry: " + canonical);
            }
            int dataStart = pos + 512;
            if (dataStart + size > tar.length) {
                throw new CpcProtocol.FormatException("Truncated tar entry: " + name);
            }
            files.put(canonical, java.util.Arrays.copyOfRange(tar, dataStart, dataStart + (int) size));
            pos = dataStart + ((int) size + 511) / 512 * 512;
        }
        return files;
    }

    private static String canonical(String value) {
        if (value.isEmpty() || value.startsWith("/") || value.contains("\\") || value.indexOf('\0') >= 0) {
            throw new CpcProtocol.FormatException("Invalid tar path: " + value);
        }
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new CpcProtocol.FormatException("Invalid tar path: " + value);
            }
        }
        return value;
    }

    private static boolean isAllZero(byte[] b) {
        for (byte value : b) if (value != 0) return false;
        return true;
    }

    private static String readString(byte[] b, int off, int len) {
        int end = off;
        int limit = off + len;
        while (end < limit && b[end] != 0) end++;
        return new String(b, off, end - off, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] b, int off, int len) {
        long value = 0;
        for (int i = 0; i < len; i++) {
            int c = b[off + i] & 0xff;
            if (c == 0 || c == ' ') continue;
            if (c < '0' || c > '7') throw new CpcProtocol.FormatException("Invalid octal in tar header");
            value = value * 8 + (c - '0');
        }
        return value;
    }
}
