package anydoor;

import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.*;
import demo.Input;

/**
 * 在独立编译目录直接检查描述符、泛型与预检规则。
 */
public class SchemaChecks {

    public static class Parent<T> {

        public T item;

    }

    public static class Page<T> extends Parent<T> {

        public List<T> rows;

    }

    public static class Child extends Parent<List<Input>> {

        public final int readOnly = 7;
        public static String ignored;

    }

    public static class WithoutDefault {

        /**
         * name 仅用于验证缺少无参构造器的情形。
         */
        public WithoutDefault(String name) {}

    }

    /**
     * 模板检查不得调用此方法或实例化任何入参。
     */
    public static void checkTypes(Page<Input> page, List<? extends Input> rows, Map<Long, Input> unsupported, Child child, WithoutDefault immutable) {
        throw new AssertionError("不应执行示例");
    }

    /**
     * input 为通配符导入的 DTO。
     */
    public static void wildcard(Input input) {}

    public static void check() throws Exception {
        var path = Path.of("tests/SchemaChecks.java");
        var text = java.nio.file.Files.readString(path);
        var parsed = Source.parse(text, text.indexOf("checkTypes("));
        var target = new Discovery.Target("1", "", "", "", "", "17", "", Path.of("").toAbsolutePath().toString(), "", "");
        var schema = new Parameters(Path.of("").toRealPath(), target, ".work/checks").inspect(parsed);
        var fields = schema.fields();
        var item = fields.get("page").fields.get("item");
        assert item.fields.get("next").reason.contains("循环");
        assert item.fields.get("items").element.element.type.equals("java.lang.Long");
        assert fields.get("rows").element.fields.get("amount").type.equals("java.math.BigDecimal");
        assert fields.get("child").fields.keySet().equals(Set.of("item"));
        assert fields.get("child").fields.get("item").element.fields.containsKey("date");
        assert fields.get("unsupported").reason.contains("String");
        assert fields.get("immutable").reason.contains("无参");
        var json = JsonParser.parseString("{\"page\":{\"rows\":[{\"date\":\"2026-02-30\"}]}}").getAsJsonObject();
        try {
            Parameters.validate(fields, json, "");
            throw new AssertionError("应拒绝无效日期");
        } catch (IllegalArgumentException expected) {
            assert expected.getMessage().contains("page.rows[0].date");
        }
        var wildcard = text.replace("import demo.Input;", "import demo.*;");
        var source = Source.parse(wildcard, wildcard.indexOf("wildcard(Input"));
        assert new Parameters(Path.of("").toRealPath(), target, ".work/checks").inspect(source).types().equals(List.of("demo.Input"));
        var jar = Path.of(".work/schema-test.jar");
        try (var out = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.jar.JarEntry("demo/Input.class"));
            java.nio.file.Files.copy(Path.of(".work/checks/demo/Input.class"), out);
            out.closeEntry();
        }
        var onlyOwner = Path.of(".work/schema-owner/anydoor");
        java.nio.file.Files.createDirectories(onlyOwner);
        java.nio.file.Files.copy(Path.of(".work/checks/anydoor/SchemaChecks.class"), onlyOwner.resolve("SchemaChecks.class"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        var jarSchema = new Parameters(Path.of("").toRealPath(), target, ".work/schema-owner:" + jar).inspect(source);
        assert jarSchema.fields().get("input").fields.containsKey("amount");
    }

}
