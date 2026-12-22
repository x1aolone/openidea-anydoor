package anydoor;

import com.google.gson.JsonArray;
import java.util.*;
import java.util.regex.Pattern;

/**
 * 在目标 JVM 中只生成一份脱敏文本，控制台和回执共用。
 */
final class FailureTrace {

    private static final int MAX_CHARS = 24000;
    private static final int MAX_ERRORS = 16;
    private static final int MAX_FRAMES = 256;
    // 命中敏感字段后隐藏整个后缀，避免引号、换行或空格造成部分泄漏。
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}\\p{Zl}\\p{Zp}]");
    private static final Pattern SECRET = Pattern.compile("(?i)(?:password|passwd|pass|pwd|token|secret|authorization|auth|cookie|email|phone|mobile|身份证|api[-_ ]?key|private[-_ ]?key|credential|session[-_ ]?id|密码|密钥)[\"']?\\s*(?:[:=]|\\s)|\\b(?:bearer|basic)\\s+|://[^\\s/]+@|-----BEGIN [^\\n]*PRIVATE KEY");
    private final Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<String> lines = new ArrayList<>();
    private int remaining = MAX_CHARS;

    /**
     * failure 为已去掉反射包装的异常。异常类可能重写访问器，诊断失败不能改变调用状态。
     */
    static JsonArray format(Throwable failure) {
        var trace = new FailureTrace();
        try {
            trace.append(failure, "", null);
        } catch (Throwable ignored) {
            trace.lines.add("[部分异常信息不可读取]");
        }
        var result = new JsonArray();
        trace.lines.forEach(result::add);
        return result;
    }

    /**
     * text 为即将输出的单行内容。
     */
    private void line(String text) {
        if (remaining <= 0) return;
        var matcher = SECRET.matcher(text);
        if (matcher.find()) text = text.substring(0, matcher.start()) + "[敏感内容已隐藏]";
        text = CONTROL.matcher(text).replaceAll(" ");
        remaining -= text.length() + 1;
        lines.add(remaining > 0 ? text : "[堆栈过长，已截断]");
    }

    /**
     * error 为当前异常，prefix 标识原因或附加异常，parent 用于压缩公共栈尾。
     */
    private void append(Throwable error, String prefix, StackTraceElement[] parent) {
        if (remaining <= 0) return;
        if (seen.size() >= MAX_ERRORS) {
            line("[异常链过长，已截断]");
            return;
        }
        var type = error.getClass().getName();
        if (!seen.add(error)) {
            line(prefix + "[循环引用 " + type + "]");
            return;
        }
        var message = error.getMessage();
        if (Objects.nonNull(message) && message.length() > 2048) message = message.substring(0, 2048) + "…[截断]";
        line(prefix + type + (Objects.isNull(message) || message.isBlank() ? "" : ": " + message));
        var frames = error.getStackTrace();
        var count = frames.length;
        if (Objects.nonNull(parent)) {
            for (var i = parent.length - 1; i >= 0 && count > 0 && frames[count - 1].equals(parent[i]); i--) count--;
        }
        for (var i = 0; i < Math.min(MAX_FRAMES, count) && remaining > 0; i++) line("    at " + frames[i]);
        if (count > MAX_FRAMES) line("    [堆栈帧已截断]");
        if (count < frames.length) line("    ... " + (frames.length - count) + " more");
        var cause = error.getCause();
        if (Objects.nonNull(cause)) append(cause, "Caused by: ", frames);
        var suppressed = error.getSuppressed();
        for (var i = 0; i < suppressed.length; i++) {
            if (i >= MAX_ERRORS || seen.size() >= MAX_ERRORS || remaining <= 0) {
                line("[附加异常已截断]");
                break;
            }
            append(suppressed[i], "Suppressed: ", frames);
        }
    }

}
