mod tasks;
use openidea_plugin::views::{View, ViewEvent, Viewport, Views};
use openidea_plugin::{Error, Invocation, Plugin, host, register_plugin};
use openidea_plugin::{Project, text};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};

#[derive(Default)]
struct AnyDoor {
    request: Value,
    preview: Value,
    root: String,
    history: std::collections::HashMap<String, Value>,
    last: std::collections::HashMap<String, Value>,
    key: String,
    seq: u64,
    batch: String,
    panel_secret: String,
}

/// 在宿主提供的插件私有目录写入并校验包内资源。
fn resources() -> Result<String, Error> {
    let base = host::fs::plugin_dir()?;
    let files: &[(&str, &[u8])] = &[
        ("bridge.jar", include_bytes!("../.work/lib/bridge.jar")),
        ("gson.jar", include_bytes!("../.work/lib/gson.jar")),
        ("asm.jar", include_bytes!("../.work/lib/asm.jar")),
        ("worker.jar", include_bytes!("../.work/lib/worker.jar")),
        ("agent.jar", include_bytes!("../.work/lib/agent.jar")),
        ("vmtool.jar", include_bytes!("../.work/lib/vmtool.jar")),
        (
            "libArthasJniLibrary.dylib",
            include_bytes!("../.work/lib/libArthasJniLibrary.dylib"),
        ),
    ];
    for (name, bytes) in files {
        let path = format!("{base}/v3-{name}");
        let expected = Sha256::digest(bytes);
        if host::fs::read_bytes(&path).map_or(true, |v| Sha256::digest(v) != expected) {
            host::fs::write_bytes(&path, bytes)?;
            if Sha256::digest(host::fs::read_bytes(&path)?) != expected {
                return Err("插件资源校验失败".into());
            }
        }
    }
    Ok(format!(
        "{base}/v3-bridge.jar:{base}/v3-gson.jar:{base}/v3-asm.jar"
    ))
}

/// project 限定工作目录，request 只经标准输入传给获准的 Java 进程。
fn bridge(project: &Project, request: &Value) -> Result<Value, Error> {
    let args = [
        "-Dfile.encoding=UTF-8".into(),
        "-cp".into(),
        resources()?,
        "anydoor.Bridge".into(),
    ];
    let output = project.run_process("java", &args, Some(&request.to_string()))?;
    if output.status != Some(0) {
        // 只在启动失败后检查同一授权程序，不重发请求，也不回显可能含敏感信息的 stderr。
        let version = project
            .run_process("java", &["-version".into()], None)
            .ok()
            .and_then(|v| {
                let text = format!("{}\n{}", v.stderr, v.stdout);
                let raw = text.split_once("version \"")?.1;
                let major = raw.strip_prefix("1.").unwrap_or(raw);
                major
                    .split(|c: char| !c.is_ascii_digit())
                    .next()?
                    .parse::<u32>()
                    .ok()
            });
        let reason = match version {
            Some(v) if v < 17 => format!("插件正在使用 Java {v}，启动 Bridge 至少需要 JDK 17。"),
            Some(v) => format!("Java {v} 启动 Bridge 失败，请检查 JDK 完整性和插件资源。"),
            None => "无法启动 Bridge 或确定 Java 版本。".into(),
        };
        return Err(Error::Failed(format!(
            "{reason}\nSettings → Plugins → Installed → AnyDoor → Permissions → process:java → Choose executable，选择完整 JDK 17 或 21 的 bin/java，避开 jenv 转发脚本。无需修改应用 JDK。"
        )));
    }
    serde_json::from_str(output.stdout.trim())
        .map_err(|_| Error::Failed("Java 回执格式错误".into()))
}

/// 宿主只在可信项目内提供文档符号。path 来自当前编辑器，line 为零基行号。
/// 查询失败或没有覆盖光标的符号时，不启动外部进程。
fn trusted_methods(project: &Project, path: &str, line: u32) -> Result<Vec<String>, Error> {
    let symbols = project.lsp_document_symbols(path).map_err(|e| match e {
        Error::Denied(_) => Error::Denied("项目不受信任或未授予代码语义权限，未执行".into()),
        _ => Error::Failed("无法核实方法，请等待 Java 语言服务就绪后重试".into()),
    })?;
    let names: Vec<_> = symbols
        .into_iter()
        .filter(|s| {
            s.kind == "method"
                && s.location.range.start.line <= line
                && line <= s.location.range.end.line
        })
        .map(|s| {
            s.name
                .split('(')
                .next()
                .unwrap_or_default()
                .trim()
                .to_owned()
        })
        .collect();
    if names.is_empty() {
        return Err("未找到当前方法，请核对光标位置和 Java 语言服务".into());
    }
    Ok(names)
}

