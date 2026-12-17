use super::*;
use std::time::{SystemTime, UNIX_EPOCH};

fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as u64
}

/// record 是宿主私有索引，不向页面发送认证材料。
fn public(mut record: Value) -> Value {
    for field in ["secret", "session", "owner"] {
        record.as_object_mut().unwrap().remove(field);
    }
    record
}

/// value 为已核实的业务终态或明确拒绝。
fn finished(value: &Value) -> bool {
    matches!(
        value["state"].as_str(),
        Some("SUCCEEDED" | "FAILED" | "REJECTED")
    ) && value["seq"] == 4
}

impl AnyDoor {
    fn task_prefix(&self) -> String {
        format!("v3-{}-", digest(&self.root))
    }

    /// project 为当前项目。input 只指定当前票据、候选引用、参数和批次位置。
    pub(super) fn submit(&mut self, project: &Project, input: &Value) -> Result<Value, Error> {
        // 仅延长本地校验和受理阶段。目标方法仍由独立回执跟踪。
        let _task = host::begin_task("AnyDoor · 校验并提交一次调用", false);
        let names = validate(project, &self.request)?;
        if !names
            .iter()
            .any(|n| self.preview["source"]["methodName"] == *n)
        {
            return Err("方法已变化".into());
        }
        let index = input["index"].as_u64().ok_or("请选择 JVM")? as usize;
        let target = self.preview["targets"].get(index).ok_or("选择失效")?;
        let id = self.ticket();
        let key = format!("{}{id}", self.task_prefix());
        if host::storage::get(&key)?.is_some() {
            return Err("编号已登记，请查看最近调用".into());
        }
        let mut request = self.request.clone();
        request["v"] = json!(3);
        request["op"] = json!("submit");
        request["target"] = target.clone();
        request["requestId"] = json!(id);
        request["content"] = json!(input["content"].as_str().ok_or("缺少参数")?);
        request["bean"] = json!(input["bean"].as_str().unwrap_or(""));
        request["secret"] = json!(digest(&format!("receipt:{}:{id}", self.preview["session"])));
        if input["retain"] == false {
            request["ephemeral"] = json!(digest(&format!("{}:{id}", self.panel_secret)));
        }
        let mut record = json!({"requestId":id,"created":now(),"state":"SUBMITTING","seq":0,
            "source":self.preview["source"],"module":self.preview["module"],"target":self.panel()["targets"][index],
            "owner":self.key,"secret":request["secret"],"session":digest(&self.panel_secret),
            "retain":input["retain"]!=false,"path":request["path"],"line":request["line"]});
        if let Some(total @ 1..=5) = input["total"].as_u64() {
            let position = input["position"]
                .as_u64()
                .filter(|p| *p > 0 && *p <= total)
                .ok_or("批次位置无效")?;
            if position == 1 {
                self.batch = id.clone();
            }
            if self.batch.is_empty() || (position > 1 && input["parent"] != self.batch) {
                return Err("批次已结束".into());
            }
            record["parent"] = json!(self.batch);
            record["position"] = json!(position);
            record["total"] = json!(total);
        } else {
            self.batch.clear();
        }
        host::storage::set(&key, &record.to_string())?;
        self.seq += 1;
        let reply = bridge(project, &request).unwrap_or(json!({"unknown":true}));
        if reply["error"].is_string() && reply["state"].is_null() {
            record["state"] = json!("REJECTED");
            record["seq"] = json!(4);
            record["error"] = reply["error"].clone();
            record["local"] = json!(true);
            host::storage::set(&key, &record.to_string())?;
        } else if reply["requestId"] == id {
            record
                .as_object_mut()
                .unwrap()
                .extend(reply.as_object().unwrap().clone());
        } else {
            record["state"] = json!("UNKNOWN");
        }
        if record["state"] != "REJECTED" {
            let mut latest = input.clone();
            latest["group"] = json!("上次使用");
            if let Some(h) = self.history.get_mut(&self.key) {
                if let Some(map) = h.as_object_mut() {
                    map.remove("draft");
                }
            }
            if let Err(e) = self.remember(&latest) {
                record["warning"] = json!(e.to_string());
            }
        }
        record["ticket"] = json!(self.ticket());
        record["history"] = self.history.get(&self.key).cloned().unwrap_or(json!({}));
        Ok(public(record))
    }

