package anydoor;

import com.google.gson.*;
import java.lang.reflect.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 只按方法声明构造参数，结果只读字段，不调用业务 getter。
 */
final class Values {

    private static final Pattern SECRET = Pattern.compile("(?i)pass(word|wd)?|secret|bearer|credential|cookie|token|auth|api[_-]?key|private[_-]?key|phone|mobile|email|身份证|密码|密钥");
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private int remaining = 256;

    /**
     * type 是实际声明，value 为原始 JSON，path 为错误定位路径。
     */
    static Object convert(Type type, JsonElement value, String path) {
        return convert(type, value, path, Map.of());
    }

    /**
     * type 为声明类型，value 为 JSON 参数，path 为报错位置，env 为当前类及父类的泛型绑定。
     */
    private static Object convert(Type type, JsonElement value, String path, Map<TypeVariable<?>, Type> env) {
        try {
            if (value.isJsonNull() && (!(type instanceof Class) || !((Class<?>) type).isPrimitive())) return null;
            if (type instanceof TypeVariable) type = env.getOrDefault(type, type);
            if (type instanceof WildcardType) {
                var wildcard = (WildcardType) type;
                if (wildcard.getLowerBounds().length != 0 || wildcard.getUpperBounds().length != 1) throw new IllegalArgumentException();
                type = wildcard.getUpperBounds()[0];
                if (type instanceof TypeVariable) type = env.getOrDefault(type, type);
            }
            var generic = type instanceof ParameterizedType ? (ParameterizedType) type : null;
            var raw = (Class<?>) (generic == null ? type : generic.getRawType());
            if (raw.isArray()) {
                var items = value.getAsJsonArray();
                var array = Array.newInstance(raw.getComponentType(), items.size());
                for (var i = 0; i < items.size(); i++) Array.set(array, i, convert(raw.getComponentType(), items.get(i), path + "[" + i + "]", env));
                return array;
            }
            if (generic != null) {
                var types = generic.getActualTypeArguments();
                if (raw == List.class || raw == Collection.class || raw == ArrayList.class || raw == Set.class) {
                    Collection<Object> items = raw == Set.class ? new LinkedHashSet<>() : new ArrayList<>();
                    var i = 0;
                    for (var item : value.getAsJsonArray()) items.add(convert(types[0], item, path + "[" + i++ + "]", env));
                    return items;
                }
                if ((raw == Map.class || raw == HashMap.class) && env.getOrDefault(types[0], types[0]) == String.class) {
                    var entries = new LinkedHashMap<String, Object>();
                    for (var item : value.getAsJsonObject().entrySet()) entries.put(item.getKey(), convert(types[1], item.getValue(), path + ".*", env));
                    return entries;
                }
                if (raw.getClassLoader() == null) throw new IllegalArgumentException();
            }
            if (value.isJsonObject() && !raw.isInterface() && raw.getClassLoader() != null && !raw.getName().matches("(java|javax|sun|jdk|org.springframework|com.google|anydoor)\\..*")
                    && !AutoCloseable.class.isAssignableFrom(raw) && !ClassLoader.class.isAssignableFrom(raw) && !Runnable.class.isAssignableFrom(raw)) {
                var fields = new HashMap<String, Field>();
                var bindings = new HashMap<>(env);
                Type declared = type;
                for (var c = raw; c != Object.class; c = c.getSuperclass()) {
                    if (declared instanceof ParameterizedType) {
                        var args = ((ParameterizedType) declared).getActualTypeArguments();
                        var keys = c.getTypeParameters();
                        for (var i = 0; i < keys.length; i++) bindings.put(keys[i], bindings.getOrDefault(args[i], args[i]));
                    }
                    declared = c.getGenericSuperclass();
                    for (var field : c.getDeclaredFields()) {
                        if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers()) || field.isSynthetic()) continue;
                        if (fields.put(field.getName(), field) != null) throw new IllegalArgumentException();
                    }
                }
                var constructor = raw.getDeclaredConstructor();
                constructor.setAccessible(true);
                var object = constructor.newInstance();
                for (var entry : value.getAsJsonObject().entrySet()) {
                    var field = fields.get(entry.getKey());
                    if (field == null) throw new Binding(path + " 有未知或只读字段");
                    field.setAccessible(true);
                    field.set(object, convert(field.getGenericType(), entry.getValue(), path + "." + field.getName(), bindings));
                }
                return object;
            }
            var item = value.getAsJsonPrimitive();
            if (raw.isEnum() && item.isString()) {
                for (var option : raw.getEnumConstants()) if (((Enum<?>) option).name().equals(item.getAsString())) return option;
                throw new IllegalArgumentException();
            }
            return Scalars.parse(raw.getName(), item);
        } catch (Binding failure) {
            throw failure;
        } catch (Exception failure) {
            throw new Binding(path + " 类型、格式或范围不符，期望 " + type.getTypeName());
        }
    }

    static final class Binding extends IllegalArgumentException {

        Binding(String message) { super(message); }

    }

    /**
     * value 为结果，depth 为递归层级。
     */
    JsonElement display(Object value, int depth) throws Exception {
        if (value == null) return JsonNull.INSTANCE;
        if (--remaining < 0 || depth > 6) return new JsonPrimitive("[截断]");
        var type = value.getClass();
        if (value instanceof String || value instanceof Character || value instanceof LocalDate || value instanceof LocalDateTime) {
            var text = value.toString();
            if (SECRET.matcher(text).find()) return new JsonPrimitive("***");
            return new JsonPrimitive(text.length() > 1024 ? text.substring(0, 1024) + "[截断]" : text);
        }
        if (value instanceof Boolean) return new JsonPrimitive((Boolean) value);
        if (value instanceof Number && Objects.isNull(type.getClassLoader())) {
            if (value instanceof Double && !Double.isFinite((Double) value) || value instanceof Float && !Float.isFinite((Float) value)) {
                throw new IllegalArgumentException("非有限数字无法表示为 JSON");
            }
            return new JsonPrimitive((Number) value);
        }
        if (value instanceof Enum) return new JsonPrimitive(((Enum<?>) value).name());
        if (Proxy.isProxyClass(type) || type.getName().contains("$$") || value instanceof AutoCloseable || type.getName().matches("(org.hibernate|org.springframework|java.io|java.sql|java.net)\\..*")) return new JsonPrimitive("[未展开]");
        if (!seen.add(value)) return new JsonPrimitive("[循环或重复引用]");
        if (type.isArray() || value instanceof Collection && type.getClassLoader() == null) {
            var result = new JsonArray();
            if (type.isArray()) {
                for (var i = 0; i < Array.getLength(value) && remaining >= 0; i++) result.add(display(Array.get(value, i), depth + 1));
            } else {
                for (var item : (Collection<?>) value) {
                    result.add(display(item, depth + 1));
                    if (remaining < 0) break;
                }
            }
            return result;
        }
        var result = new JsonObject();
        if (value instanceof Map && type.getClassLoader() == null) {
            for (var item : ((Map<?, ?>) value).entrySet()) {
                if (!(item.getKey() instanceof String)) return new JsonPrimitive("[非字符串键]");
                var key = (String) item.getKey();
                if (SECRET.matcher(key).find()) result.addProperty(key, "***");
                else result.add(key, display(item.getValue(), depth + 1));
                if (remaining < 0 || result.size() >= 128) { result.addProperty("…", "[截断]"); break; }
            }
            return result;
        }
        if (type.getClassLoader() == null || value instanceof Collection || value instanceof Map) return new JsonPrimitive("[未展开]");
        for (var c = type; c != Object.class && c.getClassLoader() != null; c = c.getSuperclass()) {
            for (var field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers()) || field.isSynthetic()) continue;
                if (SECRET.matcher(field.getName()).find()) result.addProperty(field.getName(), "***");
                else if (field.trySetAccessible()) result.add(field.getName(), display(field.get(value), depth + 1));
                if (remaining < 0) return result;
            }
        }
        return result;
    }

}