impl Plugin for AnyDoor {
    /// ctx 提供当前 Java 编辑器和项目，拒绝使用命令参数覆盖调用目标。
    fn run_command(
        &mut self,
        id: &str,
        ctx: &Invocation,
        _: Option<&str>,
    ) -> Result<Option<String>, Error> {
        let result = self.open_panel(id, ctx);
        if let Err(error) = &result {
            // 宿主可能只把命令错误写进通知中心。对话框仅作提示，不会重试调用。
            let _ = host::confirm("AnyDoor · 无法打开面板", &error.to_string());
        }
        result
    }
}

impl AnyDoor {
    /// id 是插件命令，ctx 提供当前编辑器与可信项目。
    fn open_panel(&mut self, id: &str, ctx: &Invocation) -> Result<Option<String>, Error> {
        let project = ctx.project().ok_or("请打开本地项目")?;
        let root = project.root()?;
        if id == "recent" {
            self.panel_secret.clear();
            self.root = root;
            self.key.clear();
            self.request = json!({"recent":true});
            self.preview = json!({"recent":true,"session":digest(&format!("{:?}",std::time::SystemTime::now()))});
            self.seq = 0;
            host::reveal_view("invoke")?;
            return Ok(None);
        }
        let last_key = format!("last-{}", digest(&root));
        let request = match id {
            "run" => {
                let editor = ctx.editor().ok_or("请先打开 Java 文件")?;
                let path = editor.path();
                if !path.ends_with(".java") {
                    return Err("仅支持 Java 文件".into());
                }
                let doc = editor.document()?;
                let at = editor.selections()?.first().ok_or("请定位方法")?.start;
                let offset = text::offset(&doc.text, at).ok_or("光标位置无效")?;
                let cursor = doc.text[..offset]
                    .replace("\r\n", "\n")
                    .encode_utf16()
                    .count();
                json!({"op":"inspect","line":at.line,"path":path,"text":doc.text.replace("\r\n","\n"),"cursor":cursor})
            }
            "again" => {
                let last = host::storage::get(&last_key)?
                    .and_then(|v| serde_json::from_str::<Value>(&v).ok())
                    .or_else(|| self.last.get(&root).cloned())
                    .ok_or("本项目尚未打开过方法")?;
                let path = last["path"].as_str().ok_or("路径失效")?;
                let text = project.read_file(path)?.replace("\r\n", "\n");
                if last["digest"] != digest(&text) {
                    return Err("上次源码已变化，请重新定位方法".into());
                }
                json!({"op":"inspect","line":last["line"],"path":path,"text":text,"cursor":last["cursor"]})
            }
            _ => return Err(Error::NotFound(id.to_string())),
        };
        let preview = inspect(&project, &request)?;
        let key = format!(
            "{}{}",
            prefix(&root),
            digest(&json!([preview["module"], preview["source"]]).to_string())
        );
        if !self.history.contains_key(&key) {
            if let Some(raw) = host::storage::get(&key)? {
                if let Ok(saved) = serde_json::from_str(&raw) {
                    self.history.insert(key.clone(), saved);
                }
            }
        }
        self.last.insert(root.clone(),json!({"path":request["path"],"line":request["line"],"cursor":request["cursor"],"digest":digest(request["text"].as_str().unwrap_or_default())}));
        // 只保存定位信息和摘要，宿主空闲回收后仍须再次验证源码。
        host::storage::set(&last_key, &self.last[&root].to_string())?;
        self.root = root;
        self.key = key;
        self.request = request;
        self.panel_secret = digest(&format!("panel:{}", preview["session"]));
        self.preview = preview;
        self.seq = 0;
        host::reveal_view("invoke")?;
        Ok(None)
    }
}

/// 原文只用于计算项目隔离键或校验源码。
fn digest(text: &str) -> String {
    format!("{:x}", Sha256::digest(text.as_bytes()))
}
fn prefix(root: &str) -> String {
    format!("v2-{}-", digest(root))
}

