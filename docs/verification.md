# 0.1.0 本地试用验收记录

2026-12-17 在 macOS arm64 上使用 [spring-demo](../examples/spring-demo) 完成验证。所有目标进程均由本次任务启动，无外部业务依赖。安装及复现步骤见 [README](../README.md)。

| 项目 | 实际证据 |
|---|---|
| 安装包 | `x1aolone.anydoor-0.1.0.oiplugin`，403334 字节，本地未签名包 |
| SHA-256 | `801de23298430b35b8405e49f91e1d698731074e6f4eae8a844decc3e9fce02b` |
| 宿主 | OpenIDEA 0.1.58，使用插件 API 1.21，实际菜单条件为 `editorLangId == java` |
| 打包工具 | 0.1.58 官方 CLI 检查目录、打包、检查包均返回 ok。0.1.60 官方 CLI 检查同一份包也返回 ok，未据此声明 0.1.60 桌面版兼容 |
| 构建 | Rust 1.100.1，wasm32-wasip2，固定 SDK 提交 df1af844087375e459b6cfb366c10e3e76ee990c。IDEA 内置 Maven 编译 Spring Boot 3.5.4 示例，BUILD SUCCESS，退出码 0 |
| 构建复核 | 再次从源码编译、打包，两个包逐字节相同。Rust 格式及编译检查、JavaScript 语法、Shell 语法和 Markdown 本地链接检查均通过 |
| 运行隔离 | 将示例独立复制，使用清空后的环境，PATH 仅有 /usr/bin 和 /bin。直接从已安装私有目录运行 Bridge，未引用插件源码、Rust 或构建目录。独立 JVM 返回 Hello, clean |
| 安装验证 | 从包文件安装、同版本替换探针、撤销 Java 执行权限、卸载、从磁盘重装。撤销后宿主显示需要授权，卸载后私有资源目录消失 |
| 干净重装 | 清单、WASM、三个页面文件及 LICENSE、NOTICE 均与构建目录逐字节匹配。插件私有目录权限 0700，运行文件 0600。五个资源与构建输入逐个相同 |
| Java 选择 | 主机默认的 jenv shim 启动失败。为 AnyDoor 单独指定 Zulu JDK 21 的 bin/java 后，Bridge 成功运行。未更改系统默认 JDK |

## 最终安装与回退

在 0.1.58 的插件包选择器中，直接选择已校验目录的 `dist/stage/plugin.toml` 完成修订版安装。宿主提示 Installed AnyDoor 0.1.0，JDK 21 授权保留。用 ZIP 读取安装包，按相对路径逐项对比安装目录，7 个文件全部相同。再次构建后安装包摘要保持一致。通过 Installed 中的开关停用插件，确认勾选值从 1 变为 0，重新开启变回 1，重新打开面板后 ping 调用通过。

`dist/rollback` 保留此前同版本的试用包和独立摘要，仅供本地回归定位。该副本缺少新版的两次信任复核，应优先使用 dist 根目录的修订包，避免分发或误选旧包。

## 从 IDE 右键到应用控制台

先前的故障验证使用四个实例，最终修订版重新启动两个普通实例。每次手动从进程列表选择指定的主类、PID、启动时间，未选择时运行按钮禁用。编辑器菜单显示 Run AnyDoor，面板显示 JDK 与语言服务的交叉确认。提交中的按钮变为禁用，收到“已提交”后保持禁用。下表前三行来自修订版实机界面调用，最后一行通过已安装的 Bridge 直接复核。

| 目标 JVM | 输入 | 所选实例控制台 |
|---|---|---|
| Zulu 17.0.3 | `greet(String name)`，`{"name":"Ada"}` | `[AnyDoor] demo.GreetingService.greet return: Hello, Ada` |
| Zulu 21.0.8 | `greet(int count)`，提交 `{"count":42}` | `[AnyDoor] demo.GreetingService.greet return: Count 42` |
| Zulu 21.0.8 | `ping()`，`{}` | `[AnyDoor] demo.GreetingService.ping return: pong` |
| Zulu 17.0.3 | `fail()`，`{}` | `[AnyDoor] demo.GreetingService.fail exception: java.lang.IllegalStateException` |

