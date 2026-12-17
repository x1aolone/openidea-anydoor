# OpenIDEA AnyDoor 实施方案

> 这是首版开发前的设计记录。当前能力、账户服务 实测诊断及后续计划见[最新完整方案](implementation-plan-v2.md)。

本方案用于 [x1aolone/openidea-anydoor](https://github.com/x1aolone/openidea-anydoor) 的首版开发评审。当前仅完成源码和环境核对，尚未构建插件或验证 JVM 调用。文中的版本、目录、界面和工期均为建议。

## 1. 首版交付目标

开发者在 OpenIDEA 中打开本机已启动的 Spring Boot 项目，在一个 Java 方法内右键选择 **Run AnyDoor**，核对目标进程和方法签名，编辑 JSON 参数并单击运行。方法只执行一次，结果可在目标应用控制台核对。业务项目无需新增 Maven 依赖、启动参数或 HTTP 接口。若 JVM 禁止动态加载，则明确报告限制并停止。

首个安装包拟命名为 `x1aolone.anydoor-0.1.0.oiplugin`。先在 macOS Apple Silicon、OpenIDEA 0.1.58、JDK 17 上跑通，再验证 JDK 21 和 OpenIDEA 0.1.60。发布时只声明已通过的组合。

| 版本 | 交付范围 |
|---|---|
| 0.1.0 本地试用 | 可信本地项目、手动选择 JVM、普通 Spring 单例的公开实例方法、无参及简单参数、单次同步调用、控制台结果 |
| 0.2.0 结果面板 | 结构化成功或异常回执、结果截断、复制、可选本地参数历史、复杂 DTO 模板 |
| 后续按验证结果扩展 | 多模块、泛型、更多代理类型、批量或并发、其他操作系统 |

首版不支持远程 JVM、容器、生产环境、私有方法、任意预执行脚本或热替换。重载只有在完整参数类型唯一匹配时才允许执行。

## 2. 技术选型与复用边界

采用 Rust/WASM 插件、Webview 参数面板和短生命周期的 Java Bridge。Bridge 是随插件分发的本地 Java 程序，负责调用 JDK Attach API。插件不启动常驻网络服务。

~~~mermaid
sequenceDiagram
    actor User as 开发者
    participant IDE as OpenIDEA 插件
    participant Bridge as Java Bridge
    participant JVM as 目标应用 JVM
    User->>IDE: 右键选择 Run AnyDoor
    IDE->>IDE: 根据光标和代码符号定位方法
    IDE->>Bridge: 查询可选本机进程
    Bridge-->>IDE: 返回进程摘要
    User->>IDE: 选定进程、确认签名并提交参数
    IDE->>Bridge: 通过标准输入传递请求
    Bridge->>Bridge: 复核进程身份和请求，组装上游协议
    Bridge->>JVM: 加载 AnyDoor Agent
    JVM->>JVM: 定位实例，执行方法，输出结果
    Bridge-->>IDE: 返回加载状态或错误
    IDE-->>User: 提示去目标控制台核对结果
~~~

| 上游组件 | 处理方式 |
|---|---|
| any-door-common | 复用 DTO、类加载和工具类，核对序列化兼容性 |
| any-door-attach | 复用 agentmain、方法查找和 VmTool。首版关闭预执行代码路径，检查原始参数日志 |
| any-door-core | 复用参数转换、反射和同步执行。核对异常处理、代理行为和类加载器释放 |
| any-door-plugin | 仅作为调用协议与交互参考，替换 IntelliJ PSI、Swing、进程监听及路径处理 |
| OpenIDEA | 使用公开 SDK 完成菜单、编辑器、语言服务、面板和进程调用。插件市场仓库只登记发布信息 |

上游使用动态加载入口 `agentmain`。OpenIDEA 的 `contributes.javaAgents` 用于随应用启动加载，不能直接替代现有调用流程。HTTP 入口需要业务应用启用相关组件，首版不采用。

### 上游版本与依赖

以本地核对过的 [AnyDoor bba5b6e](https://github.com/lgp547/any-door/tree/bba5b6e7ce058e2b0d4c7e14f4335d78b51b33ba) 为候选基线。先验证该提交可独立构建。建议按固定提交引入所需模块和父 POM，记录来源、修改清单与许可证。独立管理桥接代码，升级时逐项复核补丁。避免依赖开发者本地 Maven 缓存中的私有构件或绝对路径。

首版将 Bridge、Attach Agent、Core、Common、运行时依赖包分开管理。核查 Agent 清单、JNI 原生库、依赖包中重复类和服务描述文件。上游 macOS 动态库已确认包含 arm64 和 x86_64，仍需验证实际加载。发布前核对所有再分发依赖及原生库的许可、版权声明和 NOTICE。

## 3. 实施顺序与验收

### P0 先验证两个关键问题，预计 1～2 人天

**实验 A，安装后的插件能否启动 Java。** 本机已有 OpenIDEA 0.1.58、arm64 JDK 17 和 21，以及 IDEA 内置 Maven。当前终端未找到 cargo、rustup、openidea-plugin。实施时先准备 Rust、wasm32-wasip2 和对应发行版 CLI，固定 SDK 与构建工具版本。优先使用现有本地源码核对接口，避免将主分支 API 当成已安装版本的能力。

- 构建最小命令插件并带上一个仅回显版本与请求编号的 JAR。先执行插件检查，再从磁盘安装，重启后复测。
- 在可信项目中授权指定 Java 可执行文件，使用 `Project::run_process` 取得标准输入输出、退出码和超时行为。验证中文、空格路径及不同项目目录。
- 核实宿主如何取得包内 JAR 的可用路径。插件私有数据目录与安装目录不同。若无法直接定位，验证将内嵌资源按版本释放至私有目录并校验摘要。若两种方式均受限，先报告限制和独立安装 Bridge 的代价，再调整分发方式。

**实验 B，脱离 IntelliJ 执行一次真实调用。** 用自建无外部依赖的 Spring Boot 示例，先独立运行 Java Bridge。验证目标 JVM 已加载示例 Bean，Agent 能取到正确实例，参数和返回值符合预期，进程在调用后继续正常工作。用两个相同应用实例验证目标选择，再测一次禁用 Attach 的拒绝路径。

**通过条件** 为两个实验分别保存版本、复现步骤、脱敏输出及失败说明。任何一个实验失败，先解决对应问题，暂缓完整 UI 开发。若需要引入业务依赖、修改 IDE 或调整 JVM 策略，重新评审。

### P1 打通插件到 JVM 的调用，预计 2～3 人天

1. Bridge 提供进程列表和执行两个操作。只列本机当前用户的候选 Java 应用，排除 IDE、Bridge 自身和构建守护进程。不展示完整命令行。
2. 选择项显示 PID、主类、启动时间和可核实的项目线索。执行前重新比对 PID 与启动时间，无法确认或进程已重启时要求重新选择。
3. 插件用参数数组启动已授权的 Java，业务数据通过标准输入传输。Bridge 的标准输出只承载结构化回执，诊断信息写入标准错误并脱敏。
4. Bridge 从已校验的安装资源构造 JAR 路径，处理长参数和异常清理，最终释放 Attach 连接。Webview 不得提供可执行文件、JAR 路径或任意命令。
5. 先用固定示例签名从插件发起调用，再接入自动识别。执行中禁用重复提交。进程超时、取消或回执丢失后不自动重试。

**验收** 为两个实例中仅选中的实例打印一次预期结果。拒绝授权、目标退出、缺少 JAR、动态加载被禁等情况均有明确提示，且不会切换目标。

### P2 方法定位和参数面板，预计 2～3 人天

- 通过 `editor.context` 注册菜单，限定 Java 文件。读取当前文档和光标，调用 `lsp_document_symbols` 定位包含光标的方法。按需申请编辑器读取、代码语义和进程权限。
- 结合包名、外层类、import 和参数声明生成全限定签名。语言服务返回的符号可能不含完整类型。必要时在 Bridge 用 JavaParser 辅助解析，解析不唯一就展示候选或阻止执行。
- 初版只自动生成简单参数模板。校验参数名、数量、类型和 JSON，明确提示缺少参数名元数据等问题。示例应用开启 Java 编译参数 `-parameters`，另测缺失时的表现。
- 面板显示项目、进程、完整方法签名、JSON 编辑框、格式化、运行按钮和状态。若文件未保存或目标进程仍运行旧字节码，提示核对并重新构建。不可用源码推断已加载版本。
- 普通 Bean 优先。对 JDK 动态代理、CGLIB 和多实例场景单独验证。上游可能从 JVM 中选到首个实例，无法保证唯一性时先阻止调用，避免绕过事务或切面。

**验收** 为从方法声明和方法体内右键均可选择正确方法。光标位于类外、语言服务未就绪、签名有歧义及 JSON 非法时均不会误调用。

### P3 打包与试用，预计 1～2 人天

按 Java 构建、资源归集、Rust/WASM 构建、插件检查、打包、从磁盘安装的顺序执行。每个阶段记录版本和退出状态。验证在没有源码目录、未安装 Rust 的使用环境中能运行，用户只需满足已声明的 IDE 和 JDK 条件。

交付安装包、SHA-256、安装与卸载说明、兼容性矩阵、已知限制、可复现示例和验收记录。首版合计约 **6～10 人天**，假设 P0 通过。若需重做原生库适配或修改宿主 API，完成实验后重估。

### P4 结果回传与发布，预计另需 2～4 人天

引入唯一请求编号和受限的单次结果文件，区分正常返回、返回 null、异常、结果过大和无回执。由 Agent 写入完成状态，Bridge 核验请求编号并读取，插件展示结果。结果文件只允许当前用户访问，完成后清理。参数历史默认关闭，启用后按项目和签名隔离，提供清空入口。

实施前核对上游吞掉异常、打印原始参数及异步完成路径，避免把异常误判成正常空值。结果面板与市场上架可独立交付。

## 4. 调用协议与验收示例

示例目标为本地 Spring Bean 的 `demo.GreetingService.greet(String name)`。传入 `Ada`，预期返回 `Hello, Ada`。示例只拼接字符串，不访问数据库、消息队列或外部服务。

下方是 **Bridge 转换后的上游请求示意**。实际路径和项目位置由 Bridge 填充。上游 Attach 解析器对序列化格式敏感，发送前需输出紧凑 JSON，不能直接复制排版后的示意内容调用。

~~~json
{
  "className": "demo.GreetingService",
  "methodName": "greet",
  "parameterTypes": ["java.lang.String"],
  "content": "{\"name\":\"Ada\"}",
  "sync": true,
  "num": 1,
  "concurrent": false,
  "jarPaths": ["<Core JAR>", "<依赖聚合 JAR>", "<Common JAR>"],
  "projectBasePath": "<已核实的项目根目录>"
}
~~~

依据原插件的 [AnyDoorPerformed.getJsonDtoStr](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/java/io/github/lgp547/anydoorplugin/action/AnyDoorPerformed.java)，同步字段为 `sync`，参数内容是 JSON 字符串。外层与内层各序列化一次。长参数参考 [VmUtil](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-plugin/src/main/java/io/github/lgp547/anydoorplugin/util/VmUtil.java) 和 [AnyDoorAttach](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-attach/src/main/java/io/github/lgp547/anydoor/attach/AnyDoorAttach.java) 的文件传输约定，验证中文、引号、反斜杠与空格。只使用私有临时文件，禁止从项目目录加载未经核实的预执行代码。

| 观察到的信号 | 界面显示 | 后续处理 |
|---|---|---|
| 参数、权限或进程检查失败 | 未发起执行 | 修正后可重新提交 |
| 加载接口正常返回，缺少业务回执 | 已提交，请查看目标控制台 | 核对方法名、结果及异常 |
| 调用开始后超时、取消或进程断开 | 执行结果未知 | 先核对业务状态，避免重复执行 |
| 收到与请求匹配的完成回执 | 已完成或执行异常 | 展示脱敏结果，限 0.2.0 及以后 |

[上游 AnyDoorService](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-core/src/main/java/io/github/lgp547/anydoor/core/AnyDoorService.java) 会输出执行结果。[Agent 入口](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-attach/src/main/java/io/github/lgp547/anydoor/attach/AnyDoorAttach.java) 未将该返回值交还 Bridge。首版不能依据 Java 子进程退出码显示业务成功。

## 5. 建议仓库布局

~~~text
openidea-anydoor/
├── plugin.toml                 插件标识、命令和权限
├── Cargo.toml                  Rust 构建与 SDK 版本
├── src/                        编辑器上下文、面板消息、Bridge 调用
├── web/                        本地参数页面，无远程脚本
├── java/
│   ├── bridge/                 进程发现、协议转换和调用回执
│   └── upstream/               固定版本的 AnyDoor 模块及补丁说明
├── examples/spring-demo/       无外部副作用的验收应用
├── docs/                       方案、兼容矩阵和排障手册
├── .github/workflows/          构建检查与发布流程
├── LICENSE
└── README.md
~~~

构建目录和安装包不进入源码提交。预计涉及 7 个目录、约 20～30 个新增维护文件，另计上游源码。新仓库初始只有 LICENSE，无旧业务字段、路由、快照或数据库变更。原有三个参考仓库保持只读。

## 6. 发布前验收清单

- [ ] 首次安装、重启、升级、禁用和卸载均符合预期，业务项目工作树无额外变化。
- [ ] JDK 17、21 分别验证普通调用和动态加载受限场景，记录 IDE 版本、CPU 架构和实际警告。
- [ ] 无参、字符串、基本类型、同名重载、空值和用户异常分别验证，未支持的情形明确拒绝。
- [ ] 两个同名应用、目标重启、多个 Bean 实例、超时、连续点击均不误调或自动重试。
- [ ] 长 JSON、非 ASCII 字符、空格路径、缺少依赖、原生库加载失败可定位原因。
- [ ] 不可信项目与权限被拒时无法执行。检查临时文件、日志、面板和发布包中没有真实参数、凭据或签名私钥。
- [ ] 使用干净环境安装同一份产物，核对哈希和声明的兼容范围。保留上一可用包用于回退。

以上为手工验收计划。新增自动化单元测试前单独确认范围。所有功能验证仅使用自建本地示例，不连接真实业务应用。

## 7. 发布和维护流程

1. **本地试用**。按[对应版本插件手册](https://github.com/l0ng-ai/openidea/blob/v0.1.58/plugins/README.md)执行构建、检查和打包，通过 Settings → Plugins → Install Plugin from Disk 安装。试用无需 Fork 市场仓库。
2. **持续集成**。普通 PR 只构建和检查，不读取签名密钥。固定 Java、Rust 和 CLI 版本，检查最终包内容。发布标签与清单版本必须一致。
3. **签名发布**。先确认发布者前缀可用。使用 Ed25519 密钥签名，私钥存放在仓库外或受保护的发布环境。经授权发布 GitHub Release，附安装包、校验和、兼容性及更新说明。
4. **市场收录**。按[社区注册规则](https://github.com/l0ng-ai/openidea-plugins#publishing-a-plugin)提交发布者公钥和插件条目。拟使用 `publishers/x1aolone.toml` 与 `plugins/x1aolone.anydoor.toml`，填写仓库、版本、下载地址及 SHA-256。等 CI 和合并后，从市场重新安装验证。
5. **故障回退**。停止发布问题版本并提供上一已验证安装包。已加载 Agent 的 JVM 可能继续保留类和原生库，卸载插件后需重启相应示例应用。修复使用新版本号，避免覆盖已签名产物。

## 8. 下一步决策

建议先批准 P0 两个实验。评审材料应包括可安装的最小包、示例应用控制台结果、失败场景记录和修订后的工期。通过后再投入完整交互开发。公开发布、市场 PR 和签名密钥配置在发布阶段单独确认。

参考资料还包括 [OpenIDEA Rust SDK](https://github.com/l0ng-ai/openidea/tree/main/sdk/rust/openidea-plugin)、[官方插件示例](https://github.com/l0ng-ai/openidea/tree/main/plugins/official)、[AnyDoor 上游](https://github.com/lgp547/any-door)及 [VmTool 实例选择逻辑](https://github.com/lgp547/any-door/blob/bba5b6e/any-door-attach/src/main/java/io/github/lgp547/anydoor/attach/AnyDoorVmToolUtils.java)。
