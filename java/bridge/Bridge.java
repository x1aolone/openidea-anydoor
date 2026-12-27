package anydoor;

import com.google.gson.*;
import com.sun.tools.attach.VirtualMachine;
import io.github.lgp547.anydoor.common.dto.AnyDoorRunDto;
import java.nio.charset.StandardCharsets;
import java.io.StringReader;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/**
 * 每次请求启动一个独立进程，标准输出只写一条 JSON 回执。
 */
public final class Bridge {

    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    /**
     * request 中仅有宿主登记的编号、目标快照和校验密钥。查询不连接目标 JVM。
     */
    private static Object status(JsonObject request) throws Exception {
        var dir = Path.of(Bridge.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
        var results = new JsonArray();
        var now = System.currentTimeMillis();
        for (var item : request.getAsJsonArray("tasks")) {
            var task = item.getAsJsonObject();
            var id = task.get("requestId").getAsString();
            var result = new JsonObject();
            result.addProperty("requestId", id);
            result.addProperty("state", "UNKNOWN");
            try {
                var receipt = new Receipt(dir, id, task.get("secret").getAsString(), false);
                var value = receipt.read();
                var seq = value.get("seq").getAsInt();
                var age = now - value.get("updated").getAsLong();
                if (seq < 4) {
                    var target = task.getAsJsonObject("target");
                    var start = ProcessHandle.of(target.get("pid").getAsLong()).flatMap(process -> process.info().startInstant());
                    if (start.isEmpty() || !Objects.equals(start.get().toString(), target.get("start").getAsString()) || age > (seq == 0 ? 15000 : 3600000)) {
                        value.addProperty("state", "UNKNOWN");
                        if (start.isEmpty() && task.has("delete") && age > 86400000) {
                            receipt.delete();
                            value.addProperty("deleted", true);
                        }
                    }
                } else if (task.has("delete")) {
                    receipt.delete();
                    value = new JsonObject();
                    value.addProperty("requestId", id);
                    value.addProperty("deleted", true);
                } else if (age > 900000 || task.has("redact")) {
                    receipt.redact(value);
                }
                if (value.has("sealed") && task.has("ephemeral")) Receipt.open(value, task.get("ephemeral").getAsString());
                value.remove("sealed");
                value.remove("iv");
                if (!task.has("detail")) {
                    value.remove("resultText");
                    value.remove("stack");
                }
                result = value;
            } catch (Exception ignored) {
                // 缺失或伪造的回执没有执行证据。
            }
            results.add(result);
        }
        return Map.of("records", results, "now", now);
    }

    private static final int MAX_INPUT = 1024 * 1024;



    /**
     * args 不接收业务参数，避免命令行泄露。
     */
    public static void main(String[] args) {
        try {
            var bytes = System.in.readNBytes(MAX_INPUT + 1);
            if (bytes.length > MAX_INPUT) throw new IllegalArgumentException("请求超过 1 MiB");
            var input = new String(bytes, StandardCharsets.UTF_8);
            var request = JSON.fromJson(input, JsonObject.class);
            System.out.println(JSON.toJson(handle(request)));
        } catch (FileAlreadyExistsException e) {
            System.out.println(JSON.toJson(Map.of("error", "编号已用，请查询原任务")));
        } catch (IllegalArgumentException e) {
            System.out.println(JSON.toJson(Map.of("error", e.getMessage())));
        } catch (Exception | LinkageError e) {
            System.out.println(JSON.toJson(Map.of("error", "无法处理请求，请检查 JSON、项目和 JDK · " + e.getClass().getSimpleName())));
        }
    }

    /**
     * request 包含宿主编辑器提供的文件信息，运行时再次从磁盘核对。
     */
    private static Object handle(JsonObject request) throws Exception {
        var root = Path.of("").toRealPath();
        var op = request.get("op").getAsString();
        if (Objects.equals(op, "status")) return status(request);
        var file = Path.of(request.get("path").getAsString()).toRealPath();
        if (!file.startsWith(root) || !file.toString().endsWith(".java") || Files.size(file) > MAX_INPUT) {
            throw new IllegalArgumentException("仅支持当前项目内不超过 1 MiB 的 Java 文件");
        }
        var text = Files.readString(file).replace("\r\n", "\n");
        if (!Objects.equals(text, request.get("text").getAsString())) {
            throw new IllegalArgumentException("源码未保存或已变化，请保存并重新打开面板");
        }
        var parsed = Source.parse(text, request.get("cursor").getAsInt());
        var source = parsed.source();
        var reasons = new LinkedHashSet<String>();
        var paths = new HashMap<Discovery.Target, String>();
        var targets = Discovery.scan(root, file, source.className(), reasons, paths);
        var selected = request.has("target") ? JSON.fromJson(request.get("target"), Discovery.Target.class) : null;
        if (Objects.nonNull(selected) && !targets.contains(selected)) throw new IllegalArgumentException("目标已退出或发生变化，请重新选择");
        if (op.equals("inspect")) {
            var panel = new LinkedHashMap<String, Object>();
            panel.put("source", source);
            panel.put("targets", targets);
            panel.put("session", UUID.randomUUID().toString());
            panel.put("diagnostics", reasons);
            panel.put("module", root.relativize(file).toString().split("src/main/java/")[0]);
            panel.put("project", root.getFileName().toString());
            if (targets.size() == 1) selected = targets.get(0);
            if (Objects.nonNull(selected)) {
                try {
                    panel.put("parameterSchema", schema(root, parsed, selected, paths.get(selected), file));
                } catch (IllegalArgumentException e) {
                    panel.put("schemaError", e.getMessage());
                }
            }
            return panel;
        }
        if (!op.equals("submit") || request.get("v").getAsInt() != 3 || Objects.isNull(selected)) throw new IllegalArgumentException("未知操作");
        var schema = schema(root, parsed, selected, paths.get(selected), file);
        var dto = new AnyDoorRunDto();
        dto.setClassName(source.className());
        dto.setMethodName(source.methodName());
        dto.setParameterTypes(schema.types());
        dto.setContent(request.get("content").getAsString());
        dto.setSync(true);
        dto.setNum(1);
        dto.setConcurrent(false);
        dto.setProjectBasePath(root.toString());
        var data = arguments(dto, source.names(), schema);
        if (Objects.nonNull(source.staticAccess())) data.setProperty("staticAccess", source.staticAccess());
        data.setProperty("start", selected.start());
        data.setProperty("modified", Long.toString(Files.getLastModifiedTime(file).toMillis()));
        data.setProperty("output", selected.output());
        data.setProperty("main", selected.main());
        data.setProperty("mainOutput", selected.mainOutput());
        data.setProperty("cwd", selected.cwd());
        data.setProperty("id", UUID.fromString(request.get("requestId").getAsString()).toString());
        data.setProperty("bean", request.has("bean") ? request.get("bean").getAsString() : "");
        if (request.has("ephemeral")) data.setProperty("ephemeral", request.get("ephemeral").getAsString());
        data.setProperty("secret", request.get("secret").getAsString());
        return invoke(selected, data, file);
    }

    /**
     * root、parsed、target、cp、file 均由本次定位和扫描得到，不接收页面指定的类路径。
     */
    private static Parameters.Schema schema(Path root, Source.Parsed parsed, Discovery.Target target, String cp, Path file) {
        try {
            var relative = parsed.source().className().replace('.', '/') + ".class";
            var modified = Files.getLastModifiedTime(Path.of(target.output()).resolve(relative)).toMillis();
            if (modified < Files.getLastModifiedTime(file).toMillis() || modified > java.time.Instant.parse(target.start()).toEpochMilli()) {
                throw new IllegalArgumentException("源码或字节码已变化，请重新编译并重启应用");
            }
            return new Parameters(root, target, cp).inspect(parsed);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("无法读取编译产物，请检查依赖并重新编译");
        }
    }

    /**
     * reader 只接受严格 JSON，各层级拒绝重复字段和过深结构。
     */
    private static JsonElement read(JsonReader reader, int depth) throws java.io.IOException {
        if (depth > 16) throw new IllegalArgumentException("参数深度超过 16");
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            var object = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                var name = reader.nextName();
                if (object.has(name)) throw new IllegalArgumentException("JSON 字段重复");
                object.add(name, read(reader, depth + 1));
            }
            reader.endObject();
            return object;
        }
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            var array = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) array.add(read(reader, depth + 1));
            reader.endArray();
            return array;
        }
        return JsonParser.parseReader(reader);
    }

    /**
     * dto 为调用声明，nameList 由语法树提供，schema 为目标字节码的参数结构。
     */
    private static Properties arguments(AnyDoorRunDto dto, List<String> nameList, Parameters.Schema schema) {
        var text = (String) dto.getContent();
        if (text.length() > 65536) throw new IllegalArgumentException("参数超过 64K 字符");
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            var values = read(reader, 0).getAsJsonObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || !values.keySet().equals(Set.copyOf(nameList))) {
                throw new IllegalArgumentException("参数名称和数量必须与声明完全一致");
            }
            Parameters.validate(schema.fields(), values, "");
            var data = new Properties();
            data.setProperty("class", dto.getClassName());
            data.setProperty("method", dto.getMethodName());
            data.setProperty("root", dto.getProjectBasePath());
            data.setProperty("count", Integer.toString(nameList.size()));
            for (var i = 0; i < nameList.size(); i++) {
                var name = nameList.get(i);
                data.setProperty("name" + i, name);
                data.setProperty("type" + i, dto.getParameterTypes().get(i));
                data.setProperty("value" + i, values.get(name).toString());
            }
            return data;
        } catch (java.io.IOException | JsonParseException | IllegalStateException e) {
            throw new IllegalArgumentException("请输入合法 JSON 对象");
        }
    }

    /**
     * selected 为已复核目标，file 为当前编辑器文件，data 为受限调用参数。
     */
    private static Object invoke(Discovery.Target selected, Properties data, Path file) throws Exception {
        var dir = Path.of(Bridge.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
        cleanExpired(dir);
        var prefix = Bridge.class.getProtectionDomain().getCodeSource().getLocation().getPath().endsWith("/v3-bridge.jar") ? "v3-" : "";
        var agent = dir.resolve(prefix + "agent.jar");
        if (!Files.isRegularFile(agent)) throw new IllegalArgumentException("缺少 Agent，请重新安装插件");
        var permissions = PosixFilePermissions.fromString("rw-------");
        var receipt = new Receipt(dir, data.getProperty("id"), data.getProperty("secret"), true);
        var initial = new JsonObject();
        initial.addProperty("seq", 0);
        initial.addProperty("state", "SUBMITTING");
        receipt.write(initial);
        var path = Files.createTempFile(dir, "request-", ".properties", PosixFilePermissions.asFileAttribute(permissions));
        try {
            try (var out = Files.newOutputStream(path)) {
                data.store(out, null);
            }
            var vm = VirtualMachine.attach(selected.pid());
            try {
                var props = vm.getSystemProperties();
                var cwd = Path.of(props.getProperty("user.dir")).toRealPath();
                var root = Path.of(data.getProperty("root"));
                var cp = props.getProperty("java.class.path", "");
                if (!cwd.toString().equals(selected.cwd()) || !props.getProperty("sun.java.command", "").split(" ", 2)[0].equals(selected.main())
                        || !Discovery.locate(root, cwd, cp, selected.main(), null).output().equals(selected.mainOutput())
                        || !Discovery.locate(root, cwd, cp, data.getProperty("class"), file).output().equals(selected.output())
                        || !Discovery.scan(root, file, data.getProperty("class"), new HashSet<>()).contains(selected)) {
                    receipt.delete();
                    return Map.of("error", "进程身份或工作目录不匹配，未执行");
                }
                vm.loadAgent(agent.toString(), path.toString());
                var reply = receipt.read();
                if (reply.has("sealed")) Receipt.open(reply, data.getProperty("ephemeral"));
                return reply;
            } catch (com.sun.tools.attach.AgentLoadException e) {
                receipt.delete();
                return Map.of("error", "JVM 拒绝加载 Agent，请检查动态加载策略");
            } catch (Exception e) {
                return Map.of("unknown", true);
            } finally {
                try {
                    vm.detach();
                } catch (java.io.IOException ignored) {
                    System.err.println("连接释放异常，请检查目标进程");
                }
            }
        } catch (com.sun.tools.attach.AttachNotSupportedException | java.io.IOException e) {
            receipt.delete();
            return Map.of("error", "Attach 不可用，请检查 JVM 策略及控制台");
        } finally {
            Files.deleteIfExists(path);

        }
    }

    /**
     * dir 是 Bridge 所在私有目录，仅回收本用户超过一天的一次性文件。
     */
    private static void cleanExpired(Path dir) throws java.io.IOException {
        var cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(1).toMillis();
        try (var paths = Files.list(dir)) {
            for (var file : paths.limit(2048).toList()) {
                if (!file.getFileName().toString().matches("request-[0-9]+[.]properties|reply-[0-9]+[.]json")) continue;
                try {
                    if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.getOwner(file).equals(Files.getOwner(dir))
                            && Files.getLastModifiedTime(file).toMillis() < cutoff && Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------"))) {
                        Files.deleteIfExists(file);
                    }
                } catch (java.nio.file.NoSuchFileException ignored) {
                    // 其他请求已经清理。
                }
            }
        }
    }

}
