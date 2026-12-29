/* 模块包校验与私有目录解包，拒绝路径越界、重复条目及摘要不一致。 */
package com.cfty.tv.modules;

import android.util.Base64;
import java.io.*;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.zip.*;

public final class ModulePackage {
    private static final long MAX_BYTES = 1024L * 1024 * 1024;
    public final ModuleManifest manifest;
    public final String signer;
    final String previousSigner;
    public final String digest;
    private final File archive;

    public ModulePackage(File archive) throws Exception {
        this.archive = archive;
        if (!archive.isFile() || archive.length() > MAX_BYTES / 2)
            throw new IOException("模块包不可读或体积超过限制");
        digest = hash(archive);
        try (ZipFile zip = new ZipFile(archive)) {
            byte[] descriptor = read(zip, "manifest.json", 1024 * 1024);
            manifest =
                    new ModuleManifest(
                            new String(descriptor, java.nio.charset.StandardCharsets.UTF_8));
            byte[] publicKey = Base64.decode(read(zip, "signer.pub", 16384), Base64.DEFAULT);
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(
                    KeyFactory.getInstance("RSA")
                            .generatePublic(new X509EncodedKeySpec(publicKey)));
            verifier.update(descriptor);
            if (!verifier.verify(Base64.decode(read(zip, "signature.sig", 16384), Base64.DEFAULT)))
                throw new SecurityException("模块签名无效");
            signer = hex(MessageDigest.getInstance("SHA-256").digest(publicKey));
            previousSigner = verifyPublisherTransition(manifest, signer);
            Set<String> seen = new HashSet<>();
            long total = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry item = entries.nextElement();
                String path = item.getName();
                if (item.isDirectory()) continue;
                checkPath(path);
                if (!seen.add(path)) throw new IOException("重复模块文件：" + path);
                if (Set.of("manifest.json", "signer.pub", "signature.sig").contains(path)) continue;
                if (!manifest.files.containsKey(path)) throw new IOException("未签名模块文件：" + path);
                try (InputStream input = zip.getInputStream(item)) {
                    MessageDigest hash = MessageDigest.getInstance("SHA-256");
                    byte[] buffer = new byte[32768];
                    for (int count; (count = input.read(buffer)) != -1; ) {
                        if ((total += count) > MAX_BYTES) throw new IOException("模块解包体积超过限制");
                        hash.update(buffer, 0, count);
                    }
                    if (!hex(hash.digest()).equals(manifest.files.get(path)))
                        throw new SecurityException("模块文件校验失败：" + path);
                }
            }
            if (!seen.containsAll(manifest.files.keySet())) throw new IOException("模块文件不完整");
        }
    }

    /** 在新包验签后核验原发布者的单向授权。凭证只对指定模块和新公钥有效。 */
    private static String verifyPublisherTransition(ModuleManifest manifest, String signer) throws Exception {
        if (!manifest.json.has("publisherTransition")) return null;
        org.json.JSONObject proof = manifest.json.getJSONObject("publisherTransition");
        return verifyPreviousSigner(manifest.id, signer, Base64.decode(proof.getString("publicKey"), Base64.DEFAULT),
                Base64.decode(proof.getString("signature"), Base64.DEFAULT));
    }

    static String verifyPreviousSigner(String id, String signer, byte[] previous, byte[] signature) throws Exception {
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(previous)));
        String binding = "VodPlus VPM publisher v1\n" + id + "\n" + signer;
        verifier.update(binding.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (!verifier.verify(signature))
            throw new SecurityException("模块发布者迁移凭证无效");
        return hex(MessageDigest.getInstance("SHA-256").digest(previous));
    }

    /** 仅预览已验签的本地图片，不在安装确认前访问外部图标地址。 */
    byte[] previewIcon() {
        String icon = manifest.icon;
        if (!icon.startsWith("assets/") || !manifest.files.containsKey(icon)) return null;
        try (ZipFile zip = new ZipFile(archive)) {
            return read(zip, icon, 2 * 1024 * 1024);
        } catch (IOException ignored) {
            return null;
        }
    }

    public void extract(File directory) throws Exception {
        if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("无法建立模块目录");
        try (ZipFile zip = new ZipFile(archive)) {
            for (String path : manifest.files.keySet()) {
                File file = new File(directory, path).getCanonicalFile();
                if (!file.getPath().startsWith(directory.getCanonicalPath() + File.separator))
                    throw new IOException("模块路径越界");
                File parent = file.getParentFile();
                if (!parent.mkdirs() && !parent.isDirectory()) throw new IOException("模块目录不可写");
                // 第九十八刀：同 digest 重装时旧 dex/so/jar/apk 是只读的，直接
                // FileOutputStream 覆盖会 Permission denied。先恢复可写并删旧文件再写新文件。
                if (file.exists()) {
                    file.setWritable(true);
                    if (!file.delete() && file.exists())
                        throw new IOException("无法覆盖旧模块文件：" + path);
                }
                ZipEntry entry = zip.getEntry(path);
                long written = 0;
                try (InputStream input = zip.getInputStream(entry);
                        FileOutputStream output = new FileOutputStream(file)) {
                    byte[] buffer = new byte[32768];
                    for (int count; (count = input.read(buffer)) != -1; ) {
                        output.write(buffer, 0, count);
                        written += count;
                    }
                }
                if (entry.getSize() >= 0 && written != entry.getSize())
                    throw new IOException("模块文件解包不完整：" + path);
                // 动态代码写完再标只读，DexClassLoader 加载前必须只读（较高 targetSdk 规则）。
                if (path.endsWith(".dex") || path.endsWith(".so") || path.endsWith(".jar") || path.endsWith(".apk"))
                    file.setReadOnly();
            }
        }
    }

    static void checkPath(String path) throws IOException {
        if (path.isEmpty()
                || path.startsWith("/")
                || path.contains("\\")
                || path.indexOf(':') >= 0
                || path.indexOf('\0') >= 0) throw new IOException("模块路径无效");
        for (String part : path.split("/", -1))
            if (part.isEmpty() || part.equals("..") || part.equals("."))
                throw new IOException("模块路径越界");
    }

    private static byte[] read(ZipFile zip, String name, int limit) throws IOException {
        ZipEntry item = zip.getEntry(name);
        if (item == null || item.getSize() > limit) throw new IOException("模块缺少 " + name);
        try (InputStream input = zip.getInputStream(item);
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1; ) {
                if (output.size() + count > limit) throw new IOException("模块元信息过大");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    public static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[32768];
            for (int count; (count = input.read(buffer)) != -1; ) digest.update(buffer, 0, count);
        }
        return hex(digest.digest());
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder();
        for (byte value : bytes) result.append(String.format(Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
