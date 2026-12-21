import {build} from 'vite'
import vue from '@vitejs/plugin-vue'
import {resolve} from 'node:path'
import {tmpdir} from 'node:os'
import {pathToFileURL} from 'node:url'
import {mkdtempSync,writeFileSync,rmSync} from 'node:fs'
import {execFileSync} from 'node:child_process'
const fixture=`
import {createApp} from 'vue'
import {createPinia} from 'pinia'
import ElementPlus from 'element-plus'
import 'element-plus/dist/index.css'
import '/src/style.css'
import Panel from '/src/views/ScreenDashboard.vue'
import {adminApi} from '/src/api/admin.ts'
import {useAuthStore} from '/src/stores/auth.ts'
const app=createApp(Panel).use(createPinia()).use(ElementPlus)
import {reportApi} from '/src/api/report.ts'
import {taskApi} from '/src/api/task.ts'
const tasks=Array.from({length:9},(_,i)=>({id:i,taskId:i,title:'测试任务 '+i,avgScore:50+i,scored:1,submitted:1,rate:80,status:'PUBLISHED',deadline:'2027-01-01'}))
reportApi.overviewMe=reportApi.overview=async()=>({tasks,scoreDist:[{range:'80-89',count:9}],metricRadar:tasks.slice(0,5).map(t=>({metricName:t.title,avgScore:80}))})
taskApi.listAll=async()=>tasks
taskApi.list=async()=>({records:tasks})
useAuthStore().me={roles:[location.hash.slice(1)||'ADMIN'],realName:'测试管理员'}
adminApi.systemConfig=async()=>({counts:{users:47,classes:8,submissions:122,evaluations:65}})
adminApi.evaluations=async()=>({records:Array.from({length:10},(_,i)=>({id:i,studentName:'测试同学',taskTitle:'测试任务',updateTime:String(i),status:'AI_DONE',totalScore:60+i}))})
app.mount('#app')
`
const entry=resolve('screen-test.js').replaceAll('\\','/')
const out=await build({configFile:false,resolve:{alias:{'@':resolve('src')}},define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{name:'fixture',resolveId(id){if(id.endsWith('screen-test.js'))return entry},load(id){if(id===entry)return fixture}}],build:{write:false,lib:{entry,name:'ScreenTest',formats:['iife']}}})
const files=[out].flat()[0].output
const dir=mkdtempSync(resolve(tmpdir(),'aies-screen-'))
try{
writeFileSync(resolve(dir,'panel.js'),files.find(x=>x.type==='chunk').code)
writeFileSync(resolve(dir,'panel.html'),'<!doctype html><meta charset="utf-8"><style>'+files.filter(x=>x.fileName.endsWith('.css')).map(x=>x.source).join('')+'</style><div id="app"></div><script src="panel.js"></script>')
const root=resolve(dir,'index.html')
writeFileSync(root,'<!doctype html><body>'+[[1920,1080],[1366,768],[1280,720],[1024,768]].flatMap(([w,h])=>['ADMIN','TEACHER','STUDENT'].map(role=>'<iframe width="'+w+'" height="'+h+'" src="panel.html#'+role+'"></iframe>')).join('')+'<script>window.onload=()=>setTimeout(()=>document.body.dataset.sizes=Array.from(document.querySelectorAll("iframe"),f=>{let d=f.contentDocument;return [f.width,f.height,d.documentElement.scrollWidth,d.documentElement.scrollHeight,d.querySelectorAll(".kpi").length,d.querySelectorAll(".rows li").length,d.querySelectorAll(".score-trend svg").length,...Array.from(d.querySelectorAll(".card,.rows"),x=>Math.max(0,x.scrollHeight-x.clientHeight))].join(",")}).join("|"),1000)</script>')
let html=execFileSync('C:/Program Files/Google/Chrome/Application/chrome.exe',['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--allow-file-access-from-files','--virtual-time-budget=2400','--dump-dom',pathToFileURL(root).href],{encoding:'utf8',timeout:45000,windowsHide:true,stdio:['ignore','pipe','ignore']})
const results=html.match(/data-sizes="([^"]+)"/)[1].split('|').map(s=>s.split(',').map(Number))
for(const [w,h,sw,sh,k,n,chart,...overflow] of results){
 console.log(w,h,sw,sh,k,n,chart,Math.max(...overflow))
 if(sw>w||sh>h||k!==4||!n||!chart||Math.max(...overflow)>1)process.exitCode=1
}
}finally{rmSync(dir,{recursive:true,force:true,maxRetries:3})}