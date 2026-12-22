package cn.b4qaq.simplefetchdroid.canopus;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Corona 资源包(zip) 解析 + 上限校验。移植自 OronBox corona_package.dart。
 * 识别 zip 内 corona.json / canora.json，format=canopus-resource-pack, formatVersion=1。
 */
public final class CoronaPackage {

    private CoronaPackage() {}

    public static final long MAX_BYTES = 64L * 1024 * 1024;
    public static final int MAX_ENTRIES = 16384;

    public static final class Manifest {
        public final String themeId;
        public final String name;
        Manifest(String themeId, String name) { this.themeId = themeId; this.name = name; }
    }

    /** 若字节是合法 Corona 资源包返回 manifest，否则返回 null（表示不是资源包）。 */
    public static Manifest inspect(byte[] bytes) {
        if (bytes.length == 0 || bytes.length > MAX_BYTES) return null;
        try {
            ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes));
            ZipEntry entry;
            int count = 0;
            Manifest result = null;
            while ((entry = zis.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) { zis.close(); return null; }
                String n = entry.getName();
                if (entry.isDirectory()) continue;
                if (n.equals("corona.json") || n.equals("canora.json")) {
                    byte[] buf = readAll(zis, 64 * 1024);
                    result = parseManifest(buf);
                    zis.close();
                    return result;
                }
                zis.closeEntry();
            }
            zis.close();
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    private static Manifest parseManifest(byte[] bytes) {
        try {
            JSONObject m = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            if (!"canopus-resource-pack".equals(m.opt("format")) || m.optInt("formatVersion", -1) != 1) {
                return null;
            }
            String themeId = m.optString("themeId", "");
            if (!themeId.matches("[a-z0-9_-]{1,64}")) return null;
            String name = m.has("name") && !m.isNull("name") ? m.optString("name") : null;
            return new Manifest(themeId, name);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] readAll(ZipInputStream zis, int limit) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int r;
        while ((r = zis.read(buf)) > 0) {
            if (bos.size() + r > limit) throw new Exception("manifest too large");
            bos.write(buf, 0, r);
        }
        return bos.toByteArray();
    }
}
