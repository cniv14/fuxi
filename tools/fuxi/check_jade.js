// Only execute the reviewed repository fixture. This tests draw commands, not WebView.
const fs=require("node:fs"),assert=require("node:assert/strict"),vm=require("node:vm");
const html=fs.readFileSync(__dirname+"/../../docs/packs/examples/jade/jade.html","utf8");
const stops=[],faces=[];
const ctx={
  createLinearGradient(){return {addColorStop(i,c){stops.push(c)}}},
  moveTo(x,y){faces.push([x,y])},beginPath(){},arcTo(){},closePath(){},fill(){},stroke(){},fillRect(){}
};
const canvas={getContext:()=>ctx,toDataURL(type){assert.equal(type,"image/png");return "data:image/png;base64,fixture"}};
const sandbox={document:{querySelector:()=>canvas},getComputedStyle:()=>({getPropertyValue:k=>k}),window:{}};
vm.runInNewContext(html.match(/<script [^>]+>([\s\S]*?)<\/script>/)[1],sandbox,{timeout:500});
assert.deepEqual(stops,["--light","--mint","--ocean","--pine"]);
assert.deepEqual(faces,[[19,3],[115,7]]);
assert.equal(sandbox.window.fxAtlas,"fixture");
console.log("Jade: two offline face states, CSS palette and PNG output request passed");
