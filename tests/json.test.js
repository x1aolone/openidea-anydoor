const test = require("node:test");
const assert = require("node:assert/strict");
const parse = require("../web/json");
test("格式化嵌套数值不损失精度",()=>{
  const t=parse('{"n":[9223372036854775807,1.2300,1e-100]}');
  assert.equal(t.children.get("n").children.get("0").text,"9223372036854775807");
  assert.ok(t.text.includes("1.2300"));
  assert.ok(t.text.includes("1e-100"));
});
test("相同反转义键被拒绝",()=>assert.throws(()=>parse('{"a":{"b":1,"\\u0062":2}}'),/重复/));
test("保留字符串和空容器",()=>{
  const data={"引号":"a\"x, {}[ ]",a:[],b:{},c:null};
  assert.deepEqual(JSON.parse(parse(JSON.stringify(data)).text),data);
});
test("拒绝非法 JSON 和过深结构",()=>{
  assert.throws(()=>parse('{"x":1,}'));
  assert.throws(()=>parse("[".repeat(20)+"0"+"]".repeat(20)));
});
