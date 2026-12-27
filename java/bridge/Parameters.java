package anydoor;

import com.google.gson.JsonElement;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.*;
import org.objectweb.asm.signature.*;

/**
 * 仅从已确认的目标 classpath 读取类文件，不加载业务类。每次 inspect 或 submit 独立创建。
 */
final class Parameters {

    private static final int MAX_NODES = 256;
    private static final int MAX_CLASS = 8 << 20;
    private final List<Path> paths = new ArrayList<>();
    private final Map<String, Optional<ClassReader>> classes = new HashMap<>();
    private final Map<String, Map<String, String>> comments = new HashMap<>();
    private final Path root;
    private final Runtime.Version version;
    private int left = MAX_NODES;

    /**
     * root 是可信工程，target、cp 来自同一次 JVM 发现。
     */
    Parameters(Path root, Discovery.Target target, String cp) {
        this.root = root;
        version = Runtime.Version.parse(target.jdk().split("[.+-]")[0]);
        for (var entry : cp.split(":")) {
            var path = Path.of(target.cwd()).resolve(entry).normalize();
            if (!paths.contains(path)) paths.add(path);
        }
    }

    record Schema(List<String> types, Map<String, Field> fields) {}

    static final class Field {

        final String type;
        String kind;
        String reason;
        String doc;
        List<String> choices;
        Map<String, Field> fields;
        Field element;

        /**
         * type 为 Java 类型名称，kind 是编辑器使用的结构类型。
         */
        Field(String type, String kind) {
            this.type = type;
            this.kind = kind;
        }

        /**
         * message 为该字段无法展开的原因。
         */
        Field stop(String message) {
            kind = "unknown";
            reason = message;
            fields = null;
            return this;
        }

    }

    // 名称使用 class 文件中的二进制名，嵌套类保留 $。
    private record Ref(String name, List<Ref> args) {}

    /**
     * sink 接收一个完整类型。env 将当前类的类型变量绑定到实际类型。
     */
    private static SignatureVisitor readType(Map<String, Ref> env, Consumer<Ref> sink) {
        return new SignatureVisitor(Opcodes.ASM9) {
            String name;
            final List<Ref> args = new ArrayList<>();

            @Override
            public void visitBaseType(char descriptor) {
                sink.accept(new Ref(Type.getType(String.valueOf(descriptor)).getClassName(), List.of()));
            }

            @Override
            public void visitClassType(String internal) {
                name = internal.replace('/', '.');
            }

            @Override
            public void visitInnerClassType(String inner) {
                name += "$" + inner;
                args.clear();
            }

            @Override
            public void visitTypeVariable(String variable) {
                sink.accept(env.getOrDefault(variable, new Ref("?", List.of())));
            }

            @Override
            public SignatureVisitor visitArrayType() {
                return readType(env, item -> sink.accept(new Ref("[]", List.of(item))));
            }

            @Override
            public void visitTypeArgument() {
                args.add(new Ref("?", List.of()));
            }

            @Override
            public SignatureVisitor visitTypeArgument(char variance) {
                return readType(env, arg -> args.add(variance == SUPER ? new Ref("?", List.of()) : arg));
            }

            @Override
            public void visitEnd() {
                sink.accept(new Ref(name, args));
            }
        };
    }

