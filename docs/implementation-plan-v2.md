# OpenIDEA AnyDoor 使用现状与完整改进方案

> 公开版已将业务项目标识、示例类名、业务端口与相关进程号替换为示意值。

更新于 2026-12-17 · 文档第 2 版 · [项目仓库](https://github.com/x1aolone/openidea-anydoor)

**已批准实施。** 本文保留评审时的 0.1.0 基线及原验收要求。当前版本的快捷键、安装与示例见 [README](../README.md)，交付进度与未通过项见 [V2 验收记录](verification-v2.md)。下文的版本和计划均按评审时点理解。

| 你想做什么 | 从哪里开始 |
|---|---|
| 安装插件或试跑示例 | [1. 当前版本](#current) |
| 了解 账户服务 明明启动却没有下拉选项的原因 | [2. 账户服务 实测诊断](#account) |
| 对照原版能力，决定先补什么 | [3. 功能差距](#gaps) |
| 评审日常操作和快捷键 | [4. 交互设计](#experience) |
| 开发或排查兼容性 | [5. 技术设计](#design) · [6. 请求与结果](#protocol) |
| 排期、验收和交付 | [7. 实施顺序](#work) · [8. 验收矩阵](#acceptance) · [9. 发布与回退](#release) |

<a id="current"></a>
## 1. 当前版本怎么用

### 1.1 已验证范围

本机 macOS Apple Silicon、OpenIDEA 0.1.58、Zulu JDK 17 和 21、Spring Boot 3.5.4 示例。0.1.60 只做过官方 CLI 包校验。已验证插件停用再启用，尚未重启整个 IDE。当前使用不要求先重启 IDE。

- 入口为 Java 编辑器右键 **Run AnyDoor**。尚无默认快捷键。当前命令需要受信任项目、已保存的 Java 文件和可用的 Java 语言服务。
- 支持顶层类中的公开实例方法、一个已初始化且无代理的 Spring 单例。支持无参、基本类型、包装类型和 String。带参方法要求运行时保留参数名。
- 手动选择本地 JVM，同步调用一次。结果见目标应用控制台。复杂对象只显示类名。参数不保存，提交后再次运行需要重新打开窗口。
- 整个请求包含源码，当前上限 1 MiB。插件会校验项目路径、进程身份、文件时间和方法签名。校验不能证明热替换后的字节码与源码完全一致。

完整构建摘要、安装记录与原始验收结论见[验收记录](verification.md)。初始设计保留在[首版方案](implementation-plan.md)，后续开发范围以本文为准。

### 1.2 最短可复现路径

1. 在仓库根目录用下面的命令校验本地包。没有安装包时先按第 9 节构建。
2. 进入 Settings → Plugins → Manage Plugins → Install Plugin from Package File，选择 `dist/x1aolone.anydoor-0.1.0.oiplugin`。也可选择同一构建的 `dist/stage/plugin.toml`，保留同级 dist 和 web 目录。该试用包未签名。
3. 核对编辑器读取、项目读取、代码语义、运行 Java 四项权限。在 Installed → AnyDoor → Permissions → process:java 指定完整 JDK 的 bin/java。若 jenv 转发脚本失败，直接选择真实文件。
4. 启动示例后，在 OpenIDEA 中单独打开 `examples/spring-demo`。选中 [GreetingService.java](../examples/spring-demo/src/main/java/demo/GreetingService.java) 的 `greet(String name)`，右键运行，按启动日志中的 PID 选择 JVM。

~~~sh
(cd dist && shasum -a 256 -c x1aolone.anydoor-0.1.0.oiplugin.sha256)
echo "$(/usr/libexec/java_home -v 21)/bin/java"
bash scripts/demo.sh 17
~~~

| 方法 | 可复制的参数 | 目标应用控制台应包含 |
|---|---|---|
| `greet(String name)` | `{"name":"Ada"}` | `Hello, Ada` |
| `greet(int count)` | `{"count":42}` | `Count 42` |
| `ping()` | `{}` | `pong` |
| `fail()` | `{}` | `IllegalStateException` |

**“已提交”只证明加载请求返回。** 对照所选进程中的 `[AnyDoor]` 输出判断方法是否运行。实测 Bridge 在第 3 秒退出，等待 8 秒的示例方法仍正常完成。超时、关闭窗口或断连后不要直接重复提交。用 Ctrl+C 停止示例应用。

<a id="account"></a>
## 2. 账户服务 实测诊断

### 2.1 为什么 Debug 已启动，下拉框还是空的

现场通过本机进程和编译产物只读核对。截图时的 PID 为 12345，仅作为当时的证据。重启后 PID 会变化，不应写死。未调用真实的用户查询接口。

| 位置 | 现场事实 | 对 0.1.0 的影响 |
|---|---|---|
| 运行进程 | JVM 枚举能找到 `com.example.account.AccountApplication`，存在 JDWP 调试参数，工作目录为 account-service | 确认进程已经在运行 |
| 启动命令 | OpenIDEA 将 classpath 写到 `@java-analyzer-cp-*.args` | 命令行里没有可直接读取的 `-cp` 路径列表 |
| 启动类 | 源码位于 `account-api-launcher/src/main/java/com/example/account/AccountApplication.java` | [Bridge.targets](../java/bridge/Bridge.java) 只在根目录 src/main/java 查找，候选被过滤。这是空列表的直接原因 |
| 实际类目录 | OpenIDEA 缓存的 `…/build/java-build/_root/out/com.example.account-api-launcher/classes` | 即使让候选显示，Bridge 和 Agent 仍会拒绝项目根目录之外的编译产物 |
| 目标 JVM | JDK 11.0.2，x86_64；插件 Agent 为 Java 17 字节码，主版本 61 | JDK 11 无法加载当前 Agent。插件使用的 JDK 21 不会改变目标 JVM 的版本 |
| 目标方法 | `UserClient.getUser(Long userId)` 与 `getUser()` 并存 | 必须按参数类型识别重载，历史参数也要分别保存 |
| 参数信息 | 该方法字节码中的局部变量表可见 userId，未见 MethodParameters | 当前依赖反射参数名的调用路径可能拒绝执行 |
| 返回值 | 有参方法返回 `UserResponse` | 即使调用成功，现版也只打印对象类型 |

因此，反复重开面板或重启 IDE 无法解决当前的路径匹配问题。即使手动补上 PID，后面还有编译目录、字节码和参数名校验。修复应覆盖从发现进程到查看结果的全过程。

### 2.2 之前的验收为什么没发现

首版示例采用单模块结构、显式绝对 classpath、JDK 17/21、开启 `-parameters`、普通单例和简单返回值。上述条件同时绕开了真实 Debug 场景的多个差异。后续保留示例作基础检查，同时加入 OpenIDEA 实际 Run / Debug、多模块、JDK 11 和缓存输出目录。

<a id="gaps"></a>
## 3. 对照原版，缺少哪些能力

基线为 [AnyDoor bba5b6e](https://github.com/lgp547/any-door/tree/bba5b6e)。原版功能依据插件清单、源码和说明核对，实际按键还会受用户键位方案影响。

| 开发动作 | 原版依据或预期 | 当前缺口 | 优先级 |
|---|---|---|---|
| 在当前方法打开面板 | 原版注册快捷键和右键菜单 | 只有右键及命令入口 | P0 |
| 切到别处后重开上次调用 | 原版按项目记住上一次方法 | 必须找回原文件与方法 | P0 |
| 启动后自动找到应用 | 原版监听 Application 和 Spring Boot 启动并尝试填入 PID | 手动选择，无法刷新，匹配过窄 | P0 |
| 恢复上次参数 | 原版读取参数缓存 | 每次重建初始值 | P0 |
| 同一窗口改参再运行 | 高频调试需求 | 成功或输入错误回执都会锁定面板 | P0 |
| 日常 Java 类型 | 原版支持 JSON 对象、时间等类型转换 | 缺少 DTO、集合、Map、泛型、日期时间 | P0 |
| Spring 代理及结果 | 原版优先取 Spring Bean 并输出结果 | 排除代理，复杂返回值只显示类型 | P0 |
| 参数编辑 | 原版支持 JSON 键补全、导航、批量和参数共享 | 仅有文本框及基础格式化 | P1 |
| 其他执行方式 | 原版支持私有方法、非 Spring 对象、异步、批量和并发 | 首版只支持公开方法、单例、同步单次 | P1，按风险分项评审 |
| 非日常能力 | 上游包含 HTTP、表达式和预执行扩展 | 暂不引入，避免在应用中开放接口或动态执行脚本 | 暂缓 |
| 调试体验增强 | 新增需求 | 结果树、异常堆栈、耗时、搜索和团队参数管理 | P2 |

优先级含义为 P0 必须覆盖日常调用，P1 补齐高频扩展操作，P2 增强结果查看和协作。下面的设计尚未实现。

<a id="experience"></a>
## 4. 目标操作流程

### 4.1 让重复调试只需要两次按键

- **首次调用**。光标停在方法声明或方法体内，按打开快捷键。自动定位方法，只有一个可信候选时自动选择，生成可编辑参数。核对后按执行快捷键。
- **再次调用**。打开同一方法时恢复上次参数及仍有效的目标。允许在窗口内修改并再次提交。编辑器切换到其他文件后，可直接重开本项目上次的方法。
- **应用重启**。根据项目、模块、启动配置和主类重新匹配。旧进程已失效时明确展示新 PID 和启动时间，由用户确认运行。
- **无候选或多个候选**。保留参数，支持刷新。多个同名实例不得无提示切换。识别失败时显示原因、实际检查项和可采取的操作。

### 4.2 macOS 快捷键提案

| 动作 | 建议按键 | 行为 |
|---|---|---|
| 打开当前方法 | ⌘⇧D | 打开面板并聚焦参数区 |
| 重开上次调用 | ⌘⌥⇧S | 重新定位并展示方法和参数，不直接执行 |
| 执行一次 | ⌘Enter | 仅在有效面板内启用，普通 Enter 保持换行 |
| 格式化 | ⌘⌥L | 只处理面板中的 JSON，保留长整数及小数原文精度 |
| 关闭 | Esc | 关闭面板，已发起的调用继续由应用处理 |

[原版 plugin.xml](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/resources/META-INF/plugin.xml) 注册的是 Ctrl+Shift+D 和 Alt+Ctrl+Shift+S。[OpenIDEA 0.1.58 的 IntelliJ macOS 映射](https://github.com/l0ng-ai/openidea/blob/v0.1.58/src/platform/keymaps/intellij-macos.ts) 已将 Ctrl+Shift+D 分配给上下文调试，⌘⇧D 也用于差异设置。需验证实际作用域、Vim 模式和用户自定义键位。冲突时保留宿主按键，展示可重新绑定的命令和菜单入口。以实机按键能打开正确面板为验收条件。

### 4.3 窗口示意

~~~text
AnyDoor                                      设置   关闭
项目    account-service / account-api-launcher
应用    AccountApplication · Debug · JDK 11 · PID …   ▾  刷新
方法    UserClient.getUser(java.lang.Long userId)
参数    上次使用 ▾                           格式化
┌────────────────────────────────────────────────────┐
│ {                                                  │
│   "userId": 123                                    │
│ }                                                  │
└────────────────────────────────────────────────────┘
状态    已匹配一个本地实例，执行前将再次核对目标
                               取消       运行 ⌘Enter
~~~

示意值仅说明布局，不用于请求真实业务接口。没有历史时使用类型模板，原始 Long 不应悄悄默认为可提交的 0。列表和回执区应支持键盘操作。

<a id="design"></a>
## 5. 技术设计

### 5.1 组件和职责

~~~mermaid
flowchart LR
    A[编辑器命令与快捷键] --> B[Rust WASM 插件]
    B <--> C[Webview 参数面板]
    B --> D[Java Bridge]
    D --> E[项目与进程匹配]
    E --> F[目标 JVM 内的 Agent]
    F --> G[Spring Bean 与方法执行]
    G --> H[目标应用控制台]
    G -.单次回执.-> D
~~~

| 组件 | 主要位置 | 计划变化 |
|---|---|---|
| 宿主集成 | [plugin.toml](../plugin.toml)、[src/lib.rs](../src/lib.rs) | 两个命令、快捷键、项目隔离、权限复核、窗口状态 |
| 参数面板 | [web](../web) | 刷新、缓存、可重复编辑、提交锁、回执、快捷键 |
| 进程和源码 | [java/bridge](../java/bridge) | 多模块、类目录归属、目标版本、方法标识、拒绝原因 |
| JVM 执行 | [java/agent](../java/agent)、[java/common](../java/common) | Java 11 兼容、代理、类型转换与受限序列化 |
| 上游复用 | [java/upstream](../java/upstream)、[NOTICE](../NOTICE) | 当前仅复用 DTO、VmTool 和部分设计。对上游 Core 的类型转换和调用逻辑逐项验证后复用，记录版本与补丁 |
| 构建与示例 | [scripts](../scripts)、[examples](../examples) | 分离编译目标，增加本地多模块及不同版本示例，核对产物内容 |

### 5.2 JVM 识别与二次校验

1. 优先验证目标宿主版本能否向插件暴露 Run / Debug 配置、模块及 PID。原版的 IntelliJ ExecutionListener 无法直接移植。若无法取得事件，打开面板和刷新时重新枚举本机同用户 JVM。
2. 识别显式 classpath 和 JDK 参数文件。按 Java 参数文件语法处理引号、空格、换行及相对路径，限制大小和读取范围。只提取匹配所需字段，不展示或缓存完整命令行、环境变量、JVM 参数。
3. 从项目模型、Maven 模块及源码根识别启动类。优先使用 IDE 可核实的编译输出信息。对外部缓存目录核对项目、模块、主类和目标类的对应关系。不得硬编码某台机器的缓存哈希或直接信任整个缓存目录。
4. 进程列表、提交前校验和 Agent 内的类来源校验使用同一套项目归属规则。只有证据一致且候选唯一时自动选择。PID、启动时间、主类、工作目录任一变更时终止本次提交并要求重新选择。
5. 对无法确认来源、禁用 Attach、版本不兼容、语言服务未就绪等情况分别提示。枚举不到 JVM 时只说明可观测的原因，不猜测 JVM 参数。不得退回到列表首项或在后台重试。

### 5.3 Java 版本与源码解析

- Bridge 使用独立 JDK 17 或 21。Agent 及目标 JVM 内全部依赖以 Java 11 兼容为下限，检查 class 文件主版本不超过 55。需要改写目标侧使用的高版本 API 和语法，单改编译参数不够。
- 在 arm64 开发机上分别验证 x86_64 JDK 11 与 arm64 JDK 17、21。核对原生库能否被目标进程实际加载。出现架构不匹配时提示用户，不绕过系统或 JVM 限制。
- 由语言服务定位方法，JDK 语法树提取参数名、顺序和类型，再用已加载方法签名复核。参数按源码顺序绑定，反射参数名、字节码局部变量表作为交叉证据。缺少 `-parameters` 时，只在签名和顺序能可靠确认时继续。
- 保留受信任项目限制。打开和提交时都重新校验。源码未保存、字节码版本存疑、方法歧义时阻止执行，并提供具体提示。解释热加载可能导致时间戳失真。

### 5.4 参数、代理和结果

- 先支持普通 DTO、嵌套 DTO、数组、List、Map、枚举、BigDecimal、LocalDate 和 LocalDateTime，再扩展泛型继承与复杂组合。区分缺失字段、空对象、空字符串和 null。错误定位到字段路径。
- 类型由目标方法声明决定。禁止按输入中的类名动态选择任意类型。复杂对象限制深度、体积、递归引用与序列化范围，避免展开连接、文件流、懒加载对象或凭据。
- 在活动 Spring 上下文中按 Bean 名称和类型解析。唯一候选优先，冲突时展示可验证的 Bean 名称。JDK 动态代理走可调用接口方法，CGLIB 保留代理调用。不可通过代理调用时明确拒绝，避免绕过事务或切面。
- 默认在目标控制台输出带请求编号的 JSON 或异常摘要。敏感字段脱敏，超限标注截断。结果转换失败与方法本身失败分别报告，禁止为了重新显示结果而重调方法。

### 5.5 历史与重复执行

历史键由项目规范路径、模块、完整类名、方法名和有序参数类型组成。不同重载及项目隔离。默认在当前会话内复用，持久化历史应允许开关、逐条删除及清空，字段敏感时不自动持久化。方法签名变化后旧记录仅供检查，不自动提交。

保存最近一次方法定位信息，不保存可直接复用的进程句柄。重新打开时复核方法和新进程。若上次调用状态未知，醒目提示可能已执行，需核实后由用户明确发起新请求。

<a id="protocol"></a>
## 6. 请求、结果和失败处理

以下为拟议消息格式，不能直接作为现版接口调用。Webview 只能选择由宿主生成的候选和输入参数，不能指定任意 JAR、命令或类路径。

~~~json
{
  "op": "run",
  "requestId": "demo-001",
  "targetRef": "candidate-1",
  "methodRef": "method-1",
  "content": "{\"name\":\"Ada\"}"
}
~~~

| 字段 | 来源与含义 |
|---|---|
| requestId | 宿主签发的单次编号，重复消息不得触发二次调用 |
| targetRef | 本次面板中的候选引用，刷新后失效 |
| methodRef | 经源码和运行时校验的方法引用 |
| content | 保留用户输入精度的 JSON 文本，Bridge 负责校验 |

~~~json
{
  "requestId": "demo-001",
  "state": "SUCCEEDED",
  "durationMs": 18,
  "result": "Hello, Ada",
  "truncated": false
}
~~~

| 状态 | 界面行为 |
|---|---|
| 未提交或参数校验失败 | 保留输入，允许改正后执行 |
| 执行中 | 锁定本次目标及运行按钮，忽略双击和重复快捷键 |
| 已提交但没有业务回执 | 引导核对控制台，不能显示业务成功 |
| 成功、正常返回 null、void | 分别显示；完成后允许编辑并手动再运行 |
| 业务异常 | 展示脱敏异常类型和说明，保留参数 |
| 超时、取消或连接断开 | 标记结果未知，禁止自动重发，保留请求编号 |

P0 先实现最小完成回执，使窗口可以正确恢复编辑。P2 再扩展完整结果树和搜索。回执可采用受限的单次文件，核对请求编号、所有者和路径，限制大小及生命周期。正常返回和失败均清理，启动时只清理可确认属于本插件的过期文件。

<a id="work"></a>
## 7. 实施顺序与交付边界

本轮仅更新文档。以下为建议拆分，尚未批准编码。粗估涉及 15～25 个源码、配置、示例和说明文件，按模块分批验证。正式开始前以实际调用点、上游依赖和宿主 API 复核数量。

| 批次 | 交付内容 | 通过条件 |
|---|---|---|
| P0.1 进程与版本 | Run / Debug、参数文件、模块与缓存映射、JDK 11、架构识别、刷新及诊断 | 账户服务 可正确列出目标，JDK 11 示例能执行，错误项目和旧 PID 不能执行 |
| P0.2 日常操作 | 快捷键、重开上次调用、自动选择、参数复用、回执与窗口再执行 | 同一方法第二次调用无需重新选 PID 或重填参数；每次明确提交只执行一次 |
| P0.3 业务类型 | 参数名回退、复杂参数、代理、控制台 JSON 和异常 | 对应示例验证参数值、代理行为、重载和结果内容 |
| P0.4 交付 | 安装包、摘要、安装和回退说明、兼容矩阵、手工验收记录 | 下节 P0 项目逐项有可复核证据，未通过项明示 |
| P1 | 多组参数、导入导出、补全、跳转、设置，按风险评审私有方法、非 Spring、异步、批量和并发 | 单次调用保持默认，批量有上限及执行前数量提示 |
| P2 | 结果树、搜索、复制、耗时、堆栈、团队参数共享 | 用户控制数据留存与共享，敏感数据不自动上传 |

优先验证宿主进程信息、外部编译目录归属和代理调用三个不确定点。验证完成后再给出工期，首版早期人天估算不适用于本次扩展。

<a id="acceptance"></a>
## 8. 下一版验收矩阵

以下均为待验证项。真实 账户服务 和订单项目只做经授权的只读识别，不向业务 JVM 加载 Agent，不执行用户查询、订单投放或其他业务方法。执行类用例使用无真实外部依赖的本地示例。新增自动化单测前单独确认。

| 编号 | 场景 | 必须观察到的结果 |
|---|---|---|
| A01 | 账户服务 多模块 Debug，主类在 launcher 子模块，使用 @args | 可见正确主类、模块、JDK 及当前 PID，唯一匹配自动选中 |
| A02 | 订单系统 Run / Debug 与 账户服务 同时存在 | 两个项目各自只显示能证明归属的实例 |
| A03 | 两个同名实例、旧进程退出或重启 | 不切换到错误实例，旧选择失效，刷新不丢参数 |
| A04 | JDK 11 x86_64、17/21 arm64 示例 | 三种目标均能执行，禁用动态加载时均有明确拒绝 |
| A05 | OpenIDEA 缓存编译与常规 Maven 输出 | 正确映射均可调用，伪造或其他项目的同名类被拒绝 |
| A06 | 有无 -parameters，方法重载、参数改名和顺序变化 | 正确绑定或明确拒绝，不能静默错位 |
| A07 | 当前方法快捷键、跨文件重开、Vim、冲突键位 | 可调用或可重新绑定，旧 IDE 功能仍可使用 |
| A08 | 重复调用、纠正输入、连续点击、超时 | 参数保留，每个编号最多一次调用，未知结果不重试 |
| A09 | DTO、List、Map、时间、枚举、长整数、小数、null | 参数值与类型正确，格式化不丢精度，错误能定位到字段 |
| A10 | 普通单例、JDK 代理、CGLIB、多个 Bean | 调用正确实例，切面计数恰好一次，歧义时不执行 |
| A11 | 返回对象、异常、循环引用、超大结果 | 控制台可读、有脱敏及截断标记，区分方法失败与展示失败 |
| A12 | 不可信项目、撤销权限、项目切换、无语言服务 | 打开和提交阶段分别拒绝不安全操作，不启动错误目标 |
| A13 | 清空历史、敏感字段、跨项目、签名变化 | 无串用、无明文敏感历史、无项目源码目录污染 |
| A14 | 安装、更新、禁用、启用、重启、卸载、回退 | 核对安装文件、权限、快捷键和摘要。完整重启 IDE安排在不影响现有业务会话的时间 |

<a id="release"></a>
## 9. 构建、发布与回退

在仓库根目录执行。首次构建需要完整 JDK 17、Rust、Git、curl 和官方 CLI 或 Docker。独立 Rust 工具链准备方式见 [README](../README.md)。

~~~sh
bash scripts/build.sh
(cd dist && shasum -a 256 -c x1aolone.anydoor-0.1.0.oiplugin.sha256)
~~~

以上命令对应当前 0.1.0。下一版同时更新插件清单、Cargo 版本、构建脚本和产物名。保留上一个已验证包和摘要，避免用同一公开版本号覆盖产物。回退时停用并卸载插件，安装已核实的旧包。Agent 已进入目标 JVM 时，应重启相应开发应用以清除残留类和原生库。

公开发布另行确认。普通 CI 只构建检查，不读取签名密钥。发布时核实上游许可、依赖及 NOTICE，生成签名包和摘要，再按[社区注册规则](https://github.com/l0ng-ai/openidea-plugins)提交发布者和插件条目。未签名试用包不作为已上架版本宣传。

### 参考源码

- [原版使用说明与能力](https://github.com/lgp547/any-door/blob/bba5b6e/README.md)
- [原版启动进程监听](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/java/io/github/lgp547/anydoorplugin/listener/ExecutionListenerImpl.java)
- [原版重开上次方法](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/java/io/github/lgp547/anydoorplugin/action/AnyDoorAgainOpenAction.java)
- [原版参数窗口与调用协议](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/java/io/github/lgp547/anydoorplugin/action/AnyDoorPerformed.java)
- [OpenIDEA 0.1.58 插件 API 与权限](https://github.com/l0ng-ai/openidea/blob/v0.1.58/plugins/README.md)
