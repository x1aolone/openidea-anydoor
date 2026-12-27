# <img src="web/icon.svg" width="44" alt=""> AnyDoor for OpenIDEA

从 OpenIDEA 直接调用本地静态方法和 Spring Bean 方法，查看返回值和异常链。
Call static methods and Spring Bean methods in a running local JVM and inspect results and exception chains.

**中文 · 快速上手**

1. 在 Settings → Plugins → Marketplace 搜索 **AnyDoor** 并安装。在插件权限中为 Java 选择完整 JDK 17 或 21 的 `bin/java`。
2. 用 Run 或 Debug 启动本地 Java 应用。保存源码，将光标放在顶层类的 public/private 静态方法或 Spring 单例的 public 实例方法内，右键选择 **Run AnyDoor**（⌘⌥⇧D）。
3. 核对应用和 PID，按参数名填写 JSON，按 **⌘Enter** 执行。无参方法用 `{}`。失败时可在弹窗和应用控制台查看脱敏异常链。

**English · Quick start**

1. Install **AnyDoor** from Settings → Plugins → Marketplace. In the plugin permissions, select `bin/java` from a full JDK 17 or 21.
2. Run or debug a local Java app. Save the source, place the cursor inside a public or private static method of a top-level class or a public instance method of a singleton Spring Bean, then right-click and select **Run AnyDoor** (⌘⌥⇧D).
3. Check the app and PID. Enter JSON keyed by parameter name and press **⌘Enter**. Use `{}` for a method with no arguments. On failure, inspect the redacted exception chain in the dialog or application console.

**示例 / Example** · [GreetingService.java](examples/spring-demo/src/main/java/demo/GreetingService.java)

| 方法 / Method | 输入 / Input | 结果 / Result |
| --- | --- | --- |
| `greet(String name)` | `{"name":"Ada"}` | `Hello, Ada` |
| `ping()` | `{}` | `pong` |
| `fail()` | `{}` | `IllegalStateException: 示例异常` |

**macOS Apple Silicon · OpenIDEA plugin API 1.21**
仅用于可信的本地开发环境。调用可能修改数据，关窗不会停止执行。
Use only in trusted local development environments. Calls can change data and continue after the dialog closes.

在仓库根目录启动示例，然后用 OpenIDEA 打开 `examples/spring-demo`。
Run the demo from the repository root, then open `examples/spring-demo` in OpenIDEA.

~~~sh
MVN="$(command -v mvn)" bash scripts/demo.sh 17
~~~

If the JVM already loaded the previous Agent, restart that local application after upgrading. To revisit a call, open **最近调用** (Recent calls). Check the application console before retrying an unknown result.

---

**0.3.4** · [更新记录](CHANGELOG.zh-CN.md) · [Changelog](CHANGELOG.md) · [V3 验收与限制](docs/verification-v3.md) · [V3 方案](docs/implementation-plan-v3.md) · [V2 验收与限制](docs/verification-v2.md) · [改进方案](docs/implementation-plan-v2.md) · [首版记录](docs/verification.md)

在受信任的本地 Java 项目中直接调用静态方法或 Spring 单例方法。执行使用目标应用现有的权限、数据源和事务，可能发起网络请求或修改数据。只在隔离的开发环境使用，不要提交真实凭据或个人敏感数据。

升级到 0.3.4 后，如应用已加载旧 Agent，请在合适时重启该应用，再使用静态方法或新泛型转换。只打开过面板无需重启。插件使用完整 JDK 17 或 21，目标应用可继续使用 JDK 11。打开失败时查看弹窗中的原因和操作提示。

## 参数模板 / Parameter templates

![嵌套对象与枚举示例](docs/images/parameter-template.png)

