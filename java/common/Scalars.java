package anydoor;

import java.util.Objects;

/**
 * 限制可转换的类型，避免实例化任意类。
 */
final class Scalars {

    /**
     * type 是源码中解析的参数类型。
     */
    static void check(String type) {
        if (!type.matches("int|long|short|byte|boolean|double|float|char|java[.]lang[.](String|Integer|Long|Double|Float|Short|Byte|Boolean|Character)")) {
            throw new IllegalArgumentException("不是支持的标量");
        }
    }

    /**
     * type 为白名单类型，value 是已经校验过 JSON 类型的文本。
     */
    static Object convert(String type, String value) {
        check(type);
        if (Objects.isNull(value)) {
            if (type.startsWith("java.lang.")) return null;
            throw new IllegalArgumentException("基本类型不能为 null");
        }
        try {
            switch (type) {
                case "java.lang.String": return value;
                case "int": case "java.lang.Integer": return Integer.valueOf(value);
                case "long": case "java.lang.Long": return Long.valueOf(value);
                case "short": case "java.lang.Short": return Short.valueOf(value);
                case "byte": case "java.lang.Byte": return Byte.valueOf(value);
                case "boolean": case "java.lang.Boolean": {
                    if (!value.matches("true|false")) throw new IllegalArgumentException("布尔值无效");
                    return Boolean.valueOf(value);
                }
                case "char": case "java.lang.Character": {
                    if (value.length() != 1) throw new IllegalArgumentException("需要单个字符");
                    return value.charAt(0);
                }
                case "float": case "java.lang.Float": {
                    var number = Float.parseFloat(value);
                    if (!Float.isFinite(number)) throw new NumberFormatException();
                    return number;
                }
                case "double": case "java.lang.Double": {
                    var number = Double.parseDouble(value);
                    if (!Double.isFinite(number)) throw new NumberFormatException();
                    return number;
                }
                default: throw new IllegalArgumentException("类型不支持");
            }
        } catch (NumberFormatException ignored) {
            throw new IllegalArgumentException("数值格式错误或超出类型范围");
        }
    }
}
