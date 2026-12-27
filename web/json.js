"use strict";
// 数字只保留词法原文，避免把 Long 和 BigDecimal 送入 JS 浮点运算。
function parseExact(text) {
  if (text.length > 65536) throw Error("JSON 超过 64K 字符");
  const tokens = [...text.matchAll(/"(?:\\.|[^"\\])*"|[^\s"{}\[\],:]+|[{}\[\],:]/g)];
  try { JSON.parse(text); } catch (cause) {
    const position=Number(cause.message.match(/position (\d+)/)?.[1]??text.length);
    const line=text.slice(0,position).split("\n").length;
    throw Object.assign(Error("JSON 第 "+line+" 行格式错误，请检查引号、逗号和括号"),{position});
  }
  let pos = 0;
  function read(depth) {
    if (depth > 16 + Number(tokens[0]?.[0]==="[")) throw Error("嵌套层级过深");
    const {0:token,index:start}=tokens[pos++];
    if (token !== "{" && token !== "[") return {raw:token, text:token,start,end:start+token.length};
    const object = token === "{";
    const close = object ? "}" : "]";
    const children = new Map();
    const lines = [];
    const indent = "  ".repeat(depth);
    while (tokens[pos][0] !== close) {
      const keyStart=tokens[pos].index;
      const key = object ? JSON.parse(tokens[pos++][0]) : String(children.size);
      if (children.has(key)) throw Object.assign(Error("JSON 中有重复键 "+key),{position:keyStart});
      if (object) pos++;
      const child = read(depth + 1);
      child.keyStart=keyStart;
      children.set(key, child);
      lines.push(indent + "  " + (object ? JSON.stringify(key) + ": " : "") + child.text);
      if (tokens[pos][0] === ",") pos++;
    }
    pos++;
    return {start,end:tokens[pos-1].index+1,object, children, text:token + (lines.length ? "\n" + lines.join(",\n") + "\n" + indent : "") + close};
  }
  return read(0);
}
if (typeof module !== "undefined") module.exports = parseExact;
