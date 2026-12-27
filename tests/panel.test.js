const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const fs = require("node:fs");
const parseExact = require("../web/json");

// 独立运行实际页面脚本，用内存消息代替宿主，不发起 JVM 调用。
function panel() {
  const fields = new Map(), messages = [];
  let receive, timeout, keyboard;
  class Field {
    constructor() { this.style={};this.hidden=true;this.dataset = {}; this.value = ""; this.childNodes = []; }
    replaceChildren(...items) { this.childNodes = items; this.value = ""; }
    add(item) { this.childNodes.push(item); }
    append(item) { this.childNodes.push(item); }
    focus() {}
    setAttribute() {}
    setSelectionRange() {}
    scrollTo() {}
    click() { if (!this.disabled) this.onclick(); }
  }
  const field = id => {
    if (!fields.has(id)) fields.set(id,new Field());
    return fields.get(id);
  };
  const document = {
    getElementById:field, createElement:()=>new Field(), querySelectorAll:()=>[],
    addEventListener:(_,listener)=>{ keyboard=listener; }
  };
  const window = {openidea:{onMessage:fn=>{receive=fn;},postMessage:t=>messages.push(JSON.parse(t))}};
  vm.runInNewContext(fs.readFileSync("web/parameters.js","utf8")+"\n"+fs.readFileSync("web/display.js","utf8")+"\n"+fs.readFileSync("web/app.js","utf8"), {
    document,window,parseExact,Option:class {constructor(name,value){this.value=value;}},
    setTimeout:fn=>{timeout=fn;},clearTimeout(){},setInterval(){}
  });
  const post=obj=>receive(JSON.stringify({nonce:messages[0].nonce,...obj}));
  const reply=obj=>{
    const last=messages.at(-1);
    if(last.op==="submit"){
      const state=obj.state==="exception"?"FAILED":obj.error?"REJECTED":"SUCCEEDED";
      post({...obj,op:"submit",seq:4,state,source:{className:"Demo",methodName:"lookup",types:["java.lang.Long"],names:["id"]},requestId:last.ticket,target:{pid:1,main:"Demo",start:"2026-01-01"}});
    }else post(obj);
    if(messages.at(-1).op==="listRecent"){
      messages.pop();post({records:[]});
    }
  };
  const show = (pids,history={})=>reply({source:{className:"Demo",methodName:"lookup",types:["java.lang.Long"],names:["id"]},
    ticket:"first",targets:pids.map(pid=>({pid,main:"Demo",start:"2026-01-01"})),history,diagnostics:["没有候选"]});
  return {field,messages,show,reply,post,window,expire:()=>timeout(),enter:()=>keyboard({metaKey:true,key:"Enter",preventDefault(){}})};
}

test("自动选择、长整数、连按与窗口内重试",()=>{
  const {field,messages,show,reply,enter}=panel();
  show([1]);
  assert.equal(field("process").value,"0");
  assert.equal(JSON.parse(field("params").value).id,null);
  field("params").value='{"id":9223372036854775807}';
  field("format").click();
  enter();enter();
  assert.equal(messages.filter(m=>m.op==="submit").length,1);
  assert.ok(messages.at(-1).content.includes("9223372036854775807"));
  reply({ticket:"second",error:"参数不符"});
  assert.equal(field("run").disabled,false);
});
test("刷新后进程变更不自动切换、不丢参数",()=>{
  const {show,field}=panel();
  show([1,2]);
  assert.equal(field("process").value,"");
  field("process").value="1";
  field("params").value='{"id":9}';
  show([3]);
  assert.equal(field("process").value,"");
  assert.equal(field("params").value,'{"id":9}');
});
test("批量有上限、二次确认且异常即停",()=>{
  const {field,show,reply,messages}=panel();
  show([1]);
  field("params").value='[{},{},{},{},{},{}]';
  field("batch").click();
  assert.equal(messages.length,1);
  field("params").value='[{"id":1},{"id":2},{"id":3}]';
  field("batch").click();
  assert.match(field("status").textContent,/3 次/);
  field("batch").click();
  assert.equal(messages.length,2);
  reply({ticket:"next",state:"success",resultText:"1"});
  assert.equal(messages.at(-1).ticket,"next");
  reply({ticket:"last",state:"exception",exception:"示例异常",stack:[]});
  assert.equal(messages.length,3);
});
test("超时后不继续批量，保留未知状态",()=>{
  const {field,show,reply,messages,expire}=panel();
  show([1]);
  field("params").value='[{},{}]';
  field("batch").click();field("batch").click();expire();
  assert.match(field("status").textContent,/未知/);
  assert.equal(messages.at(-1).op,"listRecent");
  assert.equal(messages.filter(m=>m.op==="submit").length,1);
  assert.match(field("status").textContent,/first/);
});
test("五项批量第二次执行时关闭，原任务不会触发剩余提交",()=>{
  const {field,show,reply,post,messages,window}=panel();
  show([1]);
  field("params").value="[{}, {}, {}, {}, {}]";
  field("batch").click();field("batch").click();
  reply({ticket:"next",state:"success",resultText:"1"});
  assert.equal(messages.at(-1).position,2);
  assert.equal(messages.at(-1).parent,"first");
  window.onpagehide();
  post({op:"submit",requestId:"next",ticket:"third",state:"SUCCEEDED",seq:4,resultText:"2"});
  assert.equal(messages.filter(m=>m.op==="submit").length,2);
});
test("旧页面回执与连续刷新都不能自动切换失效目标",()=>{
  const {field,show,post}=panel();
  show([1]);show([2]);show([2]);
  assert.equal(field("process").value,"");
  post({nonce:"older",ticket:"old",source:{methodName:"旧请求"}});
  assert.equal(field("signature").textContent,"lookup()");
});
test("从未知恢复为迟到终态，不能覆盖另一编号或重新提交",()=>{
  const {field,show,post,messages}=panel();
  show([1]);
  const record={requestId:"first",source:{className:"Demo",methodName:"lookup",types:["java.lang.Long"],names:["id"]},target:{pid:1,main:"Demo",start:"2026-01-01"},current:true};
  field("run").click();
  post({...record,op:"submit",ticket:"second",state:"UNKNOWN",seq:0});
  assert.match(field("status").textContent,/未知/);
  post({records:[{...record,state:"SUCCEEDED",seq:4,resultText:"7"}]});
  assert.match(field("state").textContent,/执行成功/);
  post({records:[{...record,requestId:"other",state:"FAILED",seq:4},{...record,state:"RUNNING",seq:2}]});
  assert.match(field("state").textContent,/执行成功/);
  assert.equal(messages.filter(m=>m.op==="submit").length,1);
});