    /// project 只运行只读查询或清理。input 的编号只在本项目索引中匹配。
    pub(super) fn tasks(&self, project: &Project, input: &Value) -> Result<Value, Error> {
        let prefix = self.task_prefix();
        let mut jobs = Vec::new();
        for key in host::storage::keys(&prefix)? {
            if let Some(raw) = host::storage::get(&key)? {
                let item: Value = serde_json::from_str(&raw)
                    .map_err(|_| Error::Invalid("任务索引损坏".into()))?;
                if item["requestId"] == key[prefix.len()..] {
                    jobs.push(item);
                }
            }
        }
        jobs.sort_by_key(|r| std::cmp::Reverse(r["created"].as_u64()));
        let mut queries = vec![];
        let mut records = vec![];
        let mut count = 0;
        let mut detail = false;
        for mut item in jobs {
            let selected = input["requestId"] == item["requestId"];
            let current = self.key == item["owner"];
            let forget = input["op"] == "clearRecent" || (input["op"] == "forget" && selected);
            if selected && input["op"] == "forget" && item["state"] == "UNKNOWN" {
                item["verified"] = json!(true);
            }
            let key = format!("{}{}", prefix, item["requestId"].as_str().unwrap());
            let age = now().saturating_sub(
                item["updated"]
                    .as_u64()
                    .or(item["created"].as_u64())
                    .unwrap_or(0),
            );
            let remove = if item["state"] == "UNKNOWN" && age > 86400000 {
                true
            } else if finished(&item) {
                count += 1;
                forget || count > 20 || age > 86400000
            } else {
                false
            };
            if forget && !remove {
                item["retain"] = json!(false);
                item["hidden"] = json!(true);
                host::storage::set(&key, &item.to_string())?;
            }
            if item["local"] == true {
                if remove {
                    host::storage::delete(&key)?;
                    continue;
                }
            } else {
                let mut q = json!({"requestId":item["requestId"],"secret":item["secret"],"target":item["target"]});
                if remove {
                    q["delete"] = json!(true);
                } else if item["hidden"] == true
                    || (item["retain"] == false && item["session"] != digest(&self.panel_secret))
                {
                    q["redact"] = json!(true);
                } else if selected || (!detail && current && input["requestId"].is_null()) {
                    q["detail"] = json!(true);
                    if item["retain"] == false {
                        q["ephemeral"] = json!(digest(&format!(
                            "{}:{}",
                            self.panel_secret,
                            item["requestId"].as_str().unwrap()
                        )));
                    }
                    detail = true;
                }
                queries.push(q);
            }
            item["current"] = json!(current);
            records.push(item);
        }
        if !queries.is_empty() {
            let response = bridge(project, &json!({"op":"status","v":3,"tasks":queries}))?;
            let replies = response["records"]
                .as_array()
                .ok_or("回执不可用，请核对控制台")?;
            for item in &mut records {
                let Some(reply) = replies.iter().find(|r| r["requestId"] == item["requestId"])
                else {
                    continue;
                };
                let key = format!("{}{}", prefix, item["requestId"].as_str().unwrap());
                if reply["deleted"] == true {
                    host::storage::delete(&key)?;
                    *item = Value::Null;
                    continue;
                }
                if reply["seq"].as_u64() >= item["seq"].as_u64() {
                    item.as_object_mut()
                        .unwrap()
                        .extend(reply.as_object().unwrap().clone());
                    let mut summary = item.clone();
                    for name in ["resultText", "stack", "current"] {
                        summary.as_object_mut().unwrap().remove(name);
                    }
                    let encoded = summary.to_string();
                    if host::storage::get(&key)?.is_some_and(|old| old != encoded) {
                        host::storage::set(&key, &encoded)?;
                    }
                } else if !finished(item) {
                    item["state"] = json!("UNKNOWN");
                    let mut unknown = item.clone();
                    unknown.as_object_mut().unwrap().remove("current");
                    if host::storage::get(&key)?.is_some_and(|old| old != unknown.to_string()) {
                        host::storage::set(&key, &unknown.to_string())?;
                    }
                    if now().saturating_sub(item["created"].as_u64().unwrap_or_default()) > 86400000
                    {
                        host::storage::delete(&key)?;
                        *item = Value::Null;
                    }
                }
            }
        }
        let list: Vec<_> = records
            .into_iter()
            .filter(|r| !r.is_null())
            .map(public)
            .collect();
        Ok(json!({"records":list}))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use openidea_plugin::{ProcessOutput, mock::MockHost};

    #[test]
    fn expired_and_other_projects_never_restore() {
        let host = MockHost::install().with_capabilities(&["storage", "project.read"]);
        host.set_project_root(Some("/demo"));
        let app = AnyDoor {
            root: "/demo".into(),
            ..Default::default()
        };
        for i in 0..23 {
            let job = json!({"requestId":i.to_string(),"local":true,"state":"REJECTED","seq":4,"created":if i==0 {0}else{now()},"secret":"private"});
            host::storage::set(&format!("{}{i}", app.task_prefix()), &job.to_string()).unwrap();
        }
        host::storage::set("v3-another-1", "{}").unwrap();
        let rows = app
            .tasks(
                &host.invocation().project().unwrap(),
                &json!({"op":"listRecent"}),
            )
            .unwrap();
        assert_eq!(rows["records"].as_array().unwrap().len(), 20);
        assert!(!rows.to_string().contains("private"));
        assert_eq!(host.storage().len(), 21);
        assert!(host.storage().contains_key("v3-another-1"));
    }

    #[test]
    fn closing_panel_blocks_private_results_but_keeps_active_job() {
        let host =
            MockHost::install().with_capabilities(&["storage", "project.read", "process:java"]);
        host.set_project_root(Some("/demo"));
        let app = AnyDoor {
            root: "/demo".into(),
            ..Default::default()
        };
        let job = json!({"requestId":"a","retain":false,"session":"previous","seq":2,"state":"RUNNING","created":now()});
        host::storage::set(&format!("{}a", app.task_prefix()), &job.to_string()).unwrap();
        host.on_process("java", |_, input| {
            let request: Value = serde_json::from_str(input.unwrap()).unwrap();
            assert_eq!(request["op"], "status");
            assert_eq!(request["tasks"][0]["redact"], true);
            assert!(request["tasks"][0]["delete"].is_null());
            Ok(ProcessOutput {
                status: Some(0),
                stdout: json!({"records":[{"requestId":"a","state":"RUNNING","seq":2}]})
                    .to_string(),
                stderr: String::new(),
            })
        });
        let rows = app
            .tasks(
                &host.invocation().project().unwrap(),
                &json!({"op":"clearRecent"}),
            )
            .unwrap();
        assert_eq!(rows["records"][0]["state"], "RUNNING");
        assert_eq!(host.storage().len(), 1);
    }
}

#[cfg(test)]
mod replay {
    use super::*;
    use openidea_plugin::{ProcessOutput, mock::MockHost};

