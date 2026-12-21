import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import { pathToFileURL } from 'node:url'
import { resolve } from 'node:path'
import { writeFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import assert from 'node:assert/strict'

const entry = resolve('metric-test.js').replaceAll('\\','/')
const fixture = `
import { createApp, h, nextTick, ref } from 'vue'
import Ranking from '/src/components/analysis/MetricRanking.vue'
const rows=ref([{metricName:'中文长名称与边界值',avgScore:100},{metricName:'实验',avgScore:0}])
const app=createApp({render:()=>h(Ranking,{rows:rows.value})})
app.mount('#test')
const root=document.querySelector('#test')
const check=(s)=>{if(!root.querySelector('svg')?.textContent.includes(s))throw Error(s)}
async function run(){
 check('100.0');check('实验');check('0.0')
 rows.value=[{metricName:'更新',avgScore:87.25}]
 await nextTick()
 check('87.3')
 if(root.querySelector('svg').textContent.includes('100.0')) throw Error('stale')
 app.unmount()
 if(root.querySelector('svg')) throw Error('dispose')
 document.body.setAttribute('data-result','pass')
}
run().catch(e=>document.body.setAttribute('data-result',String(e)))
`
const output=await build({configFile:false,define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{
 name:'metric-fixture',resolveId(id){if(id.endsWith('metric-test.js'))return entry},load(id){if(id===entry)return fixture}
}],build:{write:false,lib:{entry,name:'MetricSmoke',formats:['iife']}}})
const js=[output].flat()[0].output.find(x=>x.type==='chunk').code
const dir=mkdtempSync(resolve(tmpdir(),'aies-chart-'))
process.on('exit',()=>{if(dir.startsWith(resolve(tmpdir(),'aies-chart-')))rmSync(dir,{recursive:true,force:true,maxRetries:3})})
const file=resolve(dir,'chart.html')
writeFileSync(file,'<!doctype html><meta charset="utf-8"><div id="test" style="width:310px"></div><script>window.onerror=(m)=>document.body.dataset.result=m</script><script>'+js.replace(/<\/script/gi,'<\\/script')+'</script>')
const chrome=process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const html=execFileSync(chrome,['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--dump-dom',pathToFileURL(file).href],{encoding:'utf8',timeout:25000,maxBuffer:5e6,windowsHide:true,stdio:['ignore','pipe','ignore']})
assert.ok(html.includes('data-result="pass"'),html.match(/<body[^>]*>/)?.[0])
console.log('MetricRanking browser: SVG, 0/100, Chinese labels, reactive update and unmount OK')
