// Test only the checked-in fixture. Never pass user templates to Node.
const fs=require("node:fs"), vm=require("node:vm"), assert=require("node:assert/strict");
function render(name,cells,options={}){
  const html=fs.readFileSync(__dirname+"/../../docs/packs/examples/terrace/"+name+".html","utf8");
  const style=html.match(/<style>:root\{([^}]+)\}/)[1];
  const colors=Object.fromEntries(Array.from(style.matchAll(/--([a-z]+):(#[a-fA-F0-9]{6});/g),m=>[m[1],m[2]]));
  const script=html.match(/<script>([\s\S]*?)<\/script>/)[1];
  const source="(function(){'use strict';\n"+script+"\nreturn JSON.stringify(paint(960,400,"+
    JSON.stringify(colors)+","+JSON.stringify(cells)+","+JSON.stringify(options)+"));})()";
  const output=vm.runInNewContext(source,{}, {timeout:500});
  assert(Buffer.byteLength(output)<=32768);
  const commands=JSON.parse(output);
  assert(commands.length>0 && commands.length<=256);
  for(const [x,y,w,h,r,color] of commands){
    assert([x,y,w,h,r].every(Number.isInteger));
    assert(x>=0 && y>=0 && w>0 && h>0 && x+w<=960 && y+h<=400);
    assert(r>=0 && r<=Math.min(w,h)/2);
    assert.match(color,/^#[0-9a-fA-F]{6}$/);
  }
  return commands;
}
const grid=Array.from({length:40},(_,i)=>[96*(i%10),100*Math.floor(i/10),96,100]);
assert.equal(render("dunes",[]).length,98);
assert.equal(render("tiles",grid).length,80);
const custom=render("tiles",grid,{rounding:0,edge:"#197D83"});
assert.equal(custom[0][4],0);
assert.equal(custom[0][5],"#197D83");
console.log("Terrace: 98 background and 80 panel commands validated");
