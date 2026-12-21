import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import { pathToFileURL } from 'node:url'
import { resolve } from 'node:path'
import { writeFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import assert from 'node:assert/strict'

const entry = resolve('logs-test.js').replaceAll('\\','/')
const fixture = `
import {createApp} from 'vue'
import ElementPlus from 'element-plus'
import Panel from '/src/components/admin/LogArchive.vue'
import {adminApi} from '/src/api/admin.ts'
let query
adminApi.archiveLogs=async p=>{
  query=p
  return {errors:1,slow:1,notices:[],rows:['app','app2'].map(instance=>({
    instance,traceId:'trace-19',message:'demo',time:'12:00',level:'ERROR'
  }))}
}
async function run(){
  createApp(Panel).use(ElementPlus).mount('#test')
  document.querySelector('details').open=true
  document.querySelector('form').requestSubmit()
  await new Promise(r=>setTimeout(r,200))
  if(document.querySelectorAll('article').length!==2)throw Error('instances')
  document.querySelector('article button').click()
  await new Promise(r=>setTimeout(r,200))
  if(query.traceId!=='trace-19')throw Error('trace')
  let exported=false
  HTMLAnchorElement.prototype.click=function(){exported=this.download.endsWith('.json')}
  document.querySelectorAll('form button')[1].click()
  if(!exported)throw Error('export')
  document.body.dataset.result='pass'
}
run().catch(e=>document.body.dataset.result=String(e))
`
const output=await build({configFile:false,resolve:{alias:{"@":resolve("src")}},define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{
 name:'logs-fixture',resolveId(id){if(id.endsWith('logs-test.js'))return entry},load(id){if(id===entry)return fixture}
}],build:{write:false,lib:{entry,name:'LogSmoke',formats:['iife']}}})
const js=[output].flat()[0].output.find(x=>x.type==='chunk').code
const dir=mkdtempSync(resolve(tmpdir(),'aies-logs-'))
process.on('exit',()=>{if(dir.startsWith(resolve(tmpdir(),'aies-logs-')))rmSync(dir,{recursive:true,force:true,maxRetries:3})})
const file=resolve(dir,'logs.html')
writeFileSync(file,'<!doctype html><meta charset="utf-8"><div id="test" style="width:1080px"></div><script>window.onerror=(m)=>document.body.dataset.result=m</script><script>'+js.replace(/<\/script/gi,'<\\/script')+'</script>')
const chrome=process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const html=execFileSync(chrome,['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--virtual-time-budget=12000','--dump-dom',pathToFileURL(file).href],{encoding:'utf8',timeout:25000,maxBuffer:5e6,windowsHide:true,stdio:['ignore','pipe','ignore']})
assert.ok(html.includes('data-result="pass"'),html.match(/<body[^>]*>/)?.[0])
console.log('Log archive: instances, TraceId, JSON export OK')