    /**
     * parsed 为当前光标的源码签名。只接受唯一描述符，避免同名重载之间误选。
     */
    Schema inspect(Source.Parsed parsed) throws IOException {
        var source = parsed.source();
        var owner = read(source.className());
        if (Objects.isNull(owner)) throw new IllegalArgumentException("找不到方法所在的 class 文件，请重新编译");
        var matches = new ArrayList<List<String>>();
        var signatures = new ArrayList<String>();
        owner.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                if (!name.equals(source.methodName()) || (access & (Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC)) != 0) return null;
                if (((access & Opcodes.ACC_STATIC) != 0) != Objects.nonNull(source.staticAccess())) return null;
                var required = "private".equals(source.staticAccess()) ? Opcodes.ACC_PRIVATE : Opcodes.ACC_PUBLIC;
                if ((access & required) == 0) return null;
                var types = Arrays.stream(Type.getArgumentTypes(descriptor)).map(t -> t.getClassName().replace('$', '.')).toList();
                if (types.size() != source.names().size()) return null;
                for (var i = 0; i < types.size(); i++) if (!parsed.candidates().get(i).contains(types.get(i))) return null;
                matches.add(types);
                signatures.add(Objects.requireNonNullElse(signature, descriptor));
                return null;
            }
        }, ClassReader.SKIP_CODE);
        if (matches.size() != 1) throw new IllegalArgumentException("方法签名无唯一匹配，请检查导入、重载并重新编译");
        var refs = new ArrayList<Ref>();
        new SignatureReader(signatures.get(0)).accept(new SignatureVisitor(Opcodes.ASM9) {
            @Override
            public SignatureVisitor visitParameterType() {
                return readType(Map.of(), refs::add);
            }
        });
        var fields = new LinkedHashMap<String, Field>();
        for (var i = 0; i < refs.size(); i++) fields.put(source.names().get(i), expand(refs.get(i), new HashSet<>()));
        return new Schema(matches.get(0), fields);
    }

    /**
     * name 是来自描述符的二进制名。按类名读取本地目录或 JAR 中的单个条目。
     */
    private ClassReader read(String name) throws IOException {
        if (classes.containsKey(name)) return classes.get(name).orElse(null);
        var relative = name.replace('.', '/') + ".class";
        if (relative.startsWith("/") || relative.contains("..") || name.contains("/")) throw new IllegalArgumentException("无效的类型路径");
        ClassReader result = null;
        for (var path : paths) {
            byte[] bytes;
            if (Files.isDirectory(path)) {
                var file = path.resolve(relative);
                if (!Files.isRegularFile(file)) continue;
                if (!file.toRealPath().startsWith(path.toRealPath()) || Files.size(file) > MAX_CLASS) throw new IllegalArgumentException("类文件路径或大小不合法");
                bytes = Files.readAllBytes(file);
            } else if (path.toString().endsWith(".jar") && Files.isRegularFile(path)) {
                try (var jar = new JarFile(path.toFile(), false, JarFile.OPEN_READ, version)) {
                    var item = jar.getJarEntry(relative);
                    if (Objects.isNull(item)) continue;
                    try (var in = jar.getInputStream(item)) {
                        bytes = in.readNBytes(MAX_CLASS + 1);
                    }
                }
            } else continue;
            if (bytes.length > MAX_CLASS || Objects.nonNull(result)) throw new IllegalArgumentException("类过大或来源冲突 " + name);
            result = new ClassReader(bytes);
            if (!result.getClassName().replace('/', '.').equals(name)) throw new IllegalArgumentException("类名与编译文件不匹配");
        }
        classes.put(name, Optional.ofNullable(result));
        return result;
    }

    /**
     * ref 指向当前字段，trail 仅记录当前分支，兄弟节点可以重复使用同一类型。
     */
    private Field expand(Ref ref, Set<String> trail) {
        var type = ref.name();
        var field = new Field(type, "scalar");
        if (--left < 0 || trail.size() >= 15) return field.stop("示例展开已达上限");
        if (type.equals("?") || type.equals("java.lang.Object")) return field.stop("泛型未确定，请使用具体类型");
        if (type.matches("boolean|byte|short|int|long|float|double|char|java\\.lang\\.(String|Integer|Long|Double|Float|Short|Byte|Boolean|Character)|java\\.math\\.(BigDecimal|BigInteger)|java\\.time\\.(LocalDate|LocalDateTime)")) return field;
        if (type.equals("[]") || type.matches("java\\.util\\.(List|Collection|Set|ArrayList)")) {
            if (ref.args().size() != 1) return field.stop("缺少元素类型");
            field.kind = "array";
            field.element = expand(ref.args().get(0), trail);
            return field;
        }
        if (type.equals("java.util.Map") || type.equals("java.util.HashMap")) {
            if (ref.args().size() != 2 || !ref.args().get(0).name().equals("java.lang.String")) return field.stop("仅支持 String 键的 Map");
            field.kind = "map";
            field.element = expand(ref.args().get(1), trail);
            return field;
        }
        if (type.startsWith("java.")) return field.stop("暂不支持此 JDK 类型");
        if (!trail.add(type)) return field.stop("循环引用，停止展开");
        try {
            field.fields = new LinkedHashMap<>();
            field.kind = "object";
            var current = ref;
            var parents = new HashSet<String>();
            while (!current.name().equals("java.lang.Object")) {
                if (!parents.add(current.name())) return field.stop("继承关系冲突");
                var reader = read(current.name());
                if (Objects.isNull(reader)) return field.stop("缺少类型元数据");
                var visitor = new Members(current);
                reader.accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
                if ((reader.getAccess() & Opcodes.ACC_ENUM) != 0) {
                    field.kind = "enum";
                    field.choices = visitor.constants;
                    field.fields = null;
                    return field;
                }
                if (current == ref && (!visitor.constructor || (reader.getAccess() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE | Opcodes.ACC_RECORD)) != 0)) {
                    return field.stop("需要可实例化的普通类和无参构造器");
                }
                var doc = comments.computeIfAbsent(current.name(), key -> Source.comments(root, paths, key));
                for (var entry : visitor.members.entrySet()) {
                    if (left <= 0) {
                        field.reason = "字段较多，仅显示部分示例";
                        return field;
                    }
                    var name = entry.getKey();
                    var child = expand(entry.getValue(), trail);
                    child.doc = doc.get(name);
                    if (field.fields.put(name, child) != null) return field.stop("父子类存在同名字段 " + name);
                }
                current = visitor.parent;
            }
            return field;
        } catch (IOException | IllegalArgumentException e) {
            return field.stop("无法唯一读取类型，请核对依赖和编译目录");
        } finally {
            trail.remove(type);
        }
    }

    private static final class Members extends ClassVisitor {

        final Ref ref;
        final Map<String, Ref> env = new HashMap<>();
        final Map<String, Ref> members = new LinkedHashMap<>();
        final List<String> constants = new ArrayList<>();
        Ref parent;
        boolean constructor;

        /**
         * ref 为当前类及其实际泛型参数。
         */
        Members(Ref ref) {
            super(Opcodes.ASM9);
            this.ref = ref;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            parent = new Ref(superName.replace('/', '.'), List.of());
            if (Objects.isNull(signature)) return;
            new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {
                @Override
                public void visitFormalTypeParameter(String key) {
                    if (env.size() < ref.args().size()) env.put(key, ref.args().get(env.size()));
                }

                @Override
                public SignatureVisitor visitSuperclass() {
                    return readType(env, value -> parent = value);
                }
            });
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            if (name.equals("<init>") && descriptor.equals("()V")) constructor = true;
            return null;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            if ((access & Opcodes.ACC_ENUM) != 0) constants.add(name);
            if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC)) == 0) {
                new SignatureReader(Objects.requireNonNullElse(signature, descriptor)).acceptType(readType(env, item -> members.put(name, item)));
            }
            return null;
        }

    }

    /**
     * fields 为可确定的字段，values 为本次实参，path 保留完整对象路径。
     */
    static void validate(Map<String, Field> fields, com.google.gson.JsonObject values, String path) {
        for (var entry : values.entrySet()) {
            var key = entry.getKey();
            var field = fields.get(key);
            if (Objects.isNull(field)) throw new IllegalArgumentException(path + key + " 未知或只读字段");
            validate(field, entry.getValue(), path + key);
        }
    }

    /**
     * field 为字节码描述，value 为实际值，path 用于提示。只检查能静态确定的约束。
     */
    private static void validate(Field field, JsonElement value, String path) {
        var type = field.type;
        if (value.isJsonNull()) {
            if (type.matches("boolean|byte|short|int|long|float|double|char")) throw new IllegalArgumentException(path + " 基本类型不可为空");
            return;
        }
        switch (field.kind) {
            case "unknown" -> {
                if (field.reason.startsWith("仅支持") || field.reason.startsWith("需要可实例化") || field.reason.startsWith("父子类")) throw new IllegalArgumentException(path + " " + field.reason);
            }
            case "object" -> {
                if (!value.isJsonObject()) throw new IllegalArgumentException(path + " 需要对象");
                if (Objects.isNull(field.reason)) validate(field.fields, value.getAsJsonObject(), path + ".");
            }
            case "map" -> {
                if (!value.isJsonObject()) throw new IllegalArgumentException(path + " 需要 Map");
                for (var item : value.getAsJsonObject().entrySet()) validate(field.element, item.getValue(), path + ".*");
            }
            case "array" -> {
                if (!value.isJsonArray()) throw new IllegalArgumentException(path + " 需要数组");
                var i = 0;
                for (var item : value.getAsJsonArray()) validate(field.element, item, path + "[" + i++ + "]");
            }
            default -> {
                try {
                    var scalar = value.getAsJsonPrimitive();
                    if (field.kind.equals("enum")) {
                        if (!scalar.isString() || !field.choices.contains(scalar.getAsString())) throw new IllegalArgumentException();
                    } else Scalars.parse(type, scalar);
                } catch (RuntimeException ex) {
                    throw new IllegalArgumentException(path + " 类型或范围不符，期望 " + type);
                }
            }
        }
    }

}
