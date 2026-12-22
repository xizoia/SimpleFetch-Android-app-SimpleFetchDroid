package cn.b4qaq.simplefetchdroid.canopus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Canopus 模块包解析：tar 归档 + manifest.json，按 targetId 选 artifact/receipt 与资源。
 * 移植自 OronBox {@code canopus_package.dart}。
 */
public final class CanopusPackageParser {

    private CanopusPackageParser() {}

    public static final class Resource {
        public final String name;
        public final byte[] sha256;
        public final byte[] data;
        Resource(String name, byte[] sha256, byte[] data) {
            this.name = name; this.sha256 = sha256; this.data = data;
        }
    }

    public static final class Package {
        public final String moduleId;
        public final String targetId;
        public final byte[] receipt;
        public final byte[] artifact;
        public final List<Resource> resources;
        Package(String moduleId, String targetId, byte[] receipt, byte[] artifact, List<Resource> resources) {
            this.moduleId = moduleId; this.targetId = targetId;
            this.receipt = receipt; this.artifact = artifact; this.resources = resources;
        }
    }

    /** 解析模块包。targetId 来自设备 queryDevice。 */
    public static Package parse(byte[] data, String targetId) {
        if (targetId == null || targetId.trim().isEmpty()) {
            throw new CpcProtocol.FormatException("Canopus target_id is unavailable");
        }
        // ustar 魔数校验：偏移 257 处 5 字节 "ustar"
        if (data.length < 262 || !"ustar".equals(new String(data, 257, 5, StandardCharsets.UTF_8))) {
            throw new CpcProtocol.FormatException("Canopus package must be a tar archive");
        }
        Map<String, byte[]> files = TarReader.read(data);
        byte[] manifestBytes = files.get("manifest.json");
        if (manifestBytes == null) throw new CpcProtocol.FormatException("Canopus package has no manifest.json");

        JSONObject manifest;
        try {
            manifest = new JSONObject(new String(manifestBytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new CpcProtocol.FormatException("Invalid Canopus manifest: " + e.getMessage());
        }
        if (manifest.optInt("schema", -1) != 1 || !"2".equals(String.valueOf(manifest.opt("canopus_abi")))) {
            throw new CpcProtocol.FormatException("Invalid Canopus manifest schema/abi");
        }
        String moduleId = manifest.optString("module_id", "");
        if (!CpcProtocol.isValidModuleId(moduleId)) {
            throw new CpcProtocol.FormatException("Invalid Canopus module_id");
        }

        JSONArray artifacts = manifest.optJSONArray("artifacts");
        if (artifacts == null || artifacts.length() == 0) {
            throw new CpcProtocol.FormatException("Canopus package has no artifacts");
        }
        JSONObject selected = null;
        for (int i = 0; i < artifacts.length(); i++) {
            JSONObject a = artifacts.optJSONObject(i);
            if (a == null) throw new CpcProtocol.FormatException("Invalid Canopus artifact declaration");
            if (targetId.equals(String.valueOf(a.opt("target_id")))) { selected = a; break; }
        }
        if (selected == null) {
            throw new TargetMismatchException("Canopus package has no artifact for target " + targetId);
        }

        byte[] artifact = file(files, selected.opt("path"), "artifact");
        byte[] receipt = file(files, selected.opt("receipt_path"), "receipt");
        if (artifact.length == 0 || receipt.length == 0) {
            throw new CpcProtocol.FormatException("Canopus artifact or receipt is empty");
        }

        return new Package(moduleId, targetId, receipt, artifact, resources(manifest, files, targetId));
    }

    private static byte[] file(Map<String, byte[]> files, Object value, String label) {
        String path = canonical(String.valueOf(value == null ? "" : value));
        byte[] bytes = files.get(path);
        if (bytes == null) throw new CpcProtocol.FormatException("Canopus " + label + " is missing: " + path);
        return bytes;
    }

    private static List<Resource> resources(JSONObject manifest, Map<String, byte[]> files, String targetId) {
        List<JSONObject> declarations = new ArrayList<>();
        addList(declarations, manifest.optJSONArray("resources"));
        JSONObject nativeApp = manifest.optJSONObject("native_app");
        if (nativeApp != null) {
            addList(declarations, nativeApp.optJSONArray("resources"));
            JSONObject hashes = nativeApp.optJSONObject("resource_hashes");
            if (hashes != null) {
                java.util.Iterator<String> keys = hashes.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    JSONObject d = new JSONObject();
                    try { d.put("path", key); d.put("sha256", hashes.get(key)); }
                    catch (Exception ignored) {}
                    declarations.add(d);
                }
            }
        }

        Map<String, Resource> common = new LinkedHashMap<>();
        Map<String, Resource> target = new LinkedHashMap<>();
        Map<String, String> declaredHashes = new LinkedHashMap<>();
        for (JSONObject declaration : declarations) {
            String path = canonical(String.valueOf(declaration.opt("path") == null ? "" : declaration.opt("path")));
            if (!path.startsWith("resources/")) {
                throw new CpcProtocol.FormatException("Invalid Canopus resource path: " + path);
            }
            String[] parts = path.split("/");
            String scope = (parts.length == 2 || parts[1].equals("common")) ? null : parts[1];
            if (scope != null && !scope.equals(targetId)) continue;
            String name = parts[parts.length - 1];
            String digest = String.valueOf(declaration.opt("sha256") == null ? "" : declaration.opt("sha256")).toLowerCase();
            String previous = declaredHashes.get(path);
            if (previous != null) {
                if (!previous.equals(digest)) {
                    throw new CpcProtocol.FormatException("Conflicting Canopus resource hashes: " + path);
                }
                continue;
            }
            byte[] hash = hash(digest);
            byte[] bytes = file(files, path, "resource");
            Map<String, Resource> selected = scope == null ? common : target;
            if (selected.containsKey(name)) {
                throw new CpcProtocol.FormatException("Canopus resource basename collision: " + name);
            }
            declaredHashes.put(path, digest);
            selected.put(name, new Resource(name, hash, bytes));
        }
        List<Resource> result = new ArrayList<>(common.values());
        result.addAll(target.values());
        return result;
    }

    private static void addList(List<JSONObject> out, JSONArray arr) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(o);
        }
    }

    private static byte[] hash(Object value) {
        String text = String.valueOf(value == null ? "" : value);
        if (text.length() != 64) throw new CpcProtocol.FormatException("Invalid Canopus resource hash");
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            try {
                out[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
            } catch (Exception e) {
                throw new CpcProtocol.FormatException("Invalid Canopus resource hash");
            }
        }
        return out;
    }

    private static String canonical(String value) {
        if (value.isEmpty() || value.startsWith("/") || value.contains("\\") || value.indexOf('\0') >= 0) {
            throw new CpcProtocol.FormatException("Invalid Canopus archive path: " + value);
        }
        for (String part : value.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new CpcProtocol.FormatException("Invalid Canopus archive path: " + value);
            }
        }
        return value;
    }

    public static final class TargetMismatchException extends RuntimeException {
        public TargetMismatchException(String m) { super(m); }
    }
}
