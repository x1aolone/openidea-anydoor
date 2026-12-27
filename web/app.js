"use strict";
const params=el("params"),target=el("process"),run=el("run");
const nonce=Math.random().toString(36).slice(2);
let ticket,source,historyData={},targets=[],pending=false,unknown="",timer,poll;
let queue=[],batchResults=[],confirmAction="",resultText="",lastRun=0;
let active="",selected="",latest,records=[],parent="",total=0,invalidated=false,loading=true;
let notice=true,submitted="",draftTimer;
let submitting=false,waitingSince=0,closed=false,bean="",recentOnly=false;
const states={SUBMITTING:"正在核实",ACCEPTED:"已受理",RUNNING:"执行中",SUCCEEDED:"执行成功",FAILED:"业务异常",REJECTED:"未执行",UNKNOWN:"结果未知"};
const signature=s=>s.className+"."+s.methodName+"("+s.types.map((t,i)=>t+" "+s.names[i]).join(", ")+")";
const running=r=>["SUBMITTING","RUNNING","ACCEPTED"].includes(r.state)||r.seq===3;
const same=(a,b)=>a&&b&&a.pid===b.pid&&a.start===b.start&&a.main===b.main;
const currentTarget=()=>targets[Number(target.value||-1)];
const dateText=t=>new Date(t).toLocaleString();
const targetLabel=t=>[t.main,t.module,t.mode,"PID "+t.pid,"JDK "+t.jdk,t.arch,dateText(t.start)].join(" · ");
// message 是给用户的反馈，error 区分异常提示。
function statusText(message,error=false) {
  el("status").textContent=message;
  el("status").hidden=!message;
  el("status").dataset.error=String(error);
  resize(ratio);
}
function lock() {
  pending=submitting||!!active;
  run.disabled=loading||pending||!target.value||recentOnly||schemaBusy||!!schemaError;
  el("runText").textContent=pending?"运行中…":latest?"再次运行":"运行";
  el("jvm").disabled=pending||!targets.length||loading;
  el("refresh").disabled=pending||loading;
  el("batch").disabled=run.disabled;
  el("copy").disabled=!resultText;
}
// op 由控件指定，extra 只传当前操作所需的字段。
function send(op,extra={}) {
  if(!closed) window.openidea.postMessage(JSON.stringify({v:3,op,ticket,nonce,...extra}));
}
function preferences() {send("preferences",{retain:el("retain").checked,ratio});}
function guard(action) {
  return ()=>{try{action();}catch(e){
    statusText(e.message,true);
    if(e.position!==undefined){fold(true);selectIssue(e);}
  }};
}
function template() {
  return Object.fromEntries(source.names.map((name,i) => {
    const type = source.types[i];
    let value = null;
    if (type === "java.lang.String") value = "";
    if (/\[\]$|\.(List|Set|Collection|ArrayList)$/.test(type)) value = [];
    if (/\.(HashMap|Map)$/.test(type)) value = {};
    if (/^(byte|int|long|double|float|short)$/.test(type)) value = 0;
    if (type === "boolean") value = false;
    return [name,value];
  }));
}
let schema=null, schemaBusy=false, schemaError="", generation=0, choice="example", dirty=false, undo=null, issues=[], issueIndex=0;

