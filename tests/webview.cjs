// 本地页面使用内存宿主和模拟回执，检查实际交互与渲染。
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const path=require("node:path");
(async()=>{
  const browser=await chromium.launch({executablePath:process.env.CHROME});
  const errors=[];
  try{
    const page=await browser.newPage({viewport:{width:900,height:640}});
    page.setDefaultTimeout(3500);
    page.on("pageerror",e=>{console.error(e);errors.push(e.message);});
    await page.addInitScript(()=>{
      const target={pid:"12345",main:"example.AccountApplication",start:"2026-12-17T02:22:11Z",mode:"Debug",jdk:"11.0.2",arch:"x86_64"};
      const args=location.hash==="#args";
      const source={methodName:args?"getUser":"getOrderSummary",className:"example.Service",types:args?["java.lang.Long"]:[],names:args?["userId"]:[]};
      let records=[];
      window.openidea={onMessage:f=>window.receive=f,postMessage:text=>{
        const {op,nonce,ticket,content}=JSON.parse(text);
        const reply=data=>queueMicrotask(()=>window.receive(JSON.stringify({op,nonce,...data})));
        if(op==="ready"){
          const demo=location.search==="?schema";
          const parameterSchema=demo?{fields:{filter:{kind:"object",type:"demo.Filter",fields:{
            state:{type:"demo.Filter$State",kind:"enum",choices:["READY","DONE"],doc:"任务状态"},
            rows:{kind:"array",type:"java.util.List",element:{kind:"object",type:"Row",fields:{
              id:{kind:"scalar",type:"java.lang.Long"},name:{kind:"scalar",type:"java.lang.String",doc:"示例名称"}
            }}}
          }}}}:undefined;
          reply({source:demo?{methodName:"echo",className:"demo.Service",names:["filter"],types:["demo.Filter"]}:source,
            parameterSchema,targets:[target],ticket:"one",preferences:{},history:{}});
        }
        if(op==="refresh")reply({source,targets:[{...target,pid:"90210"}],ticket:"fresh",diagnostics:[]});
        if(op==="listRecent")reply({records});
        if(op==="submit"){
          records=[{requestId:ticket,state:"SUCCEEDED",seq:4,target,source,current:true,durationMs:50,
            resultText:'{"orderStatus":"READY","items":{"shipping":{"country":"US","id":9223372036854775807}}}'}];
          if(window.fail) records=[{...records[0],state:"FAILED",resultText:undefined,exception:"java.lang.RuntimeException",
            stack:["java.lang.RuntimeException: 导入失败 <img>","    at demo.Service.go(Service.java:87)",
              "    at java.base/java.lang.reflect.Method.invoke(Method.java:566)","Caused by: java.lang.IllegalArgumentException: 第 32 行错误"]}];
          reply({...records[0],ticket:"two"});
        }
        if(op==="copy")window.copied=content;
      }};
    });
    for(const args of [false,true]){
      await page.goto("file://"+path.resolve("web/index.html")+(args?"?args#args":""));
      await page.waitForSelector("#run:enabled");
      assert.equal(await page.isVisible("#edit"),args);
      assert.equal(await page.innerText("#pid"),"PID 12345 · JDK 11");
      if(args){
        const before=await page.locator("#edit").boundingBox();
        await page.press("#divider","ArrowDown");
        const after=await page.locator("#edit").boundingBox();
        assert.ok(after.height>before.height);
        const handle=await page.locator("#divider").boundingBox();
        await page.mouse.move(450,handle.y+2);
        await page.mouse.down();
        await page.mouse.move(450,handle.y-28);
        await page.mouse.up();
        assert.ok((await page.locator("#edit").boundingBox()).height<after.height);
        await page.fill("#params",'{"userId":9223372036854775807}');
        await page.press("#params","Meta+Alt+l");
        assert.match(await page.inputValue("#params"),/9223372036854775807/);
      }
      await page.keyboard.press("Meta+Enter");
      await page.waitForSelector("#code .num");
      await page.screenshot({path:".work/v3-"+(args?"args":"noargs")+".png"});
      await page.click("text=原文");
      assert.match(await page.innerText("#code"),/9223372036854775807/);
      await page.click("text=树形");
      await page.keyboard.press("Meta+f");
      await page.fill("#search","country");
      assert.equal(await page.locator("mark").count(),1);
      await page.keyboard.press("Enter");
      await page.keyboard.press("Shift+Enter");
      await page.keyboard.press("Escape");
      assert.ok(await page.isHidden("#find"));
      await page.click("#copy");
      assert.match(await page.evaluate(()=>window.copied),/9223372036854775807/);
      await page.setViewportSize({width:408,height:520});
      await page.evaluate(()=>document.documentElement.dataset.theme="light");
      assert.ok(await page.evaluate(()=>document.querySelector("#run").getBoundingClientRect().right<=innerWidth));
      await page.screenshot({path:".work/v3-narrow.png"});
      await page.click("#refresh");
      assert.ok(await page.isDisabled("#run"));
      assert.match(await page.innerText("#status"),/失效/);
      await page.click("#jvm");
      await page.click("#pop button");
      assert.equal(await page.getAttribute("#info","title"),"请求详情");
      assert.doesNotMatch(await page.innerText("#pane"),/9223372036854775807/);
      assert.match(await page.innerText("#pid"),/90210/);
      await page.evaluate(()=>{
        const heading=document.getElementById("signature");
        heading.textContent="longMethod".repeat(30)+"()";
      });
      assert.ok(await page.evaluate(()=>document.querySelector("header").scrollWidth<=innerWidth));
      await page.setViewportSize({width:900,height:640});
    }
    await page.goto("file://"+path.resolve("web/index.html")+"?failure");
    await page.evaluate(()=>window.fail=true);
    await page.click("#run");
    await page.waitForSelector("#traceTab.on");
    assert.match(await page.innerText("#code"),/Service.java:87/);
    assert.match(await page.innerText("#code"),/Caused by: .*第 32 行错误/);
    assert.equal(await page.locator("#code img").count(),0);
    assert.equal(await page.locator("#code details[open]").count(),0);
    await page.click("#copy");
    assert.match(await page.evaluate(()=>window.copied),/Method.invoke/);
    await page.click("#code summary");
    assert.equal(await page.locator("#code details[open]").count(),1);
    await page.getByRole("button",{name:"JSON",exact:true}).click();
    assert.match(await page.innerText("#code"),/stack/);
    await page.click("text=原文");
    assert.match(await page.innerText("#code"),/exception/);
    await page.click("#traceTab");
    await page.evaluate(()=>window.fail=false);
    await page.waitForFunction(()=>Date.now()-lastRun>=450);
    await page.click("#run");
    await page.waitForSelector("#traceTab",{state:"hidden"});
    assert.doesNotMatch(await page.innerText("#pane"),/导入失败/);
    await page.goto("file://"+path.resolve("web/index.html")+"?schema");
    await page.waitForSelector("#run:enabled");
    assert.equal(JSON.parse(await page.inputValue("#params")).filter.state,"READY");
    assert.equal(await page.locator("#params").evaluate(p=>p.scrollTop),0);
    await page.screenshot({path:".work/parameter-template.png"});
    await page.evaluate(()=>{const p=document.getElementById("params");p.setSelectionRange(p.value.indexOf("READY"),p.value.indexOf("READY"));});
    await page.click("#suggest");
    assert.match(await page.innerText("#pop"),/任务状态/);
    await page.keyboard.press("ArrowDown");
    await page.keyboard.press("Enter");
    assert.equal(JSON.parse(await page.inputValue("#params")).filter.state,"DONE");
    await page.fill("#params",'{"filter":{"rows":[{"id":1},{"id":"bad"}]}}');
    await page.click("#run");
    assert.match(await page.innerText("#status"),/rows\[1\].id/);
    assert.equal(await page.locator("#params").evaluate(p=>p.value.slice(p.selectionStart,p.selectionEnd)),'"bad"');
    await page.fill("#params",'{"filter":{"rows":[{"id":9223372036854775807}]}}');
    await page.click("#settings");await page.click("#complete");
    assert.match(await page.inputValue("#params"),/9223372036854775807/);
    assert.match(await page.inputValue("#params"),/READY/);
    await page.keyboard.press("Escape");
    await page.setViewportSize({width:408,height:520});
    assert.ok(await page.evaluate(()=>document.body.scrollWidth<=innerWidth));
    assert.deepEqual(errors,[]);
    console.log("两个布局、键盘、树形、搜索、复制和窄窗通过");
  }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
