直接调用运行中的本地 Java 静态方法和 Spring 单例 Bean 方法。支持复用 JSON 参数、以树形查看返回值、复制脱敏异常链。

选择 JVM 后自动展开 DTO、泛型集合和枚举。光标放在 JSON 对象或枚举值内按 **⌥/** 查看候选。参数管理可补全缺失字段或撤销。运行前请核对示例值。已加载旧 Agent 的应用请先重启再使用新转换。

### 第一次调用

1. 在 AnyDoor 权限中选择完整 JDK 17 或 21 的 Java 可执行文件。用 Run 或 Debug 启动本地 Java 应用，保存 Java 源码。
2. 在顶层类的 public/private 静态方法或 Spring 单例的 public 实例方法内右键选择 **Run AnyDoor**（⌘⌥⇧D），核对应用和 PID。
3. 以示例方法 `greet(String name)` 为例，输入 `{"name":"Ada"}`，按 **⌘Enter**，即可看到 `Hello, Ada`。无参方法填写 `{}`。

按 **⌘⌥⇧S** 重新打开上次方法。关窗不会中止执行，重试前请先检查「最近调用」和应用控制台。

**macOS Apple Silicon** · 仅限可信的本地开发环境。调用可能修改数据，分享日志前请检查敏感信息。
