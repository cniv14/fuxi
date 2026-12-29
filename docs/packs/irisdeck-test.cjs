const fs=require('fs'),vm=require('vm'),assert=require('assert'),crypto=require('crypto');
const html=fs.readFileSync(__dirname+'/examples/irisdeck/panel2.html','utf8');
const prefix=html.split('// AUTHOR\n')[0]+'// AUTHOR\n';
const hash=s=>crypto.createHash('sha256').update(s).digest('hex');
function valid(page){
 const body=page.slice(prefix.length,-10).split('\n');
 return hash(page.slice(0,prefix.length))===hash(prefix)&&page.endsWith('\n</script>')&&body.length<=24&&
 body.every(line=>/^PolarUI\.(?:action\("deck","#[0-9a-fA-F]{6}"|style\("(?:all|north|middle|south|edge|wide|night)","#[0-9a-fA-F]{6}",(?:[0-9]|1[0-9]|2[0-4]))\);$/.test(line))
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
