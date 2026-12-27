// Execute only the reviewed repository example, never imported pack scripts.
const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const html = fs.readFileSync(path.join(__dirname,"../../docs/packs/examples/tide/tide.html"),"utf8");
const handlers = new Map();
let queued = null, frames = 0, fills = 0, color;
const ctx = {
  clearRect(){frames++},beginPath(){},moveTo(){},lineTo(x,y){assert.ok(Number.isFinite(x+y))},
  fill(){fills++;color=this.fillStyle}
};
const canvas={getContext:type=>type==="2d"?ctx:null};
const globals={
  window:{},innerWidth:1440,innerHeight:800,
  document:{querySelector:s=>s==="canvas"?canvas:null},
  addEventListener:(name,fn)=>handlers.set(name,fn),
  requestAnimationFrame(fn){queued=fn;return 1},cancelAnimationFrame(){queued=null}
};
vm.runInNewContext(html.match(/<script [^>]+>([\s\S]*?)<\/script>/)[1],globals,{timeout:500});
const emit=(type,data={})=>handlers.get("fx")({detail:{type,...data}});
assert.equal(globals.window.fxReady,true);
assert.equal(canvas.width,960);
assert.equal(canvas.height,540);
queued(0);queued(20);
assert.equal(frames,1);
assert.equal(fills,5);
const dark=color;
emit("press");queued(50);emit("release");
emit("compose",{active:true});queued(100);
assert.notEqual(color,dark);
emit("compose",{active:false});emit("theme",{dark:false});queued(150);
assert.notEqual(color,dark);
emit("hide");assert.equal(queued,null);
emit("show");assert.equal(typeof queued,"function");
globals.innerWidth=380;handlers.get("resize")();assert.equal(canvas.width,380);
console.log("Tide JS: paint, frame cap, events, pause/resume and resize passed with mock canvas");
