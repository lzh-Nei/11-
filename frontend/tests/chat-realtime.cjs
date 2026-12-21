const fs=require('fs'), assert=require('node:assert/strict'), es=require('esbuild')
function run(src,args){
 const code=es.transformSync(src,{loader:'ts',format:'cjs',target:'es2022'}).code
 const mod={exports:{}}
 new Function('module',...Object.keys(args),code)(mod,...Object.values(args))
 return mod.exports
}
const ref=value=>({value})
const list=[], timers=[]
let heartbeat
class Socket{
 static OPEN=1
 constructor(){list.push(this);this.readyState=1}
 send(){}
 close(){}
}
const window={location:{protocol:'https:',host:'localhost'},setInterval:f=>{heartbeat=f},clearInterval(){},setTimeout:(f,delay)=>timers.push({f,delay}),clearTimeout(){}}
const api=run(fs.readFileSync('src/utils/realtime.ts','utf8').replace(/^import .*$/gm,''),{window,WebSocket:Socket,ref,getSessionTokens:()=>({accessToken:'test'})})
api.startRealtime()
for(let i=0;i<7;i++){
 const ws=list.at(-1)
 ws.onopen()
 assert.equal(api.realtimeConnected.value,false)
 timers.at(-1).f()
 const retry=timers.at(-1),cap=Math.min(30000,1000*2**i)
 assert(retry.delay>=cap*.75 && retry.delay<=cap)
 retry.f()
}
const s=list.at(-1)
s.onopen()
s.onmessage({data:'{"type":"pong"}'})
assert(api.realtimeConnected.value)
let count=0
api.onRealtimeEvent(()=>count++)
for(let i=0;i<2;i++)s.onmessage({data:'{"type":"chat.message","data":{"id":7}}'})
assert.equal(count,1)
const now=Date.now
Date.now=()=>now()+30000
heartbeat()
Date.now=now
assert(!api.realtimeConnected.value)
console.log('PASS timeout, exponential backoff, heartbeat, dedup')
const src=fs.readFileSync('src/views/ChatView.vue','utf8')
const body=src.slice(src.indexOf('const catchingUp ='),src.indexOf('function onWindowFocus()'))
async function check(kind){
 const all=Array.from({length:96},(_,i)=>({id:i+1}))
 const messages=ref([all[0],all[95]])
 let calls=0,reads=0
 async function page(id,before=1000){calls++;return all.filter(x=>x.id<before).slice(-30)}
 const env={ref,messages,activeConversation:ref({key:'k',id:1,kind}),activeKey:ref('k'),loadSeq:1,disposed:false,document:{hidden:false},historyThrough:1,loadingMessages:ref(false),messagesError:ref(null),loadConversations:async()=>{},chatApi:{messages:page,groupMessages:page},PAGE_SIZE:30,toDisplayPeer:x=>x,toDisplayGroup:x=>x,showScrollButton:ref(true),markRead:async()=>reads++}
 await run(body+'\nexport {catchUp}',env).catchUp()
 assert.deepEqual(messages.value,all)
 assert.equal(calls,4)
 assert.equal(reads,1)
 console.log('PASS',kind,'4 pages, 96 unique messages')
}
Promise.all(['group','peer'].map(check))
