package anydoor.v3;

import java.lang.instrument.Instrumentation;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/**
 * 隔离应用自身的 Gson、ASM 和旧版 Agent。原生库由本版本的固定加载器持有。
 */
public final class Entry {

    private static URLClassLoader loader;

    /**
     * path 是一次性请求，instrumentation 由目标 JVM 提供。
     */
    public static synchronized void agentmain(String path, Instrumentation instrumentation) throws Exception {
        if (loader == null) {
            var base = Path.of(Entry.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
            var prefix = Entry.class.getProtectionDomain().getCodeSource().getLocation().getPath().endsWith("/v3-agent.jar") ? "v3-" : "";
            var urls = new ArrayList<URL>();
            for (var file : List.of("worker.jar", "gson.jar", "asm.jar", "vmtool.jar")) urls.add(base.resolve(prefix + file).toUri().toURL());
            loader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
        }
        loader.loadClass("anydoor.Agent").getMethod("agentmain", String.class, Instrumentation.class).invoke(null, path, instrumentation);
    }

}