/// 每次操作都重新校验编辑器、项目磁盘及语言服务。
fn validate(project: &Project, request: &Value) -> Result<Vec<String>, Error> {
    let path = request["path"].as_str().ok_or("文件不可用")?;
    let line = request["line"].as_u64().ok_or("位置失效")? as u32;
    let names = trusted_methods(project, path, line)?;
    if host::open_editors()?
        .iter()
        .any(|e| e.path == path && e.dirty)
        || request["text"] != project.read_file(path)?.replace("\r\n", "\n")
    {
        return Err("源码已变化或未保存，请保存后重新打开面板".into());
    }
    Ok(names)
}

fn inspect(project: &Project, request: &Value) -> Result<Value, Error> {
    let _task = host::begin_task("AnyDoor · 核对方法和本地 JVM", false);
    let names = validate(project, request)?;
    let preview = bridge(project, request)?;
    if let Some(error) = preview["error"].as_str() {
        return Err(Error::Invalid(error.into()));
    }
    if !names
        .iter()
        .any(|name| preview["source"]["methodName"] == *name)
    {
        return Err("语言服务与 Java 解析不一致，请重新定位".into());
    }
    Ok(preview)
}

/// 检查反转义后的键和值，疑似敏感数据仅在当前面板中使用。
fn sensitive(text: &str) -> bool {
    let Ok(parsed) = serde_json::from_str::<Value>(text) else {
        return true;
    };
    let normalized = parsed.to_string().to_lowercase().replace(['_', '-'], "");
    [
        "pass",
        "token",
        "secret",
        "credential",
        "auth",
        "cookie",
        "apikey",
        "privatekey",
        "bearer",
        "phone",
        "mobile",
        "email",
        "密码",
        "密钥",
        "身份证",
    ]
    .iter()
    .any(|part| normalized.contains(part))
}

impl AnyDoor {
    /// 请求编号由 Bridge 签发的随机会话和宿主序号确定，消费后立即轮换。
    fn ticket(&self) -> String {
        let hex = digest(&format!("{}-{}", self.preview["session"], self.seq));
        format!(
            "{}-{}-{}-{}-{}",
            &hex[..8],
            &hex[8..12],
            &hex[12..16],
            &hex[16..20],
            &hex[20..32]
        )
    }

    fn panel(&self) -> Value {
        let mut panel = self.preview.clone();
        panel.as_object_mut().unwrap().remove("session");
        panel["path"] = self.request["path"].clone();
        panel["line"] = self.request["line"].clone();
        panel["ticket"] = json!(self.ticket());
        panel["history"] = self.history.get(&self.key).cloned().unwrap_or(json!({}));
        if let Some(targets) = panel["targets"].as_array_mut() {
            for t in targets {
                if let Some(map) = t.as_object_mut() {
                    for name in ["cwd", "mainOutput", "output"] {
                        map.remove(name);
                    }
                }
            }
        }
        panel
    }

    /// input 限制为当前方法的命名参数组，不接收跨项目键。
    fn remember(&mut self, input: &Value) -> Result<(), Error> {
        let name = input["group"].as_str().unwrap_or("上次使用");
        let content = input["content"].as_str().ok_or("参数为空")?;
        if name.is_empty()
            || name.len() > 80
            || content.encode_utf16().count() > 65536
            || ["__proto__", "constructor", "prototype"].contains(&name)
        {
            return Err("参数组名称或内容无效".into());
        }
        if sensitive(content) || sensitive(&json!({"group":name}).to_string()) {
            return Err("疑似敏感字段或 JSON 无效，未保存".into());
        }
        let history = self.history.entry(self.key.clone()).or_insert(json!({}));
        if history["groups"].is_null() {
            history["groups"] = json!({});
        }
        if history["groups"][name].is_null()
            && history["groups"].as_object().map_or(0, |v| v.len()) >= 20
        {
            return Err("每个方法最多保存 20 组".into());
        }
        history["groups"][name] = json!(content);
        history["persistent"] = json!(input["persistent"] == true);
        self.save()
    }

    fn save(&self) -> Result<(), Error> {
        if let Some(h) = self.history.get(&self.key) {
            if h["persistent"] == true {
                return host::storage::set(
                    &self.key,
                    &json!({"persistent":true,"groups":h["groups"]}).to_string(),
                );
            }
        }
        host::storage::delete(&self.key)
    }

