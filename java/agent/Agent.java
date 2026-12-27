package anydoor;

import arthas.VmTool;
import com.google.gson.*;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.objectweb.asm.*;

/**
 * 在独立加载器中校验请求和目标，仅调用已初始化 Spring 单例。
 */
public final class Agent {

    private static final java.util.concurrent.atomic.AtomicBoolean BUSY = new java.util.concurrent.atomic.AtomicBoolean();

    private static final Set<String> IDS = new HashSet<>();

    /**
     * path 是私有请求，instrumentation 提供已加载类快照。
     */
    public static synchronized void agentmain(String path, Instrumentation instrumentation) throws Exception {
        var dir = Path.of(Agent.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent().toRealPath();
        var file = verify(dir, path, "request-");
        var data = new Properties();
        try (var input = Files.newInputStream(file)) {
            data.load(input);
        } finally {
            Files.deleteIfExists(file);
        }
        var id = UUID.fromString(data.getProperty("id")).toString();
        var receipt = new Receipt(dir, id, data.getProperty("secret"), false);
        var result = receipt.read();
        if (!Objects.equals(result.get("state").getAsString(), "SUBMITTING")) return;
        if (IDS.size() >= 100000 || !IDS.add(id)) {
            result.addProperty("error", "编号已用或超过会话上限");
        } else if (Arrays.stream(instrumentation.getAllLoadedClasses()).anyMatch(c -> Objects.equals(c.getName(), "anydoor.v2.Entry"))) {
            result.addProperty("error", "已加载旧版 Agent，请手动重启对应的开发应用");
        } else if (!BUSY.compareAndSet(false, true)) {
            result.addProperty("error", "目标正在执行其他请求，未排队");
        } else {
            try {
                var worker = new Thread(null, () -> {
                    try {
                        publish(receipt, result, "ACCEPTED", 1);
                        execute(instrumentation, dir, data, receipt, result);
                    } catch (Throwable failure) {
                        System.err.println("[AnyDoor] 回执不可用 " + id);
                    } finally {
                        BUSY.set(false);
                    }
                }, "AnyDoor-" + id, 0, false);
                worker.setDaemon(true);
                worker.start();
                return;
            } catch (Throwable failure) {
                BUSY.set(false);
                result.addProperty("error", "无法启动工作线程");
            }
        }
        publish(receipt, result, "REJECTED", 4);
    }

    /**
     * receipt 为独占回执，result 记录本次调用，state 和 seq 只向前推进。
     */
    private static void publish(Receipt receipt, JsonObject result, String state, int seq) throws Exception {
        result.addProperty("state", state);
        result.addProperty("seq", seq);
        receipt.write(result);
    }

    /**
     * instrumentation 为目标快照入口，dir 为资源目录，data 为已登记请求，receipt 与 result 保存进度。
     */
    private static void execute(Instrumentation instrumentation, Path dir, Properties data, Receipt receipt, JsonObject result) throws Exception {
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        var started = System.nanoTime();
        try {
            var start = ProcessHandle.current().info().startInstant().orElseThrow();
            if (!start.toString().equals(data.getProperty("start")) || !Path.of("").toRealPath().toString().equals(data.getProperty("cwd"))) throw new Rejected("进程已变化");
            var classes = instrumentation.getAllLoadedClasses();
            var main = checkClass(classes, data.getProperty("main"), data.getProperty("mainOutput"), start, 0, null);
            var loader = data.containsKey("staticAccess") ? main.getClassLoader() : null;
            var owner = checkClass(classes, data.getProperty("class"), data.getProperty("output"), start, Long.parseLong(data.getProperty("modified")), loader);
            thread.setContextClassLoader(owner.getClassLoader());
            var method = resolve(owner, data);
            var types = method.getGenericParameterTypes();
            var args = new Object[types.length];
            for (var i = 0; i < args.length; i++) args[i] = Values.convert(types[i], JsonParser.parseString(data.getProperty("value" + i)), data.getProperty("name" + i));
            Object bean = null;
            var callable = method;
            if (Modifier.isStatic(method.getModifiers())) {
                if (!method.trySetAccessible()) throw new Rejected("目标模块不允许访问该静态方法");
            } else {
                var vm = VmTool.getInstance(dir.resolve(Agent.class.getProtectionDomain().getCodeSource().getLocation().getPath().endsWith("/v3-worker.jar") ? "v3-libArthasJniLibrary.dylib" : "libArthasJniLibrary.dylib").toString());
                var context = Class.forName("org.springframework.context.ConfigurableApplicationContext", false, owner.getClassLoader());
                bean = singleton(vm, context, owner, data.getProperty("bean"));
                callable = callable(bean, method);
                if (!callable.canAccess(bean)) throw new Rejected("实例方法或所属类不可访问，请检查 public 修饰符");
            }
            publish(receipt, result, "RUNNING", 2);
            invoke(bean, callable, args, result, receipt);
        } catch (Rejected | Values.Binding e) {
            result.addProperty("error", e.getMessage());
        } catch (UnsatisfiedLinkError e) {
            result.addProperty("error", "原生库加载失败，请核对架构及是否已加载旧版插件");
        } catch (Throwable e) {
            result.addProperty("error", "目标准备失败 · " + e.getClass().getSimpleName());
        } finally {
            thread.setContextClassLoader(previous);
        }
        result.addProperty("elapsedMs", (System.nanoTime() - started) / 1000000);
        var state = result.has("error") ? "REJECTED" : result.get("state").getAsString();
        if (result.has("error") && result.get("seq").getAsInt() >= 2) state = "UNKNOWN";
        var summary = "[AnyDoor] " + data.getProperty("id") + " " + state + " " + result.get("elapsedMs") + " ms";
        if (result.has("stack")) {
            var trace = new StringJoiner(System.lineSeparator()).add(summary);
            result.getAsJsonArray("stack").forEach(line -> trace.add(line.getAsString()));
            System.err.println(trace);
        } else {
            System.out.println(summary);
        }
        if (data.containsKey("ephemeral")) Receipt.seal(result, data.getProperty("ephemeral"));
        publish(receipt, result, state, 4);
        if (result.has("resultText") || result.has("stack") || result.has("sealed")) receipt.scheduleExpiry();
    }

    private static final class Rejected extends IllegalStateException {

        Rejected(String message) { super(message); }

    }

    /**
     * dir 为插件资源目录，path 必须为当前用户私有文件，prefix 区分请求和回执。
     */
    private static Path verify(Path dir, String path, String prefix) throws Exception {
        var file = Path.of(path);
        if (!file.equals(file.toRealPath()) || !file.getParent().equals(dir) || !file.getFileName().toString().startsWith(prefix)
                || !Files.isRegularFile(file) || !Files.getOwner(file).equals(Files.getOwner(dir)) || Files.size(file) > 1048576
                || !Files.getPosixFilePermissions(file).equals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))) throw new Rejected("无效请求文件");
        return file;
    }

    /**
     * classes 为目标快照，name 和 output 必须和 Bridge 解析的类、目录一致。loader 仅用于首次加载静态方法所在类，暂不初始化。
     */
    private static Class<?> checkClass(Class<?>[] classes, String name, String output, Instant start, long modified, ClassLoader loader) throws Exception {
        var matches = Arrays.stream(classes).filter(c -> c.getName().equals(name)).collect(Collectors.toList());
        if (matches.isEmpty() && Objects.nonNull(loader)) matches.add(Class.forName(name, false, loader));
        if (matches.size() != 1) throw new Rejected("类未加载或存在多个类加载器 " + name);
        var owner = matches.get(0);
        var location = Path.of(owner.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
        var bytecode = location.resolve(name.replace('.', '/') + ".class").toRealPath();
        if (!location.equals(Path.of(output)) || !bytecode.startsWith(location)) throw new Rejected("类来源已变化");
        var timestamp = Files.getLastModifiedTime(bytecode).toMillis();
        if (timestamp < modified || timestamp > start.toEpochMilli()) throw new Rejected("源码或字节码已变化，请重新编译并重启应用");
        return owner;
    }

    /**
     * owner 为声明类，data 按声明顺序包含参数名及擦除类型。
     */
    private static Method resolve(Class<?> owner, Properties data) throws Exception {
        var types = new ArrayList<String>();
        var count = Integer.parseInt(data.getProperty("count"));
        for (var i = 0; i < count; i++) types.add(data.getProperty("type" + i));
        var access = data.getProperty("staticAccess", "");
        var isStatic = !access.isEmpty();
        var matches = Arrays.stream(owner.getDeclaredMethods())
            .filter(m -> m.getName().equals(data.getProperty("method")))
            .filter(m -> Modifier.isStatic(m.getModifiers()) == isStatic)
            .filter(m -> "private".equals(access) ? Modifier.isPrivate(m.getModifiers()) : Modifier.isPublic(m.getModifiers()))
            .filter(m -> !m.isSynthetic() && !m.isBridge())
            .filter(m -> Arrays.stream(m.getParameterTypes()).map(Class::getCanonicalName).collect(Collectors.toList()).equals(types))
            .collect(Collectors.toList());
        if (matches.size() != 1) throw new Rejected("方法签名无唯一匹配，请核对编译产物");
        var method = matches.get(0);
        var parameters = method.getParameters();
        var slots = new HashMap<Integer, String>();
        var file = Path.of(data.getProperty("output")).resolve(owner.getName().replace('.', '/') + ".class");
        new ClassReader(Files.readAllBytes(file)).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!method.getName().equals(name) || !org.objectweb.asm.Type.getMethodDescriptor(method).equals(descriptor)) return null;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitLocalVariable(String name, String descriptor, String signature, Label start, Label end, int slot) {
                        slots.merge(slot, name, (a, b) -> a.equals(b) ? a : "");
                    }
                };
            }
        }, ClassReader.SKIP_FRAMES);
        var slot = isStatic ? 0 : 1;
        for (var i = 0; i < count; i++) {
            var p = parameters[i];
            var name = data.getProperty("name" + i);
            if ((!p.isNamePresent() && !slots.containsKey(slot)) || (p.isNamePresent() && !p.getName().equals(name))
                    || !name.equals(slots.getOrDefault(slot, name))) throw new Rejected("参数名缺失或顺序不符，请使用 -parameters 或 -g 重新编译");
            slot += p.getType() == long.class || p.getType() == double.class ? 2 : 1;
        }
        return method;
    }

    /**
     * vm 查找活动上下文，owner 为声明类，selected 为可选 Bean 名称。
     */
    private static Object singleton(VmTool vm, Class<?> context, Class<?> owner, String selected) throws Exception {
        var matches = new IdentityHashMap<Object, String>();
        var aop = Class.forName("org.springframework.aop.support.AopUtils", false, owner.getClassLoader());
        var target = aop.getMethod("getTargetClass", Object.class);
        for (var app : vm.getInstances(context)) {
            if (!Boolean.TRUE.equals(context.getMethod("isActive").invoke(app))) continue;
            var factory = context.getMethod("getBeanFactory").invoke(app);
            var api = context.getMethod("getBeanFactory").getReturnType();
            var names = (String[]) api.getMethod("getSingletonNames").invoke(factory);
            for (var name : names) {
                if (!selected.isEmpty() && !name.equals(selected)) continue;
                var bean = api.getMethod("getSingleton", String.class).invoke(factory, name);
                if (bean == null || !(owner.isInstance(bean) || Proxy.isProxyClass(bean.getClass()))) continue;
                if (owner.equals(target.invoke(null, bean))) matches.put(bean, name);
            }
        }
        if (matches.size() != 1) throw new Rejected("无法确认唯一 Spring 单例，请核对 Bean 名称 " + matches.values().stream().limit(10).collect(Collectors.joining(", ")));
        return matches.keySet().iterator().next();
    }

    /**
     * bean 必须经代理调用，method 为用户所选实现方法。
     */
    private static Method callable(Object bean, Method method) throws Exception {
        if (Proxy.isProxyClass(bean.getClass())) {
            for (var api : bean.getClass().getInterfaces()) {
                if (!api.isAssignableFrom(method.getDeclaringClass())) continue;
                try {
                    return api.getMethod(method.getName(), method.getParameterTypes());
                } catch (NoSuchMethodException ignored) {
                    // 继续检查其他接口。
                }
            }
            throw new Rejected("代理接口未公开该方法");
        }
        if (!bean.getClass().equals(method.getDeclaringClass()) && Modifier.isFinal(method.getModifiers())) throw new Rejected("代理不能拦截 final 方法");
        return method;
    }

    /**
     * bean 和 method 已完成校验，args 仅转换一次，receipt 发布业务终态，result 记录独立的调用和展示状态。
     */
    private static void invoke(Object bean, Method method, Object[] args, JsonObject result, Receipt receipt) throws Exception {
        var start = System.nanoTime();
        Object value;
        try {
            value = method.invoke(bean, args);
        } catch (InvocationTargetException e) {
            var cause = e.getCause();
            result.addProperty("state", "FAILED");
            result.addProperty("durationMs", (System.nanoTime() - start) / 1000000);
            result.addProperty("exception", cause.getClass().getName());
            result.add("stack", FailureTrace.format(cause));
            return;
        }
        result.addProperty("durationMs", (System.nanoTime() - start) / 1000000);
        result.addProperty("returnKind", method.getReturnType() == void.class ? "void" : Objects.isNull(value) ? "null" : "value");
        publish(receipt, result, "SUCCEEDED", 3);
        try {
            var text = new Values().display(value, 0).toString();
            JsonParser.parseString(text);
            result.addProperty("truncated", text.length() > 24000 || text.contains("[截断"));
            result.addProperty("resultText", text.length() > 24000 ? "\"[截断，结果超过 24K 字符]\"" : text);
        } catch (Throwable failure) {
            result.addProperty("displayError", "已执行，展示失败 · " + failure.getClass().getSimpleName());
        }
    }

}
