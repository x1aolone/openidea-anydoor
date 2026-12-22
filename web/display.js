"use strict";
const el = id => document.getElementById(id);
let mode=0, ratio=1/3, hit=0, matches=[], expanded=new Map();

// text 是原始 JSON，所有用户内容都用文本节点输出。
function paint(parent,text) {
  const tokens=/"(?:\\.|[^"\\])*"(?=\s*:)|"(?:\\.|[^"\\])*"|-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?|true|false|null/g;
  let offset=0;
  for(const match of text.matchAll(tokens)) {
    parent.append(text.slice(offset,match.index));
    const span=document.createElement("span"), word=match[0];
    offset=match.index+word.length;
    span.className=word.startsWith('"') ? (/^\s*:/.test(text.slice(offset))?"key":"str") : /^[-0-9]/.test(word)?"num":"lit";
    span.textContent=word;
    parent.append(span);
  }
  parent.append(text.slice(offset));
}
function sync() {
  const overlay=el("overlay");
  overlay.replaceChildren();
  paint(overlay,params.value+"\n");
  el("numbers").textContent=params.value.split("\n").map((_,i)=>i+1).join("\n");
  params.onscroll();
}
// open 决定是否显示参数，分隔条按可用高度计算。
function fold(open) {
  el("fold").setAttribute("aria-expanded",String(open));
  el("edit").hidden=el("divider").hidden=!open;
  resize(ratio);
}
function resize(value) {
  ratio=Math.max(.1,Math.min(.8,value));
  const room=Math.max(60,window.innerHeight-el("edit").offsetTop-142);
  el("edit").style.height=Math.max(56,Math.min(room-55,room*ratio))+"px";
  el("divider").setAttribute("aria-valuenow",String(Math.round(ratio*100)));
}
// node 为词法树节点，path 作为折叠记忆键，key 为显示名称，parent 为容器。
function branch(node,path,key,parent) {
  const label=key===null?"":key+": ";
  if(!node.children?.size) {
    const row=document.createElement("div");
    row.append(label);
    paint(row,node.text);
    parent.append(row);
    return;
  }
  const details=document.createElement("details"), title=document.createElement("summary");
  title.textContent=label+(node.object?"对象":"数组")+" · "+node.children.size;
  const id=JSON.stringify(path);
  details.open=expanded.get(id)??path.length<2;
  details.ontoggle=()=>{if(!el("search").value && details.isConnected) expanded.set(id,details.open);};
  details.append(title);parent.append(details);
  for(const [k,v] of node.children) branch(v,[...path,k],k,details);
}
let traceLines=[], traceId="";
// r 是当前回执，旧版回执只包含未加 at 前缀的栈帧。
function setTrace(r) {
  const lines=r.exception&&!r.expired&&r.stack?.length?r.stack:[];
  const id=lines.length?r.requestId:"";
  if(id&&traceId!==id){
    mode=3;
    el("pane").scrollTop=el("pane").scrollLeft=0;
  }
  traceId=id;
  traceLines=!id?[]:lines[0].startsWith(r.exception)?lines:[r.exception,...lines.map(line=>"    at "+line)];
}
// root 为结果容器，框架帧按连续区间折叠，保持原始调用顺序。
function showTrace(root) {
  let group;
  for(const line of traceLines){
    const framework=/^    at (?:[\w.@-]+\/)?(?:java\.|javax\.|jdk\.|sun\.|anydoor\.|org\.springframework\.|com\.sun\.proxy\.)/.test(line);
    if(framework&&!group){
      group=document.createElement("details");
      const title=document.createElement("summary");
      title.textContent="框架调用栈";
      group.append(title);
      root.append(group);
    }
    if(!framework)group=null;
    const row=document.createElement("div");
    row.className=line.startsWith("    ")?"traceFrame":"traceError";
    row.textContent=line;
    (group||root).append(row);
  }
}
function render() {
  if(!resultText){traceLines=[];traceId="";}
  if(!traceId&&mode===3)mode=0;
  el("traceTab").hidden=!traceId;
  el("copy").title=mode===3?"复制异常":"复制结果";
  document.querySelectorAll(".tabs button").forEach((b,i)=>b.classList.toggle("on",i===mode));
  el("code").className=mode===3?"trace":"";
  el("tree").replaceChildren();
  el("code").replaceChildren();
  matches=[];hit=0;el("count").textContent="";
  const root=el(mode===1?"tree":"code");
  el("tree").hidden=mode!==1;el("code").hidden=mode===1;
  if(!resultText) return;
  const parsed=parseExact(resultText);
  if(mode===3) showTrace(root);
  else if(mode===1) branch(parsed,[],null,root);
  else (mode===0?parsed.text:resultText).split("\n").forEach((line,i)=>{
    const row=document.createElement("div"), n=document.createElement("span");
    row.className="line";n.className="ln";n.textContent=i+1;row.append(n);
    if(mode===0) paint(row,line); else row.append(line);
    root.append(row);
  });
  const query=el("search").value.toLowerCase();
  if(!query) return;
  const walker=document.createTreeWalker(root,4);
  const nodes=[];
  while(walker.nextNode()) if(walker.currentNode.parentElement.className!=="ln") nodes.push(walker.currentNode);
  for(const node of nodes) {
    let start=0;
    const text=node.data,lower=text.toLowerCase(),parts=[];
    for(let i=lower.indexOf(query);i>=0;i=lower.indexOf(query,start)) {
      const mark=document.createElement("mark");
      mark.textContent=text.slice(i,i+query.length);
      parts.push(text.slice(start,i),mark);matches.push(mark);
      start=i+query.length;
      for(let d=node.parentElement.closest("details");d;d=d.parentElement.closest("details")) d.open=true;
    }
    if(start) node.replaceWith(...parts,text.slice(start));
  }
  moveHit(0);
}
// delta 为搜索方向。
function moveHit(delta) {
  if(!matches.length) {el("count").textContent="0 / 0";return;}
  matches[hit].className="";
  hit=(hit+delta+matches.length)%matches.length;
  matches[hit].className="current";
  matches[hit].scrollIntoView({block:"center",inline:"nearest"});
  el("count").textContent=(hit+1)+" / "+matches.length;
}
function setupDisplay() {
  const divider=el("divider");
  params.onscroll=()=>{
    el("overlay").scrollTo(params.scrollLeft,params.scrollTop);
    el("numbers").scrollTop=params.scrollTop;
  };
  divider.onpointerdown=e=>divider.setPointerCapture(e.pointerId);
  divider.onpointermove=e=>{
    if(!divider.hasPointerCapture(e.pointerId)) return;
    const y=el("edit").offsetTop;
    resize((e.clientY-y)/Math.max(60,window.innerHeight-y-142));
  };
  divider.onpointerup=preferences;
  divider.onkeydown=e=>{
    if(["ArrowDown","ArrowUp"].includes(e.key)){
      e.preventDefault();resize(ratio+(e.key==="ArrowUp"?-.04:.04));preferences();
    }
  };
  window.onresize=()=>resize(ratio);
  el("fold").onclick=()=>fold(el("edit").hidden);
  document.querySelectorAll(".tabs button").forEach((b,i)=>b.onclick=()=>{
    mode=i;render();
  });
  el("findButton").onclick=()=>{el("find").hidden=false;el("search").focus();};
  el("exitSearch").onclick=()=>{el("find").hidden=true;el("search").value="";render();};
  el("search").oninput=render;
  el("next").onclick=()=>moveHit(1);
}
