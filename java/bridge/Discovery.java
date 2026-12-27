package anydoor;

import com.google.gson.JsonParser;
import com.sun.tools.attach.VirtualMachine;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * 只从同用户进程读取启动元数据。以源码根、构建模型和实际类路径共同确定归属。
 */
final class Discovery {

    record Target(String pid, String start, String main, String module, String mode, String jdk, String arch,
                  String cwd, String mainOutput, String output) {}

    private static final Path CACHE = Path.of(System.getProperty("user.home"), "Library/Application Support/ai.l0ng.openidea/cache");
    private static final int LIMIT = 1048576;

    /**
     * root 为受信项目，file 和 owner 是当前文件及完整类名。
     */
    static List<Target> scan(Path root, Path file, String owner, Set<String> reasons) {
        return scan(root, file, owner, reasons, new HashMap<>());
    }

    /**
     * root、file、owner 为受信项目与目标类，reasons 收集诊断。paths 仅在 Bridge 内保存进程的真实类路径。
     */
    static List<Target> scan(Path root, Path file, String owner, Set<String> reasons, Map<Target, String> paths) {
        var targets = new ArrayList<Target>();
        var user = ProcessHandle.current().info().user().orElseThrow();
        for (var vm : VirtualMachine.list()) {
            if (!vm.id().matches("[0-9]+")) continue;
            var main = vm.displayName().split(" ", 2)[0];
            if (!main.matches("[\\p{L}_$][\\p{L}0-9_$]*(\\.[\\p{L}_$][\\p{L}0-9_$]*)*")) continue;
            try {
                var process = ProcessHandle.of(Long.parseLong(vm.id())).orElseThrow();
                var info = process.info();
                if (process.pid() == ProcessHandle.current().pid() || info.user().filter(user::equals).isEmpty()) continue;
                var args = Arrays.asList(info.arguments().orElseThrow());
                if (!args.contains(main)) continue;
                var cwd = workingDirectory(vm.id());
                if (!cwd.startsWith(root)) continue;
                var expanded = new ArrayList<String>();
                for (var arg : args) {
                    if (arg.equals(main)) break;
                    if (!arg.startsWith("@")) {
                        expanded.add(arg);
                        continue;
                    }
                    try {
                        expanded.addAll(readArgs(cwd, arg.substring(1)));
                    } catch (IOException e) {
                        throw new Rejection("启动参数文件不可读");
                    }
                }
                if (expanded.contains("-XX:+DisableAttachMechanism") || expanded.contains("-XX:-EnableDynamicAgentLoading")) {
                    reasons.add("目标禁止 Attach 或动态加载");
                    continue;
                }
                String cp = null;
                for (var i = 0; i < expanded.size(); i++) {
                    var arg = expanded.get(i);
                    if (Set.of("-cp", "-classpath", "--class-path").contains(arg)) cp = expanded.get(++i);
                    if (arg.startsWith("--class-path=")) cp = arg.substring(13);
                }
                if (cp == null) throw new IllegalArgumentException("没有可验证的 classpath");
                var launch = locate(root, cwd, cp, main, null);
                var target = locate(root, cwd, cp, owner, file);
                var release = new Properties();
                try (var in = Files.newInputStream(Path.of(info.command().orElseThrow()).toRealPath().getParent().getParent().resolve("release"))) {
                    release.load(in);
                }
                var jdk = release.getProperty("JAVA_VERSION", "").replace("\"", "");
                var arch = release.getProperty("OS_ARCH", "").replace("\"", "");
                if (!jdk.matches("(11|17|21)([.+-].*)?") || !arch.matches("aarch64|arm64|x86_64|amd64")) {
                    reasons.add("目标 JDK 或架构不在支持范围");
                    continue;
                }
                var debug = expanded.stream().anyMatch(a -> a.startsWith("-agentlib:jdwp") || a.startsWith("-Xrunjdwp"));
                var candidate = new Target(vm.id(), info.startInstant().orElseThrow().toString(), main, launch.module(),
                    debug ? "Debug" : "Run", jdk, arch, cwd.toString(), launch.output(), target.output());
                targets.add(candidate);
                paths.put(candidate, cp);
            } catch (Exception e) {
                reasons.add(e instanceof Rejection ? e.getMessage() : "部分进程元数据不可读或进程已退出");
            }
        }
        if (targets.isEmpty()) reasons.add("未匹配同用户 JVM，请检查工作目录、模块编译产物、启动参数文件和 Attach 可见性");
        return targets;
    }

    private static final class Rejection extends IllegalArgumentException {

