package anydoor;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import javax.lang.model.element.Modifier;
import javax.tools.*;

/**
 * 只解析语法树，不运行注解处理器，不加载业务依赖。
 */
record Source(String className, String methodName, List<String> types, List<String> names, String staticAccess) {

    /**
     * text 为已保存的源码，cursor 是 UTF-16 偏移。
     */
    static Source locate(String text, int cursor) throws Exception {
        return parse(text, cursor).source();
    }

    /**
     * root 和 paths 来自受信项目，name 是字段声明类。只为能对应源码的本地类读取 Javadoc。
     */
    static Map<String, String> comments(Path root, List<Path> paths, String name) {
        var parts = name.split("[$]");
        var relative = parts[0].replace('.', '/');
        var docs = new HashMap<String, String>();
        for (var path : paths) {
            if (!path.endsWith("target/classes") || !Files.isRegularFile(path.resolve(relative + ".class"))) continue;
            try {
                var source = path.getParent().getParent().resolve("src/main/java/" + relative + ".java").toRealPath();
                if (!source.startsWith(root) || Files.size(source) > 1048576 || Files.getLastModifiedTime(source).compareTo(Files.getLastModifiedTime(path.resolve(relative + ".class"))) > 0) continue;
                var compiler = ToolProvider.getSystemJavaCompiler();
                try (var manager = compiler.getStandardFileManager(null, null, java.nio.charset.StandardCharsets.UTF_8)) {
                    var task = (JavacTask) compiler.getTask(null, manager, new DiagnosticCollector<>(), List.of("-proc:none"), null, manager.getJavaFileObjects(source));
                    var unit = task.parse().iterator().next();
                    var trees = Trees.instance(task);
                    List<? extends Tree> members = unit.getTypeDecls();
                    for (var part : parts) {
                        var simple = part.substring(part.lastIndexOf('.') + 1);
                        var owner = members.stream().filter(t -> t instanceof ClassTree c && c.getSimpleName().contentEquals(simple)).findFirst();
                        if (owner.isEmpty()) return Map.of();
                        members = ((ClassTree) owner.get()).getMembers();
                    }
                    for (var member : members) {
                        if (!(member instanceof VariableTree f)) continue;
                        var doc = trees.getDocComment(trees.getPath(unit, f));
                        if (Objects.nonNull(doc) && !doc.isBlank()) {
                            var line = doc.strip().lines().findFirst().orElse("");
                            docs.put(f.getName().toString(), line.substring(0, Math.min(120, line.length())));
                        }
                    }
                }
            } catch (java.io.IOException e) {
                // 源码缺失时仍可根据字节码生成模板。
                return Map.of();
            }
        }
        return docs;
    }

    // 备选名称只用于核对编译描述符，不加入历史记录的签名。
    record Parsed(Source source, List<Set<String>> candidates) {}

