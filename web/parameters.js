"use strict";
// 只拼接 JSON 词法原文。已有的数值绝不经过 Number 往返。
const privateKey=k=>/pass|token|secret|credential|auth|cookie|api[_-]?key|private[_-]?key|bearer|phone|mobile|email|密码|身份证|密钥/i.test(k);
const integerBits={byte:8,Byte:8,short:16,Short:16,int:32,Integer:32,long:64,Long:64};
const primitive=t=>/^(boolean|char|byte|short|int|long|float|double)$/.test(t);
const fieldName=(path,k)=>/^[\w$]+$/.test(k)?(path?path+".":"")+k:path+"["+JSON.stringify(k)+"]";
const shortType=f=>f.type?.split(".").pop();

// f 是编译类型，empty 选择空值模板。顶层参数必须保留名称。
function sampleValue(f,empty=false) {
  const type=shortType(f);
  if(f.kind==="object")return "{"+Object.entries(f.fields).filter(([key])=>f.root||!privateKey(key))
    .map(([k,child])=>JSON.stringify(k)+":"+(privateKey(k)?"null":sampleValue(child,empty))).join(",")+"}";
  if(f.kind==="array")return empty||f.element.kind==="unknown"?"[]":"["+sampleValue(f.element)+"]";
  if(f.kind==="map")return empty||f.element.kind==="unknown"?"{}":'{"key":'+sampleValue(f.element)+"}";
  if(f.kind==="unknown"||empty&&!primitive(type))return "null";
  if(f.kind==="enum")return JSON.stringify(f.choices[0]??null);
  if(type==="String")return '""';
  if(type==="char"||type==="Character")return '"A"';
  if(type==="boolean"||type==="Boolean")return "false";
  if(type==="LocalDate")return '"2026-01-01"';
  if(type==="LocalDateTime")return '"2026-01-01T12:00:00"';
  return type==="BigDecimal"?"0.00":"0";
}

// node 为已输入节点。仅补不存在的对象属性，保留显式 null、空集合和 Map 键。
function fillFields(node,f,path,missing) {
  if(!node.children||!f)return node.text;
  if(!node.object&&f.kind==="array")return "["+[...node.children].map(([i,v])=>fillFields(v,f.element,path+"["+i+"]",missing)).join(",")+"]";
  if(!node.object||!["object","map"].includes(f.kind))return node.text;
  const pairs=[];
  for(const [k,v] of node.children){
    const sub=f.kind==="map"?f.element:Object.hasOwn(f.fields,k)?f.fields[k]:null;
    pairs.push(JSON.stringify(k)+":"+fillFields(v,sub,fieldName(path,k),missing));
  }
  if(f.kind==="object")for(const [k,child] of Object.entries(f.fields)){
    if(node.children.has(k)||!f.root&&privateKey(k))continue;
    if(missing.length>=16384)throw Error("补全结果超过 64K 字符，已保留原文");
    missing.push(fieldName(path,k));
    pairs.push(JSON.stringify(k)+":"+(privateKey(k)?"null":sampleValue(child)));
  }
  return "{"+pairs.join(",")+"}";
}

// text 是未格式化的原文，field 为编译元数据。返回原文中的精确范围。
function inspectInput(text,tree,field) {
  const errors=[];
  function visit(node,f,path,depth) {
    const fail=message=>{
      if(errors.length>=50)return;
      const lines=text.slice(0,node.start).split("\n");
      const actual=node.object===true?"对象":node.object===false?"数组":node.raw==="null"?"null":node.raw.startsWith('"')?"字符串":/true|false/.test(node.raw)?"布尔":"数字";
      errors.push({position:node.start,end:node.end,message:"第 "+lines.length+" 行 "+(lines.at(-1).length+1)+" 列 · "+path+" "+message+"，实际为"+actual});
    };
    if(depth>16)return fail("超过 16 层");
    if(!f)return fail("字段不存在或只读");
    if(node.raw==="null"){
      if(primitive(f.type))fail("需要 "+f.type);
      return;
    }
    if(f.kind==="unknown"){
      if(/^(需要可实例化|仅支持|父子类|泛型未确定|缺少元素类型)/.test(f.reason))fail(f.reason);
      return;
    }
    if(f.kind==="array"){
      if(node.object!==false)return fail("需要数组");
      for(const [i,v] of node.children)visit(v,f.element,path+"["+i+"]",f.batch?0:depth+1);
      return;
    }
    if(f.kind==="map"||f.kind==="object"){
      if(!node.object)return fail("需要对象");
      for(const [k,v] of node.children){
        if(f.kind==="object"&&f.reason&&!Object.hasOwn(f.fields,k))continue;
        visit(v,f.kind==="map"?f.element:Object.hasOwn(f.fields,k)?f.fields[k]:null,fieldName(path,k),depth+1);
      }
      if(f.root)for(const k of Object.keys(f.fields))if(!node.children.has(k))fail("缺少参数 "+k);
      return;
    }
    const type=shortType(f),raw=node.raw;
    if(node.children)return fail("需要 "+type);
    if(f.kind==="enum"){
      if(!f.choices.includes(JSON.parse(raw)))fail("可选 "+f.choices.join(" / "));
    }else if(["String","char","Character","LocalDate","LocalDateTime"].includes(type)){
      if(!raw.startsWith('"'))return fail("需要 "+type);
      const s=JSON.parse(raw);
      if((type==="char"||type==="Character")&&s.length!==1)fail("需要单个字符");
      if(type.startsWith("LocalDate")){
        const parts=s.split(/[Tt]/),date=parts[0],d=new Date(date+"T00:00:00Z");
        if(!/^\d{4}-\d{2}-\d{2}$/.test(date)||!Number.isFinite(d.getTime())||d.toISOString().slice(0,10)!==date||
          (type==="LocalDate"?parts.length!==1:parts.length!==2||!/^([01]\d|2[0-3]):[0-5]\d(:[0-5]\d(\.\d{1,9})?)?$/.test(parts[1])))fail("需要有效的 "+type);
      }
    }else if(/^(Boolean|boolean)$/.test(type)){
      if(!/^(true|false)$/.test(raw))fail("需要布尔值");
    }else if(!/^-?\d/.test(raw))fail("需要 "+type);
    else if(Object.hasOwn(integerBits,type)||type==="BigInteger"){
      if(!/^-?\d+$/.test(raw))return fail("需要整数 "+type);
      if(type!=="BigInteger"&&BigInt.asIntN(integerBits[type],BigInt(raw))!==BigInt(raw))fail("超出 "+type+" 范围");
    }else if(type!=="BigDecimal"&&!Number.isFinite(/float/i.test(type)?Math.fround(Number(raw)):Number(raw)))fail("超出 "+type+" 范围");
  }
  visit(tree,field,"",0);
  return errors;
}
if(typeof module!=="undefined")module.exports={sampleValue,fillFields,inspectInput};