        Rejection(String reason) { super(reason); }

    }

    /**
     * pid 为已验证的同用户进程号。macOS 的 ProcessHandle 不公开工作目录。
     */
    private static Path workingDirectory(String pid) throws Exception {
        var process = new ProcessBuilder("/usr/sbin/lsof", "-nP", "-a", "-p", pid, "-d", "cwd", "-Fn").start();
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) throw new Rejection("读取进程工作目录超时");
            try (var reader = process.inputReader()) {
                return Path.of(reader.lines().filter(s -> s.startsWith("n/")).findFirst().orElseThrow().substring(1)).toRealPath();
            }
        } finally {
            process.destroy();
        }
    }

    /**
     * cwd 为已确认的工作目录。参数文件限项目内和同用户的 Java 临时文件。
     */
    private static List<String> readArgs(Path cwd, String name) throws IOException {
        var path = cwd.resolve(name).toRealPath();
        var temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        if (!(path.startsWith(cwd) || (path.startsWith(temp) && path.getFileName().toString().matches("java-analyzer-cp-.*[.]args|.*argfile.*")))
                || !Files.isRegularFile(path) || Files.size(path) > LIMIT || !Files.getOwner(path).equals(Files.getOwner(Path.of(System.getProperty("user.home"))))) {
            throw new Rejection("参数文件超限或不在允许范围");
        }
        var text = Files.readString(path).replace("\r\n", "\n") + "\n";
        var result = new ArrayList<String>();
        var word = new StringBuilder();
        char quote = 0;
        for (var i = 0; i < text.length(); i++) {
            var c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else if (c == '\\') {
                    var next = text.charAt(++i);
                    if (next == '\n') {
                        while (i + 1 < text.length() && Character.isWhitespace(text.charAt(i + 1))) i++;
                    } else word.append(switch (next) { case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r'; case 'f' -> '\f'; default -> next; });
                } else word.append(c);
            } else if (c == '"' || c == 39) quote = c;
            else if (c == '#') i = text.indexOf('\n', i);
            else if (Character.isWhitespace(c)) {
                if (!word.isEmpty()) result.add(word.toString());
                word.setLength(0);
            } else word.append(c);
        }
        if (quote != 0) throw new Rejection("参数文件引号未闭合");
        return result;
    }

    record Mapping(String module, String output) {}

    /**
     * cp 必须来自进程。expected 为编辑器文件，启动类只检查源码归属。
     */
    static Mapping locate(Path root, Path cwd, String cp, String name, Path expected) throws IOException {
        var relative = name.replace('.', '/');
        Mapping found = null;
        for (var entry : cp.split(":")) {
            if (entry.endsWith(".jar")) continue;
            var path = cwd.resolve(entry);
            if (!Files.isRegularFile(path.resolve(relative + ".class"))) continue;
            var out = path.toRealPath();
            if (found != null && found.output().equals(out.toString())) continue;
            if (found != null || !out.resolve(relative + ".class").toRealPath().startsWith(out)) throw new Rejection("类来源冲突");
            Path module = null;
            if (out.startsWith(root) && out.endsWith("target/classes")) module = out.getParent().getParent();
            if (out.startsWith(CACHE) && CACHE.relativize(out).toString().matches("[a-f0-9]+/build/java-build/[^/]+/out/[^/]+/classes")) {
                var model = out.getParent().getParent().getParent().resolve("model.json");
                if (!model.equals(model.toRealPath()) || Files.size(model) > 32L * LIMIT) throw new Rejection("编译模型不可信");
                for (var item : JsonParser.parseString(Files.readString(model)).getAsJsonObject().getAsJsonArray("projects")) {
                    var project = item.getAsJsonObject();
                    var main = project.getAsJsonObject("main");
                    if (!out.toString().equals(main.get("output").getAsString())) continue;
                    var dir = Path.of(project.get("dir").getAsString()).toRealPath();
                    if (module != null || !dir.startsWith(root)) throw new Rejection("缓存所属项目不一致");
                    module = dir;
                }
            }
            if (module == null || !module.startsWith(root)) throw new Rejection("无法核对编译目录和模块");
            var source = module.resolve("src/main/java").resolve(relative + ".java").toRealPath();
            if (!source.startsWith(module) || expected != null && !expected.equals(source)) throw new Rejection("源码与模块不符");
            found = new Mapping(module.getFileName().toString(), out.toString());
        }
        if (found == null) throw new Rejection("启动类或目标类未编译到当前 classpath");
        return found;
    }
}
