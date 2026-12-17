# AnyDoor 0.2.0 本地验收

> 公开版已将业务项目标识、示例类名、业务端口与相关进程号替换为示意值。

2026-12-17 · macOS Apple Silicon · OpenIDEA 0.1.58 · [使用说明](../README.md) · [验收要求](implementation-plan-v2.md#acceptance)

## 交付与复现

本地未签名安装包为 `dist/x1aolone.anydoor-0.2.0.oiplugin`，SHA-256 为 `91ba32c981c54bd3b02b32186632526ddf5a1eb608a581e6c5351a2d94419782`。回退使用 dist 根目录的 0.1.0 包，摘要为 `801de23298430b35b8405e49f91e1d698731074e6f4eae8a844decc3e9fce02b`。两包均通过摘要校验。0.2.0 重构建摘要相同，0.1.58 与 0.1.60 两版 CLI 检查通过。后者未做图形界面测试。

- `bash scripts/build.sh` 构建并校验 Agent、隔离加载器和依赖的基础 class 主版本不超过 55。Bridge 用 JDK 17 编译，插件运行选 JDK 21。
- `bash scripts/test.sh` 运行 Java 断言及 Node 8 项测试，涵盖重载、DTO、失精、反转义重复键、敏感字段、循环、点击去重、批量上限与超时。全部通过。
- `cargo test --locked` 5 项通过。使用 SDK MockHost 检查权限不足、无语义服务、项目切换、旧请求和敏感历史。WASM 编译检查通过。
- `python tests/integration.py` 使用 [多模块示例](../examples/multi-demo)，准备方式见 [README](../README.md)。每个 JDK 建立单独临时目录模拟 OpenIDEA 输出和模型，真实启动示例 JVM，验证错误项目、过期 PID、请求去重、回执、禁用动态加载。仅按脚本创建的子进程 PID 选择目标。
- 本地日志存放在忽略的 .work 目录。release-recheck.log 记录最终构建和单测，post-integration.log 记录三版本集成及错位检查，v2ui.log 和 post-upgrade.log 记录升级前后界面示例，v2results.log 记录桥接结果，v2demo2.log 和 v2jdk.log 记录切面次数，v2timeout.log 为故意超时的客户端日志。CI 工作流未远程触发。未推送或签名发布。

## A01 至 A14

| 项目 | 观察与边界 |
|---|---|
| A01 | 只读扫描真实项目得到唯一 AccountApplication、account-api-launcher、Debug、11.0.2、x86_64、PID 12345。验证了真实 @args 及缓存映射。自动选中另由示例 UI 和面板测试验证。未对 账户服务 Attach、加载 Agent 或调用业务方法 |
| A02 | 通过。两应用同时 Debug 时，lsof 确认 TCP 8082 由 OrderApplication（PID 23456）监听。用已安装 0.2.0 的 Bridge 执行只读 inspect，订单项目 OrderService.listItems 仅得到 order-launcher 的 23456，账户服务 的 UserClient.getUser(Long) 仅得到 account-api-launcher 的 12345。两者均为 JDK 11.0.2 x86_64，各自候选唯一。未对业务 JVM Attach，未发送业务请求。PID 仅代表本次现场 |
| A03 | 同时开启多个同名示例可分别按 PID 选择，进程退出后提交被拒绝。面板单测验证刷新保留输入及旧选择失效 |
| A04 | JDK 11.0.2 x86_64、17.0.3 arm64、21.0.8 arm64 实际加载并调用成功。三个版本均以禁止动态加载选项再启动并确认不能选择。21 会报告 JVM 动态加载警告 |
| A05 | 常规 target/classes 真实调用通过。隔离的外部缓存模型可调用，篡改模块映射后拒绝执行。真实 IDE 缓存仅做只读识别 |
| A06 | Spring Boot 示例保留参数名，Spring 5 多模块通过 -g 的变量表定位，lookup()、lookup(Long)、greet(String)、greet(int) 各自匹配。使用两个同类型 long 参数，JSON 键逆序输入仍得到 10 − 1 = 9。三组隔离编译副本分别交换声明顺序、改参数名和删除两类名称元数据，JDK 11 均在调用前拒绝 |
| A07 | Vim 开启，⌘⌥⇧D 打开 greet(String)，切换到 Demo.java 后 ⌘⌥⇧S 恢复原方法及 Grace。⌘Enter、⌘⌥L、Esc 实按有效。避开已有调试、差异设置按键，未修改个人 Keymap |
| A08 | 同一窗口调用两次返回 Hello, Ada 与 Hello, Grace，两个请求号各有一条控制台日志。刷新保留 Grace。错误 int 纠正后返回 Count 42。重复编号拒绝。客户端 3 秒退出，目标 8018 毫秒完成一次 void，遗留 0600 回执模拟过期后已回收 |
| A09 | DTO 及嵌套、List、Map、枚举、数组、日期时间、null、Long.MAX_VALUE 和 123456789123456789.678900 均验证。无效值定位至 filter.rows[0].*，格式化不经过 JS 数值转换 |
| A10 | 普通单例、JDK 接口代理及 CGLIB 均成功。连续三次观察切面计数 1、2、3。代理未暴露的方法拒绝。多个 Bean 提示 second、query，明确选 second 后返回 2 |
| A11 | fail 返回 IllegalStateException 与堆栈。cycle 标明循环，large 含截断标记，password 被替换为星号。展示失败与业务异常分开处理 |
| A12 | 语义授权缺失、无语言服务、项目切换和失效票据由 SDK 模拟检查，包含先成功识别方法再撤销语义权限，确认没有启动 Java。真实宿主授权路径只在示例使用。未更改业务项目的信任设置 |
| A13 | 实机恢复上次参数。默认仅会话，主动持久化、反转义敏感键拒绝、逐组删除、重载和跨项目清空隔离由 Rust 测试验证。实机保存示例参数组并打开持久化后，确认清空示例历史，选择器恢复类型模板且持久化关闭 |
| A14 | 0.1.0 升级 0.2.0 后，逐文件核对 ZIP、stage 和安装目录的 8 个文件。开关从 1 到 0 再回 1，卸载提示 Uninstalled AnyDoor，重装提示 Installed AnyDoor 0.2.0。实机从 0.2.0 回退到 0.1.0，再升级到 0.2.0。确认 6 项授权、插件专用 Zulu 21 和全部安装文件。未重启整个 IDE，以免中断已有 Debug |

### 最终安装复测

在 spring-demo 的 GreetingService.greet(String) 按 ⌘⌥⇧D 自动选中新增的 JDK 21.0.8 示例。输入 `[{"name":"Ada"},{"name":"Grace"}]`，点击串行批量后看到“将串行调用 2 次，异常即停”，再次确认后结果树展示两行，搜索 Grace 后仅显示第二行。目标控制台恰有两个不同的请求编号，耗时分别为 594 ms 和 8 ms。检查完成后已停止自建进程。未修改全局 Java，也未对业务进程发起调用。

### A14 重启后的核对步骤

已在当前运行实例执行 `python scripts/check-restart.py --before`，基线保存在忽略的 .work/restart.json。未重启时直接检查会明确失败，防止把重新打开项目当作重启。只有准备重新采集基线时才再次使用 --before。

1. 等业务调试会话结束，并在合适时间正常退出再打开 OpenIDEA。不要强制退出。
2. 在仓库根目录运行 `python scripts/check-restart.py`。核对进程已更换、安装包摘要、文件内容、权限、快捷键声明、Java 路径及摘要。脚本只读宿主状态，不操作 IDE。
3. 启动 spring-demo，在 greet(String) 实按 ⌘⌥⇧D，输入 `{"name":"Restart"}` 后按 ⌘Enter。确认面板与控制台收到同一请求编号且只出现一次 Hello, Restart。切到 Demo.java，按 ⌘⌥⇧S 复核重开。只有静态和动态两部分都通过，才记录完整重启验收通过。

## 扩展边界及风险评审

- 原版 bba5b6e 的 AnyDoorRunDto 和 VmTool 继续使用。Core 中需要上游 Spring 依赖、代理调用及 JSON 转换的路径未直接引入。目标端以独立类加载器隔离 ASM、Gson 和 VmTool，复用声明顺序与 Bean 优先设计。无任意类型名反序列化、HTTP 服务或脚本执行入口。
- 参数组支持选择、手动导入导出、复制分享、补齐顶层参数及定位源码。分享由用户在本机显式复制，不自动上传。支持按字段展开和检索结果，复制原始 JSON。用户需自行判断业务字段是否可以共享，关键词脱敏不能替代人工审核。
- 串行批量需二次确认，最多 5 项，异常停止。私有方法会绕过代理契约，非 Spring 对象无法确认生命周期，异步及并发存在上下文丢失和重复副作用风险。本版未开放这四种模式。泛型继承、通配符、复杂构造器和非标准源码目录尚未覆盖。
- 打开与提交都会检查语言服务、文件状态、项目及进程。运行中的热替换无法只靠时间戳识别。请求 ID 去重作用于当前 Agent 实例。超时关闭窗口不撤销业务调用。请核对控制台编号，不因展示失败再次发起调用。
