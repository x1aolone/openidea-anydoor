package anydoor;

import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 回执目录只允许当前用户访问。认证密钥由宿主保管，页面只持有编号。
 */
final class Receipt {

    static final int LIMIT = 131072;

    private final Path folder;

    private final String id;

    private final String secret;

    /**
     * base 为插件资源目录，id 和 secret 来自宿主登记记录，create 仅提交时使用。
     */
    Receipt(Path base, String id, String secret, boolean create) throws Exception {
        this.id = UUID.fromString(id).toString();
        this.secret = secret;
        folder = base.resolve("task-" + this.id);
        if (create) Files.createDirectory(folder, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        check(folder, true);
    }

    /**
     * file 限制在已校验目录中，directory 区分目录与普通文件。
     */
    private static void check(Path file, boolean directory) throws Exception {
        var permissions = PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------");
        if (!file.equals(file.toRealPath()) || !Files.getOwner(file).equals(Files.getOwner(file.getParent()))
                || !Files.getPosixFilePermissions(file).equals(permissions)
                || !(directory ? Files.isDirectory(file) : Files.isRegularFile(file) && Files.size(file) <= LIMIT && Objects.equals(Files.getAttribute(file, "unix:nlink"), 1))) {
            throw new SecurityException("任务文件无效");
        }
    }

    /**
     * bytes 是回执正文，使用每个请求独立的密钥校验。
     */
    private byte[] sign(byte[] bytes) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(bytes);
    }

    /**
     * value 包含状态与受限结果，同一个编号只由一个执行线程推进。
     */
    void write(JsonObject value) throws Exception {
        writeSummary(value, System.currentTimeMillis());
    }

    /**
     * value 是完整回执或已清理的摘要，updated 保留原时间，避免延长保存期。
     */
    void writeSummary(JsonObject value, long updated) throws Exception {
        check(folder, true);
        value.addProperty("v", 3);
        value.addProperty("requestId", id);
        value.addProperty("updated", updated);
        var bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > LIMIT - 32) {
            value.remove("sealed");
            value.remove("iv");
            value.addProperty("resultText", "\"[截断]\"");
            value.addProperty("truncated", true);
            bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length > LIMIT - 32) throw new IllegalArgumentException("回执过大");
        var temp = Files.createTempFile(folder, "part-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var output = Files.newOutputStream(temp, LinkOption.NOFOLLOW_LINKS)) {
                output.write(sign(bytes));
                output.write(bytes);
            }
            Files.move(temp, folder.resolve("state"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    JsonObject read() throws Exception {
        check(folder, true);
        var file = folder.resolve("state");
        check(file, false);
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var signature = input.readNBytes(32);
            var bytes = input.readNBytes(LIMIT);
            if (!MessageDigest.isEqual(signature, sign(bytes))) throw new SecurityException("回执校验失败");
            var value = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!Objects.equals(value.get("requestId").getAsString(), id) || value.get("v").getAsInt() != 3) throw new SecurityException("回执编号不符");
            return value;
        }
    }

    /**
     * value 只加密结果正文和堆栈。key 是仅当前面板可重新生成的一次性密钥。
     */
    static void seal(JsonObject value, String key) throws Exception {
        var details = new JsonObject();
        for (var name : List.of("resultText", "stack")) {
            if (value.has(name)) details.add(name, value.remove(name));
        }
        if (details.size() == 0) return;
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        var bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, new SecretKeySpec(bytes, "AES"));
        var encrypted = cipher.doFinal(details.toString().getBytes(StandardCharsets.UTF_8));
        value.addProperty("iv", Base64.getEncoder().encodeToString(cipher.getIV()));
        value.addProperty("sealed", Base64.getEncoder().encodeToString(encrypted));
    }

    /**
     * value 已通过签名验证，key 仅从当前面板查询获得。
     */
    static void open(JsonObject value, String key) throws Exception {
        var cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        var bytes = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        var iv = Base64.getDecoder().decode(value.remove("iv").getAsString());
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new SecretKeySpec(bytes, "AES"), new javax.crypto.spec.GCMParameterSpec(128, iv));
        var decoded = cipher.doFinal(Base64.getDecoder().decode(value.remove("sealed").getAsString()));
        var details = JsonParser.parseString(new String(decoded, StandardCharsets.UTF_8)).getAsJsonObject();
        details.entrySet().forEach(field -> value.add(field.getKey(), field.getValue()));
    }

    /**
     * 清理任务只持有回执定位信息，不持有业务参数或业务对象。
     */
    void scheduleExpiry() {
        java.util.concurrent.CompletableFuture.delayedExecutor(15, java.util.concurrent.TimeUnit.MINUTES).execute(() -> {
            try {
                var value = read();
                if (value.get("seq").getAsInt() == 4) redact(value);
            } catch (Exception ignored) {
                // 记录可能已删除；进程提前退出时由下次查询清理。
            }
        });
    }

    /**
     * value 为已验签的终态，仅清除详细内容。
     */
    void redact(JsonObject value) throws Exception {
        if (!value.has("resultText") && !value.has("stack") && !value.has("sealed")) return;
        for (var name : List.of("resultText", "stack", "iv", "sealed")) value.remove(name);
        value.addProperty("expired", true);
        writeSummary(value, value.get("updated").getAsLong());
    }

    void delete() throws Exception {
        read();
        Files.delete(folder.resolve("state"));
        Files.delete(folder);
    }

}