每次问候只在正确进程出现一次。JDK 21 输出动态加载警告，指向插件私有目录内的 agent.jar。两个 JVM 调用后都能继续服务。没有抑制警告或自动修改启动参数。实际读取回执后未发现遗留请求文件。

## 故障场景和边界

| 手工验证场景 | 观察结果 |
|---|---|
| 同名应用切换，目标进程在选择后退出 | 旧 PID 与启动时间无法再次匹配，拒绝执行 |
| 以 duplicate 配置启动两个 GreetingService 单例 | 目标控制台显示无法确认唯一 Spring 单例，未执行方法。Bridge 仍只报告已提交 |
| JDK 17、21 禁用动态 Agent 加载 | Bridge 提示 JVM 拒绝加载，目标无业务方法输出 |
| JDK 17 禁用 Attach | 进程不出现在可选择列表 |
| 光标位于包声明或类声明，磁盘与编辑器源码不一致 | 分别拒绝定位及提交 |
| 错误 JSON 值类型、重复键、基本类型 null、嵌套对象 | 均在执行前拒绝 |
| 未开启 -parameters | 有参调用在目标 JVM 中被拒绝，无参 ping 正常 |
| 安装路径和项目路径均含中文和空格 | 1200 组包含中文、双引号和反斜杠的字符串完整返回 |
| 缺失 Agent JAR | 独立 Bridge 明确提示缺少 Agent，不发起加载 |
| 缺少 macOS 原生库 | 在独立副本仅放置四个 JAR，未放置 dylib。控制台报告 UnsatisfiedLinkError，未执行 ping |
| 引用类型空值 | String 参数显式传入 null，控制台返回 Hello, null |
| 超时后的结果 | 独立示例的 slow 方法等待 8 秒。手动在 3 秒时终止 Bridge，应用侧仍然记录一次开始、一次完成。此项验证的是 Bridge 断开后的实际执行，未用它推断 IDE 自身的超时时间 |

## 实现取舍

1. 保留 AnyDoor 2.3.2 的 DTO、动态 Attach 入口设计和 VmTool 原生库。上游 Core 支持表达式、批量及扩展执行，上游实例查找也可能回退到第一个对象。为首版限定单次、标量、唯一 Spring 单例，使用专用 Agent 重新实现严格校验和调用，并通过 JDK Properties 文件传入标量。没有将完整上游插件或 Core 引入应用。
2. Webview 不提交类名、方法名或任意路径。JDK 解析已保存源码生成签名，语言服务提供交叉检查。打开面板和提交两个阶段都要求 [0.1.58 的文档符号查询](https://github.com/l0ng-ai/openidea/blob/v0.1.58/crates/ide-host/src/plugins/api.rs) 成功。该接口在 open_semantic_doc 中检查项目可信状态。权限被拒、语言服务未就绪、当前行没有匹配方法时均不启动 Bridge。最终由目标 JVM 再次按完整签名核对。仅按来源目录、时间戳和签名判断版本，无法证明字节码与源码完全一致。
3. 使用宿主私有目录释放并校验资源，业务工程无运行文件。正常调用时请求文件由 Agent 读取后删除，Bridge 最终再次清理。宿主强杀或系统崩溃仍可能遗留短期文件，禁止输入敏感数据。
4. 操作在本地可信项目中验证。首版未承诺复杂代理、远程应用、所有编译输出结构和所有 JDK。公开签名、市场发布、历史参数与结构化业务回执属于后续阶段。

## 验收范围

只对已列出的组合和场景作出结论。未在第二台电脑上安装。已验证插件独立停用、重载和进程重启，未重启整个 OpenIDEA，未关闭用户已打开的其他项目。不可信项目的检查依据为宿主 0.1.58 的 api.rs 第 3347、6148 行以及插件调用顺序，未对非可信第三方项目执行代码，原生库故障仅在隔离副本复现，未修改系统库。长耗时业务有触发宿主超时的可能，界面提示未知时必须核实应用侧结果。手工操作和编译检查不能替代完整的自动化回归测试。
