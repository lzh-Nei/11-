import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import { pathToFileURL } from 'node:url'
import { resolve } from 'node:path'
import { writeFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import assert from 'node:assert/strict'

const entry = resolve('cache-test.js').replaceAll('\\','/')
const fixture = `
import {createApp} from 'vue'
import ElementPlus from 'element-plus'
import Panel from '/src/components/admin/ConfigPanel.vue'
import {adminApi} from '/src/api/admin.ts'
let reads=0
adminApi.systemConfig=async()=>({counts:{users:10,classes:2,tasks:20,submissions:30,evaluations:12}})
adminApi.cacheStats=async()=>{
  if(++reads===3)throw Error('offline')
  return {instance:'demo',hits:reads===1?0:3,misses:reads===1?0:1,hitRate:reads===1?0:0.75,
    loads:1,errors:0,rejected:0,pending:0,retried:0,dropped:0}
}
async function check(text){
  await new Promise(r=>setTimeout(r,250))
  if(!document.querySelector('.cache-card')?.textContent.includes(text))throw Error(text)
  if(!document.querySelector('.card')?.textContent.includes('账号'))throw Error('snapshot')
}
async function run(){
  createApp(Panel).use(ElementPlus).mount('#test')
  await check('—')
  document.querySelector('button').click()
  await check('75.0%')
  document.querySelector('button').click()
  await check('统计暂不可用')
  document.body.dataset.result='pass'
}
run().catch(e=>document.body.dataset.result=String(e))
`
const output=await build({configFile:false,resolve:{alias:{"@":resolve("src")}},define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{
 name:'cache-fixture',resolveId(id){if(id.endsWith('cache-test.js'))return entry},load(id){if(id===entry)return fixture}
}],build:{write:false,lib:{entry,name:'CacheSmoke',formats:['iife']}}})
const js=[output].flat()[0].output.find(x=>x.type==='chunk').code
const dir=mkdtempSync(resolve(tmpdir(),'aies-cache-'))
process.on('exit',()=>{if(dir.startsWith(resolve(tmpdir(),'aies-cache-')))rmSync(dir,{recursive:true,force:true,maxRetries:3})})
const file=resolve(dir,'cache.html')
writeFileSync(file,'<!doctype html><meta charset="utf-8"><div id="test" style="width:1080px"></div><script>window.onerror=(m)=>document.body.dataset.result=m</script><script>'+js.replace(/<\/script/gi,'<\\/script')+'</script>')
const chrome=process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const html=execFileSync(chrome,['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--virtual-time-budget=12000','--dump-dom',pathToFileURL(file).href],{encoding:'utf8',timeout:25000,maxBuffer:5e6,windowsHide:true,stdio:['ignore','pipe','ignore']})
assert.ok(html.includes('data-result="pass"'),html.match(/<body[^>]*>/)?.[0])
console.log('Cache panel browser: zero requests, refresh, failure fallback OK')
