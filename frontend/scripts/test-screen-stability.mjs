import {build} from 'vite'
import vue from '@vitejs/plugin-vue'
import {resolve} from 'node:path'
import {tmpdir} from 'node:os'
import {pathToFileURL} from 'node:url'
import {mkdtempSync,writeFileSync,rmSync} from 'node:fs'
import {execFileSync} from 'node:child_process'
const fixture=`
import {createApp, nextTick, h,ref} from 'vue'
import {createPinia} from 'pinia'
import ElementPlus from 'element-plus'
import Panel from '/src/views/ScreenDashboard.vue'
import Recommend from '/src/components/ui/RecommendList.vue'
import {recommendApi} from '/src/api/recommend.ts'
import Trend from '/src/components/ui/ScoreTrend.vue'
import {getInstanceByDom} from 'echarts/core'
import {adminApi} from '/src/api/admin.ts'
import {useAuthStore} from '/src/stores/auth.ts'
import {startRealtime, stopRealtime, realtimeConnected, onRealtimeEvent} from '/src/utils/realtime.ts'
import {track} from '/src/utils/track.ts'
const nap=ms=>new Promise(r=>setTimeout(r,ms))
const check=(ok,msg)=>{if(!ok)throw Error(msg)}
async function run(){
 const host=document.querySelector('#app')
 for(let i=0;i<30;i++){
   const data=ref([{label:'A',value:70}])
   const app=createApp({render:()=>h(Trend,{rows:data.value})})
   app.mount(host)
   const el=host.firstElementChild
   const instance=getInstanceByDom(el)
   check(instance && !instance.getOption().animation,'animation')
   data.value=[{label:'B',value:90}]
   await nextTick()
   check(instance===getInstanceByDom(el)&&instance.getOption().series[0].data[0]===90,'reuse')
   app.unmount()
   check(instance.isDisposed()&&!getInstanceByDom(el),'dispose')
 }
 let ws
 window.WebSocket=class {
   static OPEN=1
   constructor(){ws=this;this.readyState=1}
   send(m){this.ping=JSON.parse(m).type}
   close(){this.readyState=3}
 }
 const app=createApp(Panel).use(createPinia()).use(ElementPlus)
 const user=useAuthStore()
 user.me={roles:['ADMIN'],id:1}
 user.accessToken='test'
 sessionStorage.setItem('aies_at','test')
 let offline=false
 adminApi.systemConfig=async()=>{if(offline)throw Error('test offline');return {counts:{users:2}}}
 adminApi.evaluations=async()=>({records:[]})
 app.mount(host)
 await nap(80)
 startRealtime()
 ws.onopen()
 check(!realtimeConnected.value&&ws.ping==='ping','fake online')
 ws.onmessage({data:'{"type":"pong"}'})
 check(realtimeConnected.value,'pong')
 const first=ws
 const batches=[]
 window.fetch=async(_,o)=>{batches.push(o.body);if(batches.length===1)throw Error('lost');return {ok:true,json:async()=>({data:{}})}}
 track({eventType:'TASK_VIEW',scene:'student_tasks',objectType:'task',objectId:7})
 offline=true
 await nap(33500)
 check(batches.length===2&&batches[0]===batches[1],'retry id')
 check(first.readyState===3&&!realtimeConnected.value&&first!==ws,'timeout/reconnect')
 check(host.querySelector('.stale')&&host.querySelector('.error-bar'),'stale')
 offline=false
 ws.onopen()
 ws.onmessage({data:'{"type":"pong"}'})
 await nap(1600)
 check(!host.querySelector('.stale')&&!host.querySelector('.error-bar'),'recover')
 app.unmount()
 let order=[1,2]
 recommendApi.get=async()=>({items:order.map(id=>({objectType:'task',objectId:id,title:'Task'+id}))})
 recommendApi.myFeatures=async()=>({views:1,searches:2,clicks:1,impressions:4,ctr:0.25})
 const rec=createApp(Recommend,{scene:'student_home'}).use(createPinia()).use(ElementPlus)
 rec.mount(host)
 await nap(60)
 check(host.querySelector('.rec-item-title')?.textContent==='Task1','initial order')
 host.querySelector('.rec-head button').click()
 await nap(100)
 check(host.textContent.includes('25.0%'),'ctr')
 order=[2,1]
 ws.onmessage({data:'{"type":"recommend.updated"}'})
 await nap(900)
 check(host.querySelector('.rec-item-title')?.textContent==='Task2','live update')
 rec.unmount()
 stopRealtime()
 document.body.dataset.result='pass'
}
run().catch(e=>document.body.dataset.result=String(e))
`
const entry=resolve('screen-test.js').replaceAll('\\','/')
const out=await build({configFile:false,resolve:{alias:{'@':resolve('src')}},define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{name:'fixture',resolveId(id){if(id.endsWith('screen-test.js'))return entry},load(id){if(id===entry)return fixture}}],build:{write:false,lib:{entry,name:'ScreenTest',formats:['iife']}}})
const files=[out].flat()[0].output
const dir=mkdtempSync(resolve(tmpdir(),'aies-screen-'))
try{
writeFileSync(resolve(dir,'panel.js'),files.find(x=>x.type==='chunk').code)
writeFileSync(resolve(dir,'panel.html'),'<!doctype html><meta charset="utf-8"><style>'+files.filter(x=>x.fileName.endsWith('.css')).map(x=>x.source).join('')+'</style><div id="app"></div><script src="panel.js"></script>')
const root=resolve(dir,'panel.html')
let html=execFileSync('C:/Program Files/Google/Chrome/Application/chrome.exe',['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--virtual-time-budget=39000','--dump-dom',pathToFileURL(root).href],{encoding:'utf8',timeout:45000,windowsHide:true,stdio:['ignore','pipe','ignore']})
console.log(html.match(/<body[^>]*>/)?.[0])
if(!html.includes('data-result="pass"'))process.exitCode=1
}finally{rmSync(dir,{recursive:true,force:true,maxRetries:3})}