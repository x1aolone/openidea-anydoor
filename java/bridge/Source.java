package anydoor;

import com.sun.source.tree.*;
import com.sun.source.util.JavacTask;
import com.sun.source.util.Trees;
import java.net.URI;
import java.util.*;
import javax.lang.model.element.Modifier;
import javax.tools.*;

/**
 * 只解析语法树，不运行注解处理器，不加载业务依赖。
 */
record Source(String className, String methodName, List<String> types, List<String> names) {

    /**
     * text 为已保存的源码，cursor 是 UTF-16 偏移。
     */
    static Source locate(String text, int cursor) throws Exception {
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
                if (!flags.contains(Modifier.PUBLIC) || flags.contains(Modifier.STATIC) || Objects.isNull(method.getBody())) break;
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
                var typeList = new ArrayList<String>();
                var nameList = new ArrayList<String>();
                for (var parameter : method.getParameters()) {
                    var type = parameter.getType().toString().replaceAll("<.*>", "");
                    var base = type.replace("[]", "");
                    var resolved = base;
                    if (!base.contains(".") && !base.matches("int|float|double|char|long|short|boolean|byte")) {
                        var imported = unit.getImports().stream().map(item -> item.getQualifiedIdentifier().toString()).filter(n -> n.endsWith("." + base)).findFirst();
                        if (imported.isPresent()) resolved = imported.get();
                        else if (base.matches("String|Integer|Long|Double|Float|Short|Byte|Boolean|Character")) resolved = "java.lang." + base;
                        else if (base.matches("Map|List|Set|Collection|ArrayList|HashMap")) resolved = "java.util." + base;
                        else if (base.matches("LocalDate|LocalDateTime")) resolved = "java.time." + base;
                        else if (base.equals("BigDecimal")) resolved = "java.math.BigDecimal";
                        else if (unit.getPackageName() != null) resolved = unit.getPackageName() + "." + base;
                    }
                    typeList.add(resolved + type.substring(base.length()));
                    nameList.add(parameter.getName().toString());
                }
                var prefix = Objects.isNull(unit.getPackageName()) ? "" : unit.getPackageName() + ".";
                return new Source(prefix + owner.getSimpleName(), method.getName().toString(), typeList, nameList);
            }
        }
        throw new IllegalArgumentException("请将光标放在顶层类的 public 实例方法内");
    }
}