    /**
     * text 为编辑器原文，cursor 是方法内的 UTF-16 偏移。
     */
    static Parsed parse(String text, int cursor) throws Exception {
        var file = new SimpleJavaFileObject(URI.create("string:///Current.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        };
        var errors = new DiagnosticCollector<JavaFileObject>();
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (Objects.isNull(compiler)) throw new IllegalArgumentException("请选择完整 JDK 的 java");
        var task = (JavacTask) compiler.getTask(null, null, errors, List.of("-proc:none"), null, List.of(file));
        var unit = task.parse().iterator().next();
        if (errors.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
            throw new IllegalArgumentException("源码存在语法错误，请检查文件和 JDK 版本");
        }
        var positions = Trees.instance(task).getSourcePositions();
        for (Tree tree : unit.getTypeDecls()) {
            if (!(tree instanceof ClassTree owner) || tree.getKind() != Tree.Kind.CLASS) continue;
            for (Tree member : owner.getMembers()) {
                if (!(member instanceof MethodTree method) || Objects.isNull(method.getReturnType())) continue;
                if (cursor < positions.getStartPosition(unit, member) || cursor >= positions.getEndPosition(unit, member)) continue;
                var flags = method.getModifiers().getFlags();
                if (Objects.isNull(method.getBody())) throw new IllegalArgumentException("请选择有方法体的 Java 方法");
                var isStatic = flags.contains(Modifier.STATIC);
                if (!flags.contains(Modifier.PUBLIC) && !(isStatic && flags.contains(Modifier.PRIVATE))) {
                    throw new IllegalArgumentException("仅支持 public 实例方法、public static 或 private static 方法");
                }
                // 局部类和匿名类内部的方法不应误匹配其外层方法。
                new com.sun.source.util.TreeScanner<Void, Void>() {
                    @Override
                    public Void visitClass(ClassTree node, Void unused) {
                        if (positions.getStartPosition(unit, node) <= cursor && cursor < positions.getEndPosition(unit, node)) {
                            throw new IllegalArgumentException("不支持局部类或匿名类");
                        }
                        return null;
                    }
                }.scan(method.getBody(), null);
                var imports = unit.getImports().stream().filter(item -> !item.isStatic()).map(item -> item.getQualifiedIdentifier().toString()).toList();
                var candidates = new ArrayList<Set<String>>();
                var typeList = new ArrayList<String>();
                var nameList = new ArrayList<String>();
                for (var parameter : method.getParameters()) {
                    var type = parameter.getType().toString().replaceAll("<.*>", "");
                    var base = type.replace("[]", "");
                    var resolved = base;
                    if (base.contains(".")) {
                        var outer = base.substring(0, base.indexOf('.'));
                        var imported = imports.stream().filter(n -> n.endsWith("." + outer)).findFirst();
                        if (imported.isPresent()) resolved = imported.get() + base.substring(outer.length());
                        else if (Character.isUpperCase(outer.charAt(0)) && unit.getPackageName() != null) resolved = unit.getPackageName() + "." + base;
                    }
                    if (!base.contains(".") && !base.matches("int|float|double|char|long|short|boolean|byte")) {
                        var imported = imports.stream().filter(n -> n.endsWith("." + base)).findFirst();
                        if (imported.isPresent()) resolved = imported.get();
                        else if (base.matches("String|Integer|Long|Double|Float|Short|Byte|Boolean|Character")) resolved = "java.lang." + base;
                        else if (base.matches("Map|List|Set|Collection|ArrayList|HashMap")) resolved = "java.util." + base;
                        else if (base.matches("LocalDate|LocalDateTime")) resolved = "java.time." + base;
                        else if (base.equals("BigDecimal")) resolved = "java.math.BigDecimal";
                        else if (unit.getPackageName() != null) resolved = unit.getPackageName() + "." + base;
                    }
                    var suffix = type.substring(base.length());
                    typeList.add(resolved + suffix);
                    var options = new LinkedHashSet<String>();
                    options.add(resolved + suffix);
                    var first = base.split("[.]")[0];
                    if (Character.isUpperCase(first.charAt(0)) && imports.stream().noneMatch(n -> n.endsWith("." + first))) {
                        var prefix = Objects.isNull(unit.getPackageName()) ? "" : unit.getPackageName() + ".";
                        options.add(prefix + owner.getSimpleName() + "." + type);
                        options.add(prefix + type);
                        for (var item : unit.getImports()) {
                            var name = item.getQualifiedIdentifier().toString();
                            if (name.endsWith(".*")) options.add(name.substring(0, name.length() - 1) + type);
                            else if (item.isStatic() && name.endsWith("." + first)) options.add(name + type.substring(first.length()));
                        }
                    }
                    candidates.add(options);
                    nameList.add(parameter.getName().toString());
                }
                var prefix = Objects.isNull(unit.getPackageName()) ? "" : unit.getPackageName() + ".";
                return new Parsed(new Source(prefix + owner.getSimpleName(), method.getName().toString(), typeList, nameList, isStatic ? (flags.contains(Modifier.PRIVATE) ? "private" : "public") : null), candidates);
            }
        }
        throw new IllegalArgumentException("请将光标放在顶层类的 public 实例方法或 public/private 静态方法内");
    }
}
