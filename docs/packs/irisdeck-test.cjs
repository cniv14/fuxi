const fs=require('fs'),vm=require('vm'),assert=require('assert'),crypto=require('crypto');
const html=fs.readFileSync(__dirname+'/examples/irisdeck/panel2.html','utf8');
const prefix=html.split('// AUTHOR\n')[0]+'// AUTHOR\n';
const hash=s=>crypto.createHash('sha256').update(s).digest('hex');
function valid(page){
 const body=page.slice(prefix.length,-10).split('\n');
 return hash(page.slice(0,prefix.length))===hash(prefix)&&page.endsWith('\n</script>')&&body.length<=24&&
 body.every(line=>/^\/\/ toolbar=(?:theme|Layouts|width|punct|language|Emoji|Edit)(?:,(?:theme|Layouts|width|punct|language|Emoji|Edit)){0,5}$/.test(line)||/^PolarUI\.(?:action\("deck","#[0-9a-fA-F]{6}"|style\("(?:all|north|middle|south|edge|wide|night)","#[0-9a-fA-F]{6}",(?:[0-9]|1[0-9]|2[0-4]))\);$/.test(line))
}
assert(valid(html));
assert(valid(html.replace('#ffd590','#abcdef')));
for(const change of ['25','-1','1);fetch(1','2\n','1);</script>'])assert(!valid(html.replace(',18);',','+change+');')));
assert(!valid(html.replace('const root','var root')));
const style=()=>({setProperty(k,v){this[k]=v}});
const root={children:[],appendChild(k){this.children.push(k)},style:style()};
const ctx={document:{querySelector:()=>root,createElement:()=>({style:style()}),addEventListener(){}}};
ctx.window=ctx;
vm.runInNewContext(html.split('<script>')[1].split('</script>')[0],ctx,{timeout:500});
const api=ctx.PolarUI;
assert.equal(api.version,2);
assert(api.layout(80,30,[[0,0,10,10],[10,0,10,10],[20,20,40,10]],false));
assert.deepStrictEqual(root.children.map(k=>k.style['--accent']),['#99cbed','#d3afff','#ffd590']);
assert(api.layout(80,30,[[0,0,10,10]],true));
assert.equal(root.children.at(-1).style['--accent'],'#95b4df');
assert.equal(api.action('commit','abc').error,'UNSUPPORTED');
console.log('OK Iris',hash(prefix));
// Synthetic buffer for interpolation and corrupt data tests, not a distributable model.
const buf=Buffer.alloc(1024);
buf.write('MOC3');buf[4]=1;
function section(id,offset,values,kind='Int32'){
 buf.writeUInt32LE(offset,64+4*id);
 values.forEach((v,i)=>buf['write'+kind+'LE'](v,offset+i*(kind==='UInt16'?2:4)))
}
const counts=Array(20).fill(0);
counts[4]=counts[5]=1;counts[9]=2;counts[10]=12;counts[16]=3;
section(0,704,counts);section(43,800,[3]);section(70,810+2,[0,6]);
section(71,824,[0,0,1,0,0,1,1,1,0,1,1,0],'Float');
section(77,880,[-1,1],'Float');section(78,900,[0,0,1,0,0,1],'Float');
section(79,940,[0,1,2],'UInt16');
let drawn,queued;
const gl=new Proxy({getShaderParameter:()=>true,getProgramParameter:()=>true,
 bufferSubData:(target,offset,values)=>drawn=Array.from(values)}, {get:(o,k)=>o[k]||(()=>{})});
const canvas={style:{},getContext:()=>gl};
Object.assign(ctx,{atob,location:{protocol:'data:'},performance:{now:()=>0},
 Image:class{set src(v){this.onload()}},requestAnimationFrame:fn=>{queued=fn;return 1},cancelAnimationFrame:()=>{}});
const png='data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB';
const actor=ctx.PolarLive2D.load(canvas,buf.toString('base64'),png);
actor.setExpression(0);queued(0);assert(drawn.every(v=>v===.5));
actor.playMotion(1,100);queued(100);assert.equal(drawn[0],1);
actor.hide();assert(canvas.hidden);actor.show();assert(!canvas.hidden);
actor.transform(100,100,2);assert(canvas.style.transform.includes('scale(2)'));
buf.writeUInt16LE(4,940);
assert.throws(()=>ctx.PolarLive2D.load(canvas,buf.toString('base64'),png),/Invalid mesh/);
assert.throws(()=>ctx.PolarLive2D.load(canvas,'','data:image/png;base64,AAAA'),/PNG required/);
console.log('OK mesh, motion, visibility, bounds');
