const test=require("node:test");
const assert=require("node:assert/strict");
const parse=require("../web/json");
const {sampleValue,fillFields,inspectInput}=require("../web/parameters");
const number={kind:"scalar",type:"java.lang.Long"};
const state={kind:"enum",type:"State",choices:["READY","DONE"]};
const row={kind:"object",fields:{id:number,state,password:{kind:"scalar",type:"java.lang.String"}}};
const root={kind:"object",root:true,fields:{rows:{kind:"array",element:row},amount:{kind:"scalar",type:"java.math.BigDecimal"},labels:{kind:"map",element:row}}};
test("空值和示例模板，敏感字段不填充",()=>{
  assert.deepEqual(JSON.parse(sampleValue(root,true)),{rows:[],amount:null,labels:{}});
  const example=sampleValue(root);
  assert.deepEqual(JSON.parse(example).rows,[{id:0,state:"READY"}]);
  assert.match(example,/0\.00/);
  assert.ok(!example.includes("password"));
  assert.deepEqual(inspectInput(example,parse(example),root),[]);
});
test("补全已有数组和 Map，保留显式空值与数字原文",()=>{
  const missing=[];
  const text=fillFields(parse('{"rows":[{"id":9223372036854775807},{"id":null}],"amount":1.2300,"labels":{"a.b":{}}}'),root,"",missing);
  assert.match(text,/9223372036854775807/);
  assert.match(text,/1\.2300/);
  assert.equal(JSON.parse(text).rows[1].id,null);
  assert.deepEqual(Object.keys(JSON.parse(text).labels),["a.b"]);
  assert.equal(missing.length,4);
  assert.equal(fillFields(parse('{"rows":[],"amount":null,"labels":{}}'),root,"",[]),'{"rows":[],"amount":null,"labels":{}}');
});
test("数组下标与特殊键的精确选区、越界与非法枚举",()=>{
  const text='{"rows":[{},{"state":"WRONG"}],\n"amount":1,"labels":{"a.b":{"id":9223372036854775808}}}';
  const errors=inspectInput(text,parse(text),root);
  assert.equal(errors.length,2);
  assert.match(errors[0].message,/rows\[1\].state/);
  assert.match(errors[1].message,/labels\["a.b"\].id/);
  assert.equal(text.slice(errors[1].position,errors[1].end),"9223372036854775808");
});
test("日期、字符、布尔与 null 约束",()=>{
  for(const [type,text] of [["LocalDate",'"2025-02-29"'],["LocalDateTime",'"2025-01-01T25:00"'],["char",'"AB"'],["int","null"],["boolean","1"],["float","1e100"]]){
    assert.equal(inspectInput(text,parse(text),{kind:"scalar",type}).length,1);
  }
});