- 选择 JVM 后，按编译产物展开字段。草稿优先，其次为上次使用，再次为示例参数。菜单可切换空值模板或命名参数组。示例值仅供参考，核对后再执行。
- 将光标放进合法 JSON 的对象或枚举值，点「字段与枚举」或按 **⌥/**，用方向键与 Enter 选取。能核实来源时显示本地 Java 字段注释。点「定位错误」跳转到对应值。
- **参数管理 → 补全缺失键** 支持嵌套对象与已有列表项。保留显式 null、空数组、已有 Map 键和数值原文，可撤销最近一次补全。要把 null 改成对象，可将光标放在 null 上再打开字段菜单。
- 支持有具体绑定的泛型 DTO、泛型父类及可构造的 `? extends T` 上界。循环、缺失依赖、类型无法推断时查看提示。无参构造器、可写字段和 JVM 访问规则仍适用。仅支持 String 键 Map。模板最多自动展开 256 个节点。
- 一般先检查编译目录、模块和重复依赖。面板预览不会加载 Agent 或执行构造器。运行时仍由目标 JVM 最终验证，静态校验不能保证业务成功。

Select the JVM to generate a sample from compiled types. Review sample values before running. Place the cursor inside a valid JSON object or enum and press **⌥/** for field suggestions or enum choices. Missing-field completion preserves explicit nulls, existing arrays and numeric precision. A previous draft or saved input takes precedence. Restart a local application that already loaded an older Agent before using new conversions.

## 静态调用

用多模块示例启动应用后，打开 [StaticAssembler.java](examples/multi-demo/service/src/main/java/sample/StaticAssembler.java)。选中 `format(String value)`，输入 `{"value":"Ada"}`，预期返回 `private:Ada`。静态调用不查找 Bean，不经过 Spring 代理，可能触发类初始化和业务副作用。私有方法仍受 JVM 模块访问限制。

## 界面预览 / Screenshots

示例数据 / Sample data

| JSON 参数与结果 / JSON | 树形结果 / Tree | 异常链 / Exception |
| --- | --- | --- |
| ![JSON](docs/images/json.png) | ![Tree](docs/images/tree.png) | ![Exception](docs/images/exception.png) |

## 日常使用

1. 正常 Run 或 Debug 启动本地应用。保存源码。光标停在支持的静态方法或公开实例方法的声明或方法体内。
2. 按 **⌘⌥⇧D** 或在编辑器右键选择 **Run AnyDoor**。唯一候选自动选中。核对模块、主类、模式、JDK、架构、PID 和启动时间。多个候选请手选。
3. 输入以参数名为键的 JSON 对象，按 **⌘Enter**。结果区 ⋯ 请求详情和应用控制台显示同一请求编号。窗口内可直接改参再次运行。普通 Enter 换行，**⌘⌥L** 格式化，**Esc** 关闭。
4. 切换文件后按 **⌘⌥⇧S** 或选择 **Reopen Last AnyDoor**。会重新检查上次文件及方法，不会自动执行。应用重启后点击“刷新”，若旧进程消失，核对新实例再运行。

在当前 OpenIDEA 的 IntelliJ macOS 预设下，**⌘⇧D** 已分配给 Diff Settings。插件使用 **⌘⌥⇧D**。如需自行调整，在 Settings → Keymap 搜索 Run AnyDoor，选择 Add Keyboard Shortcut，按下目标组合，检查冲突后再保存。若提示移除 Diff 绑定，保留原键位即可取消操作。插件不会修改个人键位。

## 关窗与最近调用

点击底栏“最近调用”，或用 ⌘⇧A 搜索 **AnyDoor 最近调用**。可从任意文件查看当前项目的调用，点击一条查看结果，在结果区的 ⋯ 查看原始签名、PID、启动时间与请求编号。无参方法默认收起参数，带参方法可拖动分隔条或聚焦后按上下方向键。JSON、树形、原文共用同一份受限数据。⌘F 搜索，Enter / ⇧Enter 跳转，Esc 先退出搜索或菜单。

- 运行时每个目标 JVM 只接受一个请求。正在核实表示尚无受理证据。执行中关窗不会中断已开始的方法。重新打开只读原回执，批量余项不再提交。运行线程不继承用户登录态或原业务线程上下文。
- 结果未知时按请求编号核查目标控制台和实际副作用。禁止把超时当作执行失败。核实后可在最近调用中点“我已核实”并确认，原始状态仍显示未知。应用重启后重新选择 PID。已加载 0.2.0 Agent 的目标会拒绝 V3，请安排合适时间重启对应的本地开发应用。
- 本项目默认保留 20 条已结束摘要，最长 24 小时，查询时清理。活动任务单独保留。单份签名回执不超过 128 KiB，内容脱敏后保留 15 分钟，目标退出后在下次读取时清理。关闭“最近调用”中的留存开关对新调用生效，正文使用面板临时密钥加密，关窗后只显示摘要。清空不会撤销已发生的操作。
- 关闭前的合法非敏感草稿在输入暂停 350 毫秒后缓存于会话内。上次方法的位置与源码摘要保存在插件私有存储，重开时重新检查已保存文件。项目参数清空时会清除该定位信息。

重复点击和重复请求会被拦截。**关闭面板不会取消已发出的调用。结果未知时先核对控制台和业务状态，切勿直接重发。**

## 参数与结果

- 包装类型 Long 在示例中为 0，空值模板中为 null，请按业务填写。无参方法用 `{}`。支持基本类型、包装类型、String、BigDecimal、BigInteger、枚举、LocalDate、LocalDateTime、数组、常用 List / Set、字符串键 Map 和具有无参构造器的普通 DTO。只转换方法声明的类型。DTO 中缺失字段保留初始值，显式 null 会赋空，基本类型拒绝 null。
- “定位源码”回到声明文件。数字格式化保留 64 位整数和小数原文。参数最多 65536 字符、嵌套 16 层。整体请求含源码不得超过 1 MiB。
- “参数管理”可指定有歧义时的 Bean 名称。按项目、模块、类、方法、有序类型及参数名隔离历史。默认只存在插件会话内，提交后可复用。每个方法最多 20 组，支持逐组删除、清空项目。可选本机持久化会保存该方法的全部组，关闭后删除对应持久化副本。敏感字段按常见名称筛除，不能保证识别所有敏感值。
- 分享采用手动复制 JSON 给同事，对方选“粘贴导入”后按 ⌘V，检查后保存。不会自动上传、同步或执行。剪贴板可能被系统同步，分享前自行检查。结果可搜索、展开或复制，业务异常默认展示脱敏消息、原因链和附加异常，框架栈可展开，复制异常会包含折叠帧。应用标准错误流会同时打印请求编号和同一份堆栈，关闭面板不会阻止打印。诊断最多 16 个异常、每个 256 帧、消息 2048 字符，总计约 24K 字符。常见凭据字段后的内容会隐藏，无法保证识别任意业务隐私。结果过期和关闭留存不清除应用控制台、外部日志或剪贴板。结果限制深度、节点数和字符串长度，循环引用和超限内容会标记。
- 批量输入形如 `[{"name":"Ada"},{"name":"Grace"}]`，在参数管理中连续点击两次“串行批量”确认数量，最多 5 次。遇到拒绝、异常或未知结果停止后续提交，已执行项不会回滚。

## 权限与运行范围

目前支持 macOS Apple Silicon 本地开发环境。插件需要以下六项权限。

- `process:java` 是高风险权限。插件通过指定的 JDK 启动 Bridge，枚举本机 JVM，复核源码、编译产物和进程身份。点击运行后通过 Java Attach 加载 Agent，在目标进程的权限下调用静态或 Spring 实例方法。查询回执也使用 Bridge，不会再次调用业务方法。
- `editor.read`、`project.read`、`code.semantics` 用于获取当前光标、核对已保存的源码和 Java 方法签名。
- `storage` 用于本地任务索引、回执、插件资源、偏好及可选参数历史。
- `clipboard` 用于手动复制参数与结果。分享前检查是否包含敏感信息。

## 安装与回退

1. 使用 macOS Apple Silicon、OpenIDEA 插件 API 1.21 和完整的 JDK 17 或 21。校验安装包：

   ~~~sh
   (cd dist && shasum -a 256 -c x1aolone.anydoor-0.3.4.oiplugin.sha256)
   echo "$(/usr/libexec/java_home -v 21)/bin/java"
   ~~~

2. Settings → Plugins → Manage Plugins → Install Plugin from Disk，选择 `dist/x1aolone.anydoor-0.3.4.oiplugin`。若 macOS 禁用“打开”，选同一构建的 `dist/stage/plugin.toml`，保持同级 dist 和 web 完整。未签名包仅从自己信任的来源安装。
3. 检查 editor.read、project.read、code.semantics、process:java、storage、clipboard。宿主的 clipboard 授权包含 Webview 读写能力，当前页面只主动复制，导入由用户粘贴。Installed → AnyDoor → Permissions 指定真实 JDK 的 bin/java，避免 jenv 转发脚本。无需改系统默认 JDK。
4. 回退前先导出需要保留的非敏感参数。在 Installed → AnyDoor 选择 Roll Back，核对目标为上一个安装版本。若无回退按钮，校验 dist 根目录的 0.3.2 包和对应摘要后再安装。卸载会清理插件存储。旧版本已加载至应用进程时，安排重启该开发应用以卸载残留类及原生库。升级本身不要求重启整个 IDE。

## 快速示例

在仓库根目录执行 `bash scripts/demo.sh 17`，另一个版本可执行 `bash scripts/demo.sh 21`。首次使用 IDEA 自带 Maven，路径可用 MVN 指定。单独打开 [spring-demo](examples/spring-demo) 工程，定位 [GreetingService.java](examples/spring-demo/src/main/java/demo/GreetingService.java)。按 Ctrl+C 停止示例。

| 方法 | 参数 | 结果 |
|---|---|---|
| greet(String name) | `{"name":"Ada"}` | Hello, Ada |
| greet(int count) | `{"count":42}` | Count 42 |
| ping() | `{}` | pong |
| fail() | `{}` | IllegalStateException |

多模块示例使用 Spring 5.3.23、JDK 11、相对路径参数文件、JDWP 和局部变量表。仅依赖本机示例，调试端口绑定回环地址。使用本机 Maven 仓库缓存依赖，按需设置 DEMO_JAVA_HOME。

~~~sh
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
"$HOME/Applications/IntelliJ IDEA.app/Contents/plugins/maven/lib/maven3/bin/mvn" -f examples/multi-demo/pom.xml compile
bash scripts/multi-demo.sh cglib
~~~

单独打开 [multi-demo](examples/multi-demo) 工程，定位 [QueryService.java](examples/multi-demo/service/src/main/java/sample/QueryService.java)。也可将 cglib 替换为 jdk、plain、duplicate。JDK 代理只暴露 lookup(Long)，多 Bean 模式可手动指定 query 或 second。lookup(Long) 示例为 `{"userId":9223372036854775807}`。echo(Filter) 可用以下参数。

~~~json
{
  "filter": {
    "amount": 123456789123456789.678900,
    "day": "2026-12-17",
    "created": "2026-12-17T09:30:00",
    "state": "READY",
    "rows": [{"k": 12}],
    "ids": [1,2],
    "nested": {"day": null}
  }
}
~~~

## 排障

| 现象 | 处理 |
|---|---|
| 无法确认方法 | 确认项目受信任、文件已保存、Java 语言服务就绪，光标位于顶层类的公开实例方法或 public/private 静态方法内 |
| 无候选 | 检查同用户、工作目录、标准 src/main/java、Maven target/classes 或 OpenIDEA model.json 与实际输出、可读的 classpath 参数文件。仅支持本机常规 Java 主类，不支持远程、容器和 fat JAR |
| 参数名或签名不符 | 使用 javac -parameters 或 -g 重新编译。核对实际依赖、泛型绑定和重载声明 |
| 旧字节码 | 完整编译并重启目标开发应用。时间戳与签名不能证明热替换后的字节码完全一致 |
| 没找到单例 | 确认 Spring 已初始化且对象为单例，JDK 代理接口必须公开方法，CGLIB 不能拦截 final 方法 |
| 加载受限 | 保留 JVM 和组织策略。JDK 21 可能提示动态加载警告。若 Attach 或动态加载已禁用，插件无法调用 |

## 从源码构建

需要 macOS、JDK 17、Git、curl、Rust 工具链和 OpenIDEA 官方 CLI。没有本地 CLI 时构建脚本会使用 Docker 的 linux/amd64 模式运行校验过的 0.1.58 官方工具。首次构建需要访问 GitHub、Maven Central 和 crates.io。

~~~sh
rustup target add wasm32-wasip2
bash scripts/build.sh
~~~

若已在项目的 `.work/cargo` 和 `.work/rustup` 准备独立工具链，直接运行第二行。构建脚本按固定提交获取 SDK，核对 Java 依赖摘要，构建 Bridge 和 Agent，嵌入 WASM，然后检查目录、打包、检查安装包并生成 SHA-256。产物仅保留在本地 dist 目录。构建目录、运行日志和演示工程 target 不进入版本控制。

## 测试与维护

~~~sh
bash scripts/test.sh
cargo test --locked
COMPILE_ONLY=1 bash scripts/multi-demo.sh
cargo check --locked --target wasm32-wasip2
python -B tests/integration.py
python -B tests/recovery.py
python -B tests/boundaries.py
# 已在当前 Node 环境安装 Playwright 和 Chromium 时
node tests/webview.cjs
~~~

使用隔离 Rust 工具链时先将 CARGO_HOME、RUSTUP_HOME 分别指向仓库下 .work/cargo、.work/rustup，并将 .work/cargo/bin 加入 PATH。前端测试使用 Node 22，集成脚本使用 Python 3.12.7 和本机三套 JDK，具体路径见 [integration.py](tests/integration.py)。测试脚本只调用自建示例。设置 VERIFY_INSTALLED_V2=1 可用本机保留的可信 0.2.0 Bridge 验证旧版拒绝。普通 CI 只构建及检查，不签名或发布。

[宿主](src/lib.rs) 核对项目和语义，签发请求编号。[发现模块](java/bridge/Discovery.java) 通过本机 lsof 读取同用户 JVM 工作目录。[Bridge](java/bridge/Bridge.java) 核对启动类与目标类来源，受限文件传递参数和回执。[Agent](java/agent/Agent.java) 通过已初始化单例及其代理调用实例方法，静态方法直接调用。[NOTICE](NOTICE) 记录上游与依赖许可。