    fn respond(&mut self, ctx: &Invocation, message: &str) -> Result<Value, Error> {
        if self.request.is_null() {
            return Err("会话已过期，请重新打开".into());
        }
        let project = ctx.project().ok_or("无法确认当前项目")?;
        if self.root != project.root()? {
            return Err("项目已切换，请重新打开".into());
        }
        let input: Value =
            serde_json::from_str(message).map_err(|_| Error::Invalid("无效消息".into()))?;
        if input["op"] == "ready" {
            let mut panel = self.panel();
            panel["preferences"] = host::storage::get("preferences-v3")?
                .and_then(|raw| serde_json::from_str(&raw).ok())
                .unwrap_or(json!({}));
            return Ok(panel);
        }
        if input["op"] == "heartbeat" {
            return Ok(json!({"alive":true}));
        }
        if input["ticket"] != self.ticket() {
            if matches!(input["op"].as_str(), Some("submit" | "run")) {
                let mut query = json!({"op":"status","requestId":input["ticket"]});
                if let Some(id) = input["ticket"].as_str().filter(|s| s.len() == 36) {
                    let key = format!("v3-{}-{id}", digest(&self.root));
                    if host::storage::get(&key)?.is_some() {
                        let rows = self.tasks(&project, &query)?;
                        if let Some(record) = rows["records"]
                            .as_array()
                            .and_then(|list| list.iter().find(|r| r["requestId"] == id))
                        {
                            query = record.clone();
                            query["ticket"] = json!(self.ticket());
                            query["duplicate"] = json!(true);
                            return Ok(query);
                        }
                    }
                }
            }
            return Err("请求已失效或已处理，未重复执行".into());
        }
        let op = input["op"].as_str().unwrap_or_default();
        if matches!(op, "listRecent" | "status" | "forget" | "clearRecent") {
            return self.tasks(&project, &input);
        }
        if op == "preferences" {
            let ratio = input["ratio"].as_f64().unwrap_or(0.33).clamp(0.1, 0.8);
            host::storage::set(
                "preferences-v3",
                &json!({"ratio":ratio,"retain":input["retain"]!=false}).to_string(),
            )?;
            return Ok(json!({"preferencesSaved":true}));
        }
        if self.request["recent"] == true && op != "copy" {
            return Err("最近调用仅供查看".into());
        }
        match input["op"].as_str() {
            Some("schema") => {
                let index = input["index"].as_u64().ok_or("请选择 JVM")? as usize;
                let target = self.preview["targets"].get(index).ok_or("选择失效")?;
                let mut request = self.request.clone();
                request["target"] = target.clone();
                let reply = inspect(&project, &request)?;
                return Ok(
                    json!({"parameterSchema":reply["parameterSchema"],"schemaError":reply["schemaError"]}),
                );
            }
            Some("refresh") => {
                self.preview = inspect(&project, &self.request)?;
                return Ok(self.panel());
            }
            Some("copy") => {
                let content = input["content"].as_str().ok_or("没有内容")?;
                if content.len() > 262144 || (input["share"] == true && sensitive(content)) {
                    return Err("内容过长或包含疑似敏感字段，未复制".into());
                }
                host::copy_to_clipboard(content)?;
                return Ok(json!({"saved":true,"message":"已复制到剪贴板"}));
            }
            Some("persist") => {
                let h = self.history.entry(self.key.clone()).or_insert(json!({}));
                h["persistent"] = json!(input["persistent"] == true);
                self.save()?;
            }
            Some("jump") => {
                host::open_location(
                    self.request["path"].as_str().ok_or("文件失效")?,
                    self.request["line"].as_u64().unwrap_or(0) as u32,
                    0,
                )?;
            }
            Some("draft") => {
                let content = input["content"].as_str().unwrap_or_default();
                if input["discard"] == true {
                    if let Some(h) = self
                        .history
                        .get_mut(&self.key)
                        .and_then(Value::as_object_mut)
                    {
                        h.remove("draft");
                    }
                } else if content.encode_utf16().count() <= 65536 && !sensitive(content) {
                    let entry = self.history.entry(self.key.clone()).or_insert(json!({}));
                    entry["draft"] = json!(content);
                }
                return Ok(json!({"draftSaved":true}));
            }
            Some("save") => self.remember(&input)?,
            Some("delete") => {
                if let Some(h) = self.history.get_mut(&self.key) {
                    if let Some(groups) = h["groups"].as_object_mut() {
                        groups.remove(input["group"].as_str().unwrap_or(""));
                    }
                }
                self.save()?;
            }
            Some("clear") => {
                let p = prefix(&self.root);
                for key in host::storage::keys(&p)? {
                    host::storage::delete(&key)?;
                }
                self.history.retain(|key, _| !key.starts_with(&p));
                self.last.remove(&self.root);
                host::storage::delete(&format!("last-{}", digest(&self.root)))?;
            }
            Some("run" | "submit") => return self.submit(&project, &input),
            _ => return Err("未知操作".into()),
        }
        Ok(
            json!({"history":self.history.get(&self.key).cloned().unwrap_or(json!({})),"saved":true}),
        )
    }
}

