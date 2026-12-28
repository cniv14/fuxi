// Only the pinned repository template. Exercise full-canvas painting with synthetic slots.
const fs=require("node:fs"),vm=require("node:vm"),assert=require("node:assert/strict");
const html=fs.readFileSync(__dirname+"/../../docs/packs/examples/lagoon/lagoon.html","utf8");
const labels=[],curves=[],surfaces=[];
const ctx={createLinearGradient(){return {addColorStop(){}}},beginPath(){},moveTo(){},
  arcTo(){},closePath(){},fill(){surfaces.push(this.fillStyle)},fillRect(){},stroke(){},
  bezierCurveTo(...a){curves.push(a)},fillText(text){labels.push(text)}};
const sandbox={window:{},document:{querySelector:()=>({getContext:()=>ctx,toDataURL:()=>"data:image/png;base64,fixture"})},
  getComputedStyle:()=>({getPropertyValue:k=>k})};
vm.runInNewContext(html.match(/<script [^>]+>([\s\S]*?)<\/script>/)[1],sandbox,{timeout:500});
const slots=Array.from("qwertyuiop",(letter,i)=>[96*i,0,96,100,letter]);
slots.push([0,100,960,100,""]);
assert.equal(sandbox.window.fxPanel(slots),"fixture");
assert.equal(surfaces.length,11);
assert.equal(curves.length,9);
assert.equal(labels.join(""),"qwertyuiop");
console.log("Lagoon: panel, 11 key shapes and fixed labels passed");