// data 只来自已验证的 JVM 响应。目标切换时保留手写文本。
function setSchema(data) {
  schemaBusy=false;
  schemaError=data.schemaError||"";
  schema=data.parameterSchema?{kind:"object",root:true,fields:data.parameterSchema.fields}:null;
  el("schemaBar").hidden=!source.names.length&&!schemaError;
  el("suggest").disabled=!schema;
  undo=null;el("undoFill").disabled=true;
  el("pop").hidden=true;
}
function requestSchema(){
  setSchema({});
  schemaBusy=true;
  reportInput();
  send("schema",{index:Number(target.value),generation:++generation});
}
// name 为内置选项或带 group: 前缀的用户组名。
function templateText(name){
  if(name.startsWith("group:"))return historyData[name.slice(6)];
  if(!schema)return JSON.stringify(template(),null,2);
  const raw=sampleValue(schema,name==="empty");
  if(raw.length>65536)return JSON.stringify(template(),null,2);
  const text=parseExact(raw).text;
  return text.length>65536?raw:text;
}
function groups(data) {
  historyData=data.groups||{};
  const list=el("groups");
  list.replaceChildren(new Option("示例参数","example"));
  list.add(new Option("空值模板","empty"));
  if(data.draft||dirty)list.add(new Option("当前草稿","draft"));
  for(const name of Object.keys(historyData))list.add(new Option(name,"group:"+name));
  if(!source)choice=data.draft?"draft":Object.hasOwn(historyData,"上次使用")?"group:上次使用":"example";
  if(choice.startsWith("group:")&&!Object.hasOwn(historyData,choice.slice(6))){
    choice="draft";dirty=true;
    if(!data.draft)list.add(new Option("当前草稿","draft"));
  }
  list.value=choice;
  el("persistent").checked=!!data.persistent;
}
function restore() {
  const name=el("groups").value||"example";
  if(name==="draft"){el("groups").value=choice;return;}
  if(dirty&&!confirmOnce("replace"+name,"将替换编辑中的参数，请再选一次确认")){
    el("groups").value=choice;return;
  }
  const text=templateText(name);
  if(dirty)send("draft",{discard:true});
  clearTimeout(draftTimer);
  choice=name;dirty=false;undo=null;el("undoFill").disabled=true;
  params.value=text;
  params.setSelectionRange(0,0);params.scrollTop=0;
  el("name").value=name.startsWith("group:")?name.slice(6):"";
  sync();reportInput();
  if(source.names.length)params.focus();
  if(!schemaBusy&&!schemaError)statusText("");
}
// node 是参数对象或批量数组的无损词法树。
function inputShape(node){
  return node.object===false?{kind:"array",batch:true,element:schema}:schema;
}
function reportInput(){
  if(!source||(!source.names.length&&!schemaError))return;
  const hint=el("schemaHint"),notes=[],missing=[];
  let message=schemaError||(schemaBusy?"正在核对类型…":!schema?"基础模板 · 选择 JVM 后展开字段":choice==="example"&&!dirty?"示例值，请核对后运行":"");
  issues=[];issueIndex=0;
  if(schema){
    const reason=(f,path)=>{
      if(f.reason)notes.push(path+" "+f.reason);
      if(f.element)reason(f.element,path+"[]");
      for(const [k,v] of Object.entries(f.fields||{}))reason(v,fieldName(path,k));
    };
    reason(schema,"");
    try{
      const tree=parseExact(params.value),shape=inputShape(tree);
      issues=inspectInput(params.value,tree,shape);
      fillFields(tree,shape,"",missing);
    }catch(e){issues=[e];}
    if(missing.length)notes.unshift("可补全 "+missing.length+" 项 · "+missing.slice(0,12).join("、"));
    if(issues.length)notes.unshift(issues[0].message);
  }
  hint.dataset.error=String(!!schemaError||!!issues.length);
  hint.textContent=[message,...notes].filter(Boolean).join(" · ");
  hint.title=[message,...notes,...issues.slice(1).map(e=>e.message)].filter(Boolean).join("\n");
  el("locate").hidden=!issues.length;
  el("locate").textContent="定位错误 "+issues.length;
}
// issue 的位置来自当前 JSON 原文。
function selectIssue(issue){
  const start=issue.position??0;
  params.focus();
  params.setSelectionRange(start,issue.end??start+1);
  params.scrollTop=Math.max(0,(params.value.slice(0,start).split("\n").length-3)*23);
  statusText(issue.message,true);
}
el("locate").onclick=()=>{if(issues.length)selectIssue(issues[issueIndex++%issues.length]);};
// tree 是提交前的完整参数快照。先检查整批，再允许发送第一项。
function checkInput(tree){
  if(schemaBusy||schemaError)throw Error(schemaError||"等待字段加载");
  if(!schema)return;
  const errors=inspectInput(params.value,tree,inputShape(tree));
  if(errors.length)throw Object.assign(Error(errors[0].message),errors[0]);
}
// 使用光标所在的完整 JSON 节点，提供字段说明、缺失键和枚举候选。
function suggest(){
  if(!schema)return;
  const text=params.value,at=params.selectionStart;
  let node=parseExact(text),f=inputShape(node),label="参数";
  for(let depth=0;node.children&&depth<=17;depth++){
    const hit=[...node.children].find(([,v])=>v.keyStart<=at&&at<=v.end);
    if(!hit)break;
    const [k,v]=hit;
    const next=f.element||(f.fields&&Object.hasOwn(f.fields,k)?f.fields[k]:null);
    if(!next)break;
    node=v;f=next;label=k;
  }
  const pop=el("pop");
  pop.replaceChildren();pop.className="assist";pop.hidden=false;
  const header=document.createElement("div");
  header.textContent=[label,f.type,f.doc,f.reason].filter(Boolean).join(" · ");
  pop.append(header);
  const insert=(caption,value)=>{
    pop.append(button(caption,()=>{
      pop.hidden=true;
      if(text!==params.value)return;
      params.setRangeText(value,node.start,node.end,"select");params.oninput();params.focus();
    }));
  };
  if(f.kind==="enum")for(const item of f.choices)insert(item,JSON.stringify(item));
  else if(node.object&&f.fields){
    for(const [k,child] of Object.entries(f.fields)){
      const caption=[k,child.type,child.doc].filter(Boolean).join(" · ");
      if(!node.children.has(k)){
        const before=text.slice(node.start,node.end-1).trimEnd();
        const next=before+(node.children.size?",":"")+JSON.stringify(k)+":"+(privateKey(k)?"null":sampleValue(child))+"}";
        insert("＋ "+caption,parseExact(next).text);
      }else{
        const row=document.createElement("div");row.textContent=caption;pop.append(row);
      }
    }
  }else if(node.raw==="null"&&f.kind!=="unknown"&&!privateKey(label))insert("展开此处示例",parseExact(sampleValue(f)).text);
  const first=pop.querySelector("button");
  if(first)first.focus();
}
el("suggest").onclick=guard(suggest);
function object(text) {
  const tree = parseExact(text);
  if (!tree.object) throw Error("请输入 JSON 对象");
  return tree;
}
function confirmOnce(action,message) {
  if (confirmAction===action) { confirmAction=""; return true; }
  confirmAction=action;
  statusText(message+"，再次点击确认",true);
  return false;
}
// data 为已校验的方法、候选和本地偏好，刷新时保留编辑内容。
function preview(data) {
  const first=!source,old=currentTarget();
  source=data.source;targets=data.targets;
  el("signature").textContent=source.methodName+"()";
  el("signature").title=el("jump").title=signature(source)+"\n"+data.module+" · "+data.path+":"+(data.line+1);
  el("desc").textContent=source.names.map((n,i)=>source.types[i].split(".").pop()+" "+n).join(", ")||"无参";
  el("bean").hidden=!!source.staticAccess;
  if(source.staticAccess){
    el("bean").value="";
    el("desc").textContent=source.staticAccess+" static · "+el("desc").textContent;
  }
  el("desc").title=signature(source);
  target.replaceChildren(new Option("请选择 JVM",""));
  targets.forEach((t,i)=>target.add(new Option(targetLabel(t),String(i))));
  const kept=targets.findIndex(t=>same(t,old));
  if(old&&kept<0) invalidated=true;
  if(kept>=0)target.value=String(kept);
  else if(!invalidated&&targets.length===1)target.value="0";
  generation++;
  setSchema(data);
  if(first){
    params.disabled=false;
    if(data.history?.draft){
      params.value=data.history.draft;dirty=true;
      params.setSelectionRange(0,0);params.scrollTop=0;sync();
    }
    else guard(restore)();
    if(schema&&!data.preferences?.ratio&&params.value.split("\n").length>6)ratio=.62;
    fold(!!source.names.length);
    if(source.names.length) params.focus();
  }
  if(!first&&!dirty&&target.value&&targets.length===1&&["empty","example"].includes(choice))guard(restore)();
  if(target.value&&targets.length>1)requestSchema();
  reportInput();
  el("refresh").dataset.busy="false";
  statusText(invalidated?"旧进程已退出或失效，请核对启动时间并重新选择"+(!targets.length?"。"+data.diagnostics.join("。"):""):!targets.length?data.diagnostics.join("。"):!target.value?"多个实例，请核对 PID 和启动时间":"",!target.value);
  updateTarget();
  refreshList();
}
function updateTarget(){
  const t=currentTarget();
  el("app").textContent=t?t.main.split(".").pop():invalidated?"进程已退出":"请选择 JVM";
  el("jvm").title=t?targetLabel(t):"未匹配实例";
  el("dot").hidden=el("mode").hidden=!t;
  el("dot").title="上次扫描匹配到该进程";
  el("mode").textContent=t?.mode||"";
  el("pid").textContent=t?"PID "+t.pid+" · JDK "+String(t.jdk).split(".")[0]:"";
  lock();
}
// label 为控件文字，action 为键盘和鼠标共用的操作。
function button(label,action){
  const b=document.createElement("button");
  b.textContent=label;b.onclick=action;return b;
}
el("jvm").onclick=()=>{
  const pop=el("pop");
  pop.className="";pop.replaceChildren();pop.hidden=false;
  targets.forEach((t,i)=>pop.append(button(targetLabel(t),()=>{
    target.value=String(i);pop.hidden=true;target.onchange();
  })));
  pop.firstChild.focus();
};
target.onchange=()=>{
  invalidated=false;confirmAction="";selected="";latest=null;unknown="";resultText="";
  el("info").title="请求详情";el("pop").hidden=true;el("pop").replaceChildren();
  batchResults=[];total=0;
  render();statusText("");el("state").textContent=el("cost").textContent="";
  if(target.value)requestSchema();
  updateTarget();refreshList();
};
// content 从已校验的单次输入或串行快照中取出。
function submit(content){
  object(content);
  submitted=content;lastRun=waitingSince=Date.now();
  active=selected=ticket;submitting=true;
  el("settingsPane").hidden=true;
  lock();clearTimeout(poll);
  el("state").textContent=resultText?"正在提交 · 上次结果":"正在提交";
  el("cost").textContent="";
  statusText("关闭窗口不会中止已开始的调用，可从最近调用查看。");
  send("submit",{index:Number(target.value),content,bean,persistent:el("persistent").checked,retain:el("retain").checked,
    total:total||undefined,parent,position:total-queue.length});
  timer=setTimeout(()=>{
    queue=[];unknown=active;submitting=false;active="";
    statusText("结果未知，可能已执行，切勿重发 · "+unknown,true);
    lock();refreshList();
  },15000);
}
run.onclick=guard(()=>{
  if(pending||loading||!target.value||Date.now()-lastRun<450)return;
  const uncertain=records.find(r=>!r.verified&&r.state==="UNKNOWN"&&r.current&&same(currentTarget(),r.target));
  if(uncertain)unknown=uncertain.requestId;
  if(unknown&&!confirmOnce("unknown"+unknown,"上次可能已执行，请先核对编号 "+unknown))return;
  queue=[];batchResults=[];total=0;parent="";bean=el("bean").value.trim();
  checkInput(object(params.value));
  submit(params.value);
});
el("batch").onclick=guard(()=>{
  if(pending||!target.value||unknown||records.some(r=>r.current&&same(currentTarget(),r.target)&&!r.verified&&r.state==="UNKNOWN"))throw Error("请先确认目标和上次结果");
  const parsed=parseExact(params.value);
  if(parsed.object!==false||!parsed.children.size||parsed.children.size>5)throw Error("批量需要 1 至 5 个参数对象组成的数组");
  checkInput(parsed);
  const items=[...parsed.children.values()].map(v=>{
    if(v.text.length>65536)throw Error("单项格式化后超过 64K 字符");
    return object(v.text).text;
  });
  bean=el("bean").value.trim();
  if(!confirmOnce("batch"+ticket+target.value+params.value+bean,"将串行调用 "+items.length+" 次，异常即停"))return;
  batchResults=[];queue=items;total=items.length;parent=ticket;submit(queue.shift());
});
el("settings").onclick=()=>{el("settingsPane").hidden=!el("settingsPane").hidden;};
el("groups").onchange=guard(restore);
params.oninput=()=>{
  confirmAction="";dirty=true;
  if(choice!=="draft"){
    choice="draft";groups({groups:historyData,persistent:el("persistent").checked});
  }
  sync();reportInput();clearTimeout(draftTimer);
  draftTimer=setTimeout(()=>{
    if(!pending&&!loading){
      try{object(params.value);send("draft",{content:params.value});}catch{/* 不缓存尚未完成的 JSON。 */}
    }
  },350);
};
el("refresh").onclick=()=>{loading=true;lock();el("refresh").dataset.busy="true";send("refresh");};
el("jump").onclick=()=>send("jump");
el("format").onclick=guard(()=>{params.value=parseExact(params.value).text;sync();reportInput();params.focus();});
el("complete").onclick=guard(()=>{
  if(schema){
    const tree=parseExact(params.value.trim()||"{}"),missing=[];
    const next=parseExact(fillFields(tree,inputShape(tree),"",missing)).text;
    if(!missing.length)return statusText("没有缺失字段，已有 null 保持原样");
    if(next.length>65536)throw Error("补全后超过 64K，已保留原文");
    undo={before:params.value,after:next};
    el("undoFill").disabled=false;params.value=next;params.oninput();fold(true);
    return statusText("已补全 "+missing.length+" 项，原有值已保留");
  }
  const parsed=object(params.value.trim() || "{}");
  const missing=Object.entries(template()).filter(([k])=>!parsed.children.has(k));
  const pairs=[...parsed.children].map(([k,v])=>JSON.stringify(k)+":"+v.text);
  for (const [k,v] of missing) pairs.push(JSON.stringify(k)+":"+JSON.stringify(v));
  params.value=parseExact("{"+pairs.join(",")+"}").text;
  sync();fold(true);params.focus();
});
el("undoFill").onclick=()=>{
  if(!undo||params.value!==undo.after)return statusText("原文已变化，未覆盖当前输入",true);
  params.value=undo.before;undo=null;el("undoFill").disabled=true;params.oninput();
};
el("persistent").onchange=()=>send("persist",{persistent:el("persistent").checked});
el("save").onclick=guard(()=>send("save",{content:object(params.value).text,group:el("name").value.trim(),persistent:el("persistent").checked}));
el("delete").onclick=()=>send("delete",{group:el("groups").value.startsWith("group:")?el("groups").value.slice(6):""});
el("clear").onclick=()=>{if(confirmOnce("clear","清空当前项目所有已保存参数组")) send("clear");};
el("export").onclick=guard(()=>{
  const content=object(params.value).text;
  if(confirmOnce("export"+content,"请检查参数中没有个人或敏感数据，将复制到剪贴板")) send("copy",{content,share:true});
});
el("import").onclick=()=>{fold(true);el("settingsPane").hidden=true;params.focus();params.select();statusText("按 ⌘V 粘贴分享的 JSON，检查后点击保存组。不会自动执行。");};
el("copy").onclick=()=>send("copy",{content:mode===3?traceLines.join("\n"):resultText});
function refreshList(){
  clearTimeout(poll);
  if(!submitting)send("listRecent",{requestId:selected||records.find(r=>r.current&&same(r.target,currentTarget()))?.requestId});
}
// r 是原目标的不可变快照。
function describe(r){
  return [signature(r.source),r.module,r.path+":"+(r.line+1),targetLabel(r.target),dateText(r.created),
    "请求编号 "+r.requestId, r.durationMs!=null?"业务耗时 "+r.durationMs+" ms":"",
    "本地等待 "+((r.updated||Date.now())-r.created)+" ms",r.parent?"批次 "+r.parent+" · "+r.position+"/"+r.total:""].filter(Boolean).join("\n");
}
el("info").onclick=()=>{
  const pop=el("pop");pop.className="info";pop.hidden=false;
  pop.textContent=latest?describe(latest):"尚无调用记录";
  if(latest)pop.append(button("复制请求编号",()=>send("copy",{content:latest.requestId})));
  if(mode===1) for(const open of [true,false])pop.append(button(open?"全部展开":"全部折叠",()=>{
    for(const d of document.querySelectorAll("#tree details"))d.open=open;
    pop.hidden=true;
  }));
};
function showRecords(){
  const list=el("records");list.replaceChildren();
  if(!records.length)list.textContent="暂无调用记录";
  for(const r of records) {
    const row=document.createElement("div");row.className="row";
    const group=r.parent?records.filter(x=>x.parent===r.parent):[];
    const progress=r.parent?"\n批次 "+r.position+"/"+r.total+" · 已结束 "+group.filter(x=>x.seq===4).length+
      " · 进行中 "+group.filter(running).length+" · 未提交 "+(r.total-Math.max(...group.map(x=>x.position))):"";
    const open=button(r.source.methodName+"("+r.source.types.map(t=>t.split(".").pop()).join(", ")+") · "+states[r.state]+" · PID "+r.target.pid+"\n"+dateText(r.created)+progress,()=>{
      if(active&&active!==r.requestId)return statusText("当前调用仍在执行，请稍后查看其他记录");
      selected=r.requestId;el("drawer").hidden=true;batchResults=[];total=0;refreshList();
    });
    open.title=describe(r);
    open.disabled=!!active&&active!==r.requestId;
    const action=r.state==="UNKNOWN"?(r.verified?"已核实":"我已核实"):running(r)?"隐藏结果":"删除";
    const forget=button(action,()=>{
      if(r.state==="UNKNOWN"&&forget.textContent!=="确认核实"){forget.textContent="确认核实";return;}
      send("forget",{requestId:r.requestId});
    });
    forget.disabled=!!r.verified&&r.state==="UNKNOWN";
    row.append(open,forget);
    list.append(row);
  }
}
el("recent").onclick=()=>{el("drawer").hidden=false;showRecords();refreshList();};
el("back").onclick=()=>{el("drawer").hidden=true;};
el("retain").onchange=preferences;
el("clearRecent").onclick=()=>{
  if(confirmOnce("clearRecent","清空已结束的记录，活动调用仍会继续"))send("clearRecent");
};
// r 为当前选中回执，同编号的较旧状态不可覆盖新结果。
function display(r){
  if(latest?.requestId===r.requestId && r.seq<latest.seq && r.state!=="UNKNOWN")return;
  const own=r.requestId===active;
  const previousId=latest?.requestId;
  latest=r;selected=r.requestId;
  if(recentOnly)el("signature").textContent=r.source.methodName+"()";
  const other=!r.current&&!own||!same(r.target,currentTarget());
  if(previousId!==r.requestId&&running(r)&&!own){resultText="";render();}
  const origin=other?r.source.methodName+"() · PID "+r.target.pid+" · "+dateText(r.target.start):"";
  el("info").title=describe(r);
  el("state").dataset.error=String(!!r.error||!!r.exception||!!r.displayError||r.state==="UNKNOWN");
  if(running(r)&&r.state!=="UNKNOWN"){
    if(!other)active=r.requestId;
    waitingSince=r.created;
    el("state").textContent=states[r.state]+(resultText?" · 上次结果":"");
    statusText((origin?origin+" · ":"")+"关闭窗口不会中止已开始的调用，可从最近调用查看。");
    lock();return;
  }
  if(own)active="";
  if(r.error?.includes("目标已退出")){invalidated=true;target.value="";updateTarget();}
  unknown=r.state==="UNKNOWN"&&!r.verified?r.requestId:"";
  if(unknown||r.state==="REJECTED")queue=[];
  el("state").textContent=(r.displayError?"展示失败":states[r.state])+
    (r.returnKind&&r.returnKind!=="value"?" · "+r.returnKind:"")+(r.expired?" · 结果已过期":"");
  el("cost").textContent=r.durationMs==null?"":r.durationMs+" ms";
  const value=r.exception?JSON.stringify({exception:r.exception,stack:r.stack}):r.resultText||"";
  if(own&&total&&value)batchResults.push(value);
  if(r.expired)batchResults=[];
  resultText=total&&batchResults.length>1?"["+batchResults.join(",")+"]":value;
  if(resultText.length>65536)resultText=JSON.stringify("批量内容过长，请逐条查看最近调用");
  if(previousId!==r.requestId){expanded.clear();el("search").value="";}
  setTrace(r);
  guard(render)();
  statusText([invalidated?"旧进程已退出或失效，请重新选择":"",origin,unknown?"结果未知，可能已执行，请先核对控制台":"",r.error,r.displayError,r.warning,
    (unknown||r.error||r.displayError)?r.requestId:""].filter(Boolean).join(" · "),!!(unknown||r.error||r.exception||r.displayError));
  if(r.error&&own&&params.value===submitted){
    const key=r.error.split(/[ .[]/)[0],i=params.value.indexOf(JSON.stringify(key));
    if(i>=0)params.setSelectionRange(i,i+key.length+2);
  }
  lock();
  if(own&&queue.length&&r.state==="SUCCEEDED"&&!r.displayError&&!closed)submit(queue.shift());
  else if(own)queue=[];
}
// rows 仅来自当前项目，旧任务绝不触发自动提交。
function reconcile(rows){
  loading=false;
  records=rows;showRecords();
  const match=selected?rows.find(r=>r.requestId===selected):rows.find(r=>r.current&&same(r.target,currentTarget()));
  if(match&&!submitting){
    const firstRestore=!selected;
    display(match);
    if(firstRestore&&match.seq===4&&!match.resultText&&!match.expired&&(match.returnKind==="value"||match.exception&&!match.stack))refreshList();
  }
  else if(selected&&!match&&!submitting){
    if(active){unknown=active;queue=[];active="";statusText("结果未知，请核对控制台 · "+unknown,true);}
    else {latest=null;selected="";resultText="";el("info").title="请求详情";el("pop").hidden=true;render();el("state").textContent=el("cost").textContent="";}
  }
  const n=rows.filter(running).length;
  el("hint").textContent=n?n+" 项执行中":notice?"可能修改数据 · 脱敏结果保留 15 分钟，可在最近调用关闭":"本地调用 · 可能修改数据";
  lock();
  if(!submitting&&(n||match?.state==="UNKNOWN"&&!match.verified&&Date.now()-match.created<3600000)){
    clearTimeout(poll);
    poll=setTimeout(refreshList,Date.now()-waitingSince<8000?1000:4000);
  }
}
document.addEventListener("pointerdown",e=>{
  for(const id of ["pop","settingsPane"])if(!el(id).contains(e.target)&&!el("settings").contains(e.target))el(id).hidden=true;
});
document.addEventListener("keydown",e=>{
  if(e.isComposing||e.keyCode===229)return;
  const key=e.key.toLowerCase();
  if(e.target===params&&e.altKey&&(e.code==="Slash"||key==="/")){e.preventDefault();el("suggest").click();return;}
  if(el("pop").className==="assist"&&!el("pop").hidden&&["arrowup","arrowdown"].includes(key)){
    const buttons=[...el("pop").querySelectorAll("button")];
    e.preventDefault();buttons[(buttons.indexOf(e.target)+(key==="arrowup"?-1:1)+buttons.length)%buttons.length]?.focus();return;
  }
  if(key==="escape"){
    e.preventDefault();e.stopPropagation();
    for(const id of ["pop","drawer","settingsPane","find"])if(!el(id).hidden){
      if(id==="find")el("exitSearch").click();else el(id).hidden=true;
      if(id==="pop"&&el(id).className==="assist")params.focus();
      return;
    }
    closed=true;queue=[];window.openidea.dialog.close();return;
  }
  if(e.target===el("search")&&key==="enter"&&!e.metaKey){e.preventDefault();moveHit(e.shiftKey?-1:1);return;}
  if(e.target===params&&key==="tab"&&!e.shiftKey){
    e.preventDefault();params.setRangeText("  ",params.selectionStart,params.selectionEnd,"end");params.oninput();return;
  }
  if(!(e.metaKey||e.ctrlKey))return;
  const id=key==="enter"?"run":key==="f"?"findButton":(key==="l"||e.code==="KeyL")&&e.altKey?"format":"";
  if(id){e.preventDefault();if(!e.repeat&&el("drawer").hidden)el(id).click();}
});
window.onpagehide=()=>{closed=true;queue=[];clearTimeout(poll);};
window.openidea.onMessage(text=>{
  const r=JSON.parse(text);
  if(closed||r.nonce!==nonce)return;
  if(r.op==="draft")return;
  if(r.op==="schema"){
    if(r.generation!==generation)return;
    setSchema(r.error?{schemaError:r.error}:r);
    if(!dirty&&["empty","example"].includes(choice))guard(restore)();
    reportInput();lock();return;
  }
  if(r.op==="heartbeat"){
    if(r.error){loading=true;lock();statusText(r.error,true);}
    return;
  }
  if(r.ticket)ticket=r.ticket;
  if(r.history)groups(r.history);
  if(r.preferences){
    ratio=r.preferences.ratio||1/3;
    el("retain").checked=r.preferences.retain!==false;
    notice=r.preferences.retain===undefined;
  }
  if(r.source&&r.targets)return preview(r);
  if(r.recent){
    recentOnly=true;
    for(const id of ["meta","argbar","jump","run"])el(id).hidden=true;
    fold(false);el("signature").textContent="最近调用";el("recent").click();return;
  }
  if(r.op==="submit"){
    if(r.duplicate&&r.requestId!==active)return;
    clearTimeout(timer);submitting=false;
    if(!r.requestId){active="";selected="";queue=[];lock();el("state").textContent=resultText?"未提交 · 上次结果":"未提交";return statusText(r.error||"未提交",true);}
    if(r.requestId!==selected)return;
    if(r.duplicate)queue=[];
    r.current=true;
    display(r);
    if(!submitting){clearTimeout(poll);poll=setTimeout(refreshList,500);}
    return;
  }
  if(r.error){
    loading=false;el("refresh").dataset.busy="false";lock();
    if(active){queue=[];statusText("结果未知，请核对原请求 · "+active,true);poll=setTimeout(refreshList,4000);return;}
    return statusText(r.error,true);
  }
  if(r.records){
    if(["forget","clearRecent"].includes(r.op)){selected=active;refreshList();return;}
    reconcile(r.records);return;
  }
  if(r.saved)statusText(r.message||"已更新");
});
setupDisplay();
setInterval(()=>{if(active)el("cost").textContent="等待 "+Math.floor((Date.now()-waitingSince)/1000)+" s";},1000);
// 面板存活期间每两分钟向宿主报告一次，不启动 Java，不轮询已结束的调用。
setInterval(()=>{if(!closed&&ticket&&!pending)send("heartbeat");},120000);
send("ready");