    #[test]
    fn replay_can_only_query_registered_id_and_never_reinvoke() {
        let host =
            MockHost::install().with_capabilities(&["storage", "project.read", "process:java"]);
        host.set_project_root(Some("/demo"));
        let mut app = AnyDoor {
            root: "/demo".into(),
            request: json!({}),
            preview: json!({"session":"test"}),
            ..Default::default()
        };
        let id = app.ticket();
        let job =
            json!({"requestId":id,"state":"RUNNING","seq":2,"created":now(),"secret":"private"});
        host::storage::set(&format!("{}{id}", app.task_prefix()), &job.to_string()).unwrap();
        app.seq += 1;
        host.on_process("java", |_,input| {
            let query:Value=serde_json::from_str(input.unwrap()).unwrap();
            assert_eq!(query["op"],"status");
            assert!(query["content"].is_null());
            let reply=json!({"requestId":query["tasks"][0]["requestId"],"seq":4,"state":"SUCCEEDED","resultText":"42"});
            Ok(ProcessOutput{status:Some(0),stdout:json!({"records":[reply]}).to_string(),stderr:String::new()})
        });
        let request = json!({"op":"submit","ticket":id,"content":"{}"}).to_string();
        let reply = app.respond(&host.invocation(), &request).unwrap();
        assert_eq!(reply["duplicate"], true);
        assert_eq!(reply["resultText"], "42");
        assert!(reply["secret"].is_null());
        let host = host.with_capabilities(&["project.read"]);
        let history = json!({"op":"listRecent","ticket":app.ticket()}).to_string();
        assert!(app.respond(&host.invocation(), &history).is_err());
        assert_eq!(host.process_runs().len(), 1);
    }
}