test("旧版异常恢复为 Java 栈，过期后不再保留复制内容",()=>{
  const {field,show,reply,messages,enter,post}=panel();
  show([1]);
  field("params").value='{"id":1}';
  enter();
  const requestId=messages.at(-1).ticket;
  reply({ticket:"next",state:"exception",exception:"java.lang.RuntimeException",stack:["demo.Service.run(Service.java:87)"]});
  assert.equal(field("traceTab").hidden,false);
  field("copy").click();
  assert.equal(messages.at(-1).content,"java.lang.RuntimeException\n    at demo.Service.run(Service.java:87)");
  post({records:[{requestId,state:"FAILED",exception:"java.lang.RuntimeException",expired:true,seq:4,
    source:{methodName:"lookup",types:[],names:[]},target:{pid:1,main:"Demo",start:"2026-01-01"}}]});
  assert.equal(field("traceTab").hidden,true);
  field("copy").click();
  assert.doesNotMatch(messages.at(-1).content,/Service.java/);
});

test("静态方法标记访问级别并隐藏 Bean 参数",()=>{
  const {field,post}=panel();
  post({source:{className:"Tool",methodName:"format",types:["java.lang.String"],names:["value"],staticAccess:"private"},
    ticket:"first",targets:[{pid:1,main:"Demo",start:"2026-01-01"}],history:{},diagnostics:[]});
  assert.match(field("desc").textContent,/private static/);
  assert.equal(field("bean").hidden,true);
  assert.equal(field("signature").textContent,"format()");
});

const dtoSchema={fields:{row:{type:"Row",kind:"object",fields:{id:{type:"java.lang.Long",kind:"scalar"},name:{type:"java.lang.String",kind:"scalar"}}}}};
const dtoPreview={source:{className:"Demo",methodName:"save",names:["row"],types:["demo.Row"]},targets:[{pid:1,main:"Test",start:"1"}],ticket:"first",history:{},parameterSchema:dtoSchema};
test("示例和空值可切换，历史优先且补全可撤销",()=>{
  const {reply,field}=panel();
  reply({...dtoPreview,history:{groups:{"上次使用":'{"row":{"id":9223372036854775807}}'}}});
  const before=field("params").value;
  assert.match(before,/9223372036854775807/);
  assert.match(field("schemaHint").textContent,/row.name/);
  field("complete").click();
  assert.match(field("params").value,/9223372036854775807/);
  assert.match(field("params").value,/name/);
  field("undoFill").click();
  assert.equal(field("params").value,before);
  field("groups").value="empty";field("groups").onchange();
  assert.equal(field("params").value,before);
  field("groups").value="empty";field("groups").onchange();
  assert.equal(JSON.parse(field("params").value).row.id,null);
});
test("批量第二项类型错误时整批零提交",()=>{
  const {reply,field,messages}=panel();
  reply(dtoPreview);
  field("params").value='[{"row":null},{"row":{"id":"abc"}}]';
  field("batch").click();field("batch").click();
  assert.match(field("status").textContent,/\[1\]\.row.id/);
  assert.equal(messages.filter(m=>m.op==="submit").length,0);
});
test("迟到的 JVM 模板不能覆盖草稿",()=>{
  const {reply,field,post,messages}=panel();
  const draft='{"row":{"id":37}}';
  reply({...dtoPreview,history:{draft},parameterSchema:null,targets:[...dtoPreview.targets,{pid:2,main:"Test",start:"2"}]});
  field("process").value="1";field("process").onchange();
  const request=messages.find(m=>m.op==="schema");
  post({op:"schema",generation:request.generation-1,schemaError:"旧请求"});
  assert.doesNotMatch(field("schemaHint").textContent,/旧请求/);
  post({op:"schema",generation:request.generation,parameterSchema:dtoSchema});
  assert.equal(field("params").value,draft);
  assert.match(field("schemaHint").textContent,/row.name/);
});