impl Views for AnyDoor {
    fn render(&mut self, _: &str, _: Option<Viewport>, _: &Invocation) -> Result<View, Error> {
        Ok(View::message("在参数面板确认调用"))
    }
    fn handle(&mut self, view: &str, event: ViewEvent, ctx: &Invocation) -> Result<(), Error> {
        if view != "invoke" {
            return Ok(());
        }
        if event.closed() {
            self.panel_secret.clear();
            self.batch.clear();
            self.request = Value::Null;
            self.preview = Value::Null;
        }
        if let ViewEvent::Message(message) = event {
            let input: Value = serde_json::from_str(&message).unwrap_or_default();
            let mut reply = self
                .respond(ctx, &message)
                .unwrap_or_else(|e| json!({"error":e.to_string()}));
            reply["op"] = input["op"].clone();
            reply["nonce"] = input["nonce"].clone();
            if input["op"] == "schema" {
                reply["generation"] = input["generation"].clone();
            }
            host::post_view_message(view, &reply.to_string())?;
        }
        Ok(())
    }
}
register_plugin!(AnyDoor, views);

#[cfg(test)]
mod tests {
    use super::*;
    use openidea_plugin::mock::MockHost;

    #[test]
    fn history_is_opt_in_and_filtered() {
        let host = MockHost::install().with_capabilities(&["storage"]);
        let mut app = AnyDoor {
            key: format!("{}method", prefix("/demo")),
            ..Default::default()
        };
        let mut input = json!({"content":"{\"n\":9223372036854775807}"});
        app.remember(&input).unwrap();
        assert!(host.storage().is_empty());
        input["persistent"] = json!(true);
        app.remember(&input).unwrap();
        assert!(host.storage()[&app.key].contains("9223372036854775807"));
        input["content"] = json!(r#"{"nested":[{"access\u0054oken":"hidden"}]}"#);
        assert!(app.remember(&input).is_err());
        assert!(!host.storage()[&app.key].contains("hidden"));
        assert_ne!(prefix("/demo"), prefix("/demo2"));
    }

    #[test]
    fn bridge_diagnoses_old_java_without_retrying_request() {
        let host =
            MockHost::install().with_capabilities(&["project.read", "process:java", "storage"]);
        host.set_project_root(Some("/demo"));
        host.on_process("java", |args, input| {
            let probe = args == ["-version"];
            assert_eq!(input.is_none(), probe);
            Ok(openidea_plugin::ProcessOutput {
                status: Some(if probe { 0 } else { 1 }),
                stdout: String::new(),
                stderr: if probe {
                    "openjdk version \"11.0.16\"".into()
                } else {
                    "sensitive".into()
                },
            })
        });
        let message = bridge(
            &host.invocation().project().unwrap(),
            &json!({"op":"inspect"}),
        )
        .unwrap_err()
        .to_string();
        assert!(
            message.contains("Java 11") && message.contains("Choose executable"),
            "{message}"
        );
        assert!(!message.contains("sensitive"));
        assert_eq!(host.process_runs().len(), 2);
    }

    #[test]
    fn no_language_service_or_permission_no_java() {
        let host = MockHost::install().with_capabilities(&["editor.read", "project.read"]);
        host.set_project_root(Some("/demo"));
        host.open_editor(
            "/demo/F.java",
            "java",
            "class F { public void f(){} }",
            &[(0, 23, 0, 23)],
        );
        let mut app = AnyDoor::default();
        host.answer_next_prompt(Some(&[]));
        assert!(app.run_command("run", &host.invocation(), None).is_err());
        assert!(!host::confirm("验证错误提示已消费", "").unwrap());
        let host = host.with_capabilities(&[
            "editor.read",
            "project.read",
            "code.semantics",
            "process:java",
        ]);
        assert!(app.run_command("run", &host.invocation(), None).is_err());
        assert!(host.process_runs().is_empty());
    }

    #[test]
    fn deleting_history_does_not_cross_project_or_signature() {
        let host = MockHost::install().with_capabilities(&["storage", "project.read"]);
        host.set_project_root(Some("/demo"));
        let key = format!("{}lookup(Long)", prefix("/demo"));
        let overload = format!("{}lookup()", prefix("/demo"));
        let other = format!("{}lookup(Long)", prefix("/other"));
        let mut app = AnyDoor {
            root: "/demo".into(),
            key: key.clone(),
            request: json!({}),
            preview: json!({"session":"one"}),
            ..Default::default()
        };
        for name in [&other, &overload, &key] {
            app.key = name.clone();
            app.remember(&json!({"group":"A","content":"{}","persistent":true}))
                .unwrap();
        }
        app.remember(&json!({"group":"B","content":"{}","persistent":true}))
            .unwrap();
        let delete = json!({"op":"delete","group":"A","ticket":app.ticket()}).to_string();
        app.respond(&host.invocation(), &delete).unwrap();
        assert_eq!(app.history[&key]["groups"], json!({"B":"{}"}));
        assert_eq!(app.history[&overload]["groups"], json!({"A":"{}"}));
        let clear = json!({"op":"clear","ticket":app.ticket()}).to_string();
        app.respond(&host.invocation(), &clear).unwrap();
        assert_eq!(host.storage().len(), 1);
        assert!(host.storage().contains_key(&other));
        assert_eq!(app.history.len(), 1);
        assert!(app.history.contains_key(&other));
    }

    #[test]
    fn valid_method_rechecks_semantic_access_before_run() {
        use openidea_plugin::{Location, Range, SymbolInfo};
        let host = MockHost::install().with_capabilities(&[
            "editor.read",
            "project.read",
            "code.semantics",
        ]);
        host.set_project_root(Some("/demo"));
        let path = "/demo/F.java";
        let text = "class F { public void f(){} }";
        host.add_file(path, text);
        host.open_editor(path, "java", text, &[(0, 23, 0, 23)]);
        host.set_lsp_document_symbols(
            "/demo",
            path,
            vec![SymbolInfo {
                name: "f()".into(),
                kind: "method".into(),
                container: Some("F".into()),
                location: Location {
                    path: path.into(),
                    range: Range::default(),
                },
            }],
        );
        let mut app = AnyDoor {
            root: "/demo".into(),
            preview: json!({"session":"one","source":{"methodName":"f"},"targets":[{}]}),
            request: json!({"path":path,"line":0,"text":text}),
            ..Default::default()
        };
        assert_eq!(
            validate(&host.invocation().project().unwrap(), &app.request).unwrap(),
            ["f"]
        );
        let host = host.with_capabilities(&["editor.read", "project.read", "process:java"]);
        let run = json!({"op":"run","ticket":app.ticket(),"index":0,"content":"{}"}).to_string();
        assert!(matches!(
            app.respond(&host.invocation(), &run),
            Err(Error::Denied(_))
        ));
        assert!(host.process_runs().is_empty());
    }

    #[test]
    fn reject_stale_ticket_project_or_revoked_access() {
        let host = MockHost::install().with_capabilities(&["editor.read", "project.read"]);
        host.set_project_root(Some("/demo"));
        let mut app = AnyDoor {
            root: "/demo".into(),
            preview: json!({"session":"example"}),
            request: json!({"path":"/demo/F.java","line":0}),
            ..Default::default()
        };
        let msg = json!({"op":"run","ticket":app.ticket()}).to_string();
        assert!(app.respond(&host.invocation(), &msg).is_err());
        app.seq += 1;
        assert!(app.respond(&host.invocation(), &msg).is_err());
        host.set_project_root(Some("/other"));
        assert!(
            app.respond(&host.invocation(), r#"{"op":"ready"}"#)
                .is_err()
        );
        assert!(host.process_runs().is_empty());
    }
}
