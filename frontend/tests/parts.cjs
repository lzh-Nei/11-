const fs=require('node:fs'), assert=require('node:assert/strict')
const source=fs.readFileSync('src/api/parts.ts','utf8').replace(/^import .*$/gm,'')
const code=require('esbuild').transformSync(source,{loader:'ts',format:'cjs',target:'es2022'}).code
const mem=new Map(), session={setItem:(k,v)=>mem.set(k,v),getItem:k=>mem.get(k),removeItem:k=>mem.delete(k)}
const file=new File([new Uint8Array(524288*4+10)],'test.pdf',{type:'application/pdf'})
let instant=false,checks=0,commits=0,attempts=[],received=new Set([0]),ctrl=new AbortController()
let interrupted=true
const req={post:async (url,data,config)=>{
  if(url.endsWith('/init'))return {ready:instant,missing:instant?[]:data.hashes.map((h,i)=>i).filter(i=>!received.has(i))}
  if(url.endsWith('/chunk')){
    const i=config.params.index
    attempts.push(i)
    if(interrupted){received.add(i);ctrl.abort();throw Error('pause')}
    if(i===2 && attempts.filter(n=>n===2).length===1)throw Error('retry')
    received.add(i)
    return
  }
  if(url.endsWith('/complete'))return ++checks===1?{ready:false,missing:[3]}:{ready:true,missing:[]}
  if(url.endsWith('/submit'))return {id:++commits}
  throw Error(url)
}}
const mod={exports:{}}
new Function('module','request','useAuthStore','sessionStorage',code)(mod,req,()=>({me:{id:7}}),session)
const {transfer,pending}=mod.exports
;(async()=>{
 await assert.rejects(transfer(1,file,()=>{},ctrl.signal))
 assert.equal(commits,0)
 assert.match(await pending(1),/2\/5/)
 interrupted=false;ctrl=new AbortController()
 await transfer(1,file,()=>{},ctrl.signal)
 assert.deepEqual(attempts,[1,2,3,4,2,3])
 assert.equal(commits,1)
 assert.equal(mem.size,0)
 instant=true
 await transfer(2,file,()=>{},ctrl.signal)
 assert.equal(commits,2)
 assert.equal(attempts.length,6)
 console.log('PASS pause, refresh, resume, retry, repair, instant transfer, single commit')
})()