import { build } from 'vite'
import vue from '@vitejs/plugin-vue'
import { pathToFileURL } from 'node:url'
import { resolve } from 'node:path'
import { writeFileSync, mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { execFileSync } from 'node:child_process'
import assert from 'node:assert/strict'

const entry = resolve('roles-test.js').replaceAll('\\','/')
const fixture = `
import {createApp} from 'vue'
import ElementPlus,{ElMessageBox} from 'element-plus'
import Panel from '/src/components/admin/RolesPanel.vue'
import {adminApi} from '/src/api/admin.ts'
const rows=[{id:1,roleName:'管理员',roleCode:'ADMIN',builtIn:1,userCount:1,permCodes:[]}]
Object.assign(adminApi,{
  roles:async()=>structuredClone(rows),
  permissions:async()=>[{id:1,permName:'查看任务',permCode:'task:view',module:'task'}],
  createRole:async(roleCode,roleName)=>{rows.push({id:4,roleCode,roleName,builtIn:0,userCount:0,permCodes:[]});return 4},
  renameRole:async(id,roleName)=>{rows.find(r=>r.id===id).roleName=roleName},
  updateRolePermissions:async(id,perms)=>{rows.find(r=>r.id===id).permCodes=[...perms]},
  deleteRole:async(id)=>{if(id!==4) throw Error('protected');rows.pop()}
})
ElMessageBox.confirm=async()=>true
const wait=()=>new Promise(resolve=>setTimeout(resolve,450))
async function click(text){
 const button=[...document.querySelectorAll('button')].find(b=>b.textContent.trim()===text)
 if(!button||button.disabled) throw Error('button '+text)
 button.click()
 await wait()
}
function input(i,value){
 const field=document.querySelectorAll('.el-dialog input')[i]
 field.value=value
 field.dispatchEvent(new Event('input',{bubbles:true}))
}
async function run(){
 createApp(Panel).use(ElementPlus).mount('#test')
 await wait()
 if(document.querySelector('.actions button')?.textContent.includes('删除'))throw Error('protected')
 await click('新增角色')
 input(0,'helper')
 input(1,'助教')
 await click('保存')
 if(rows[1]?.roleCode!=='HELPER')throw Error('create')
 await click('改名')
 input(1,'助教组')
 await click('保存')
 if(!document.querySelector('.role-list').textContent.includes('助教组'))throw Error('rename')
 for(const count of [1,0]){
   document.querySelector('.perm-check input').click()
   await wait()
   await click('保存权限')
   if(rows[1].permCodes.length!==count)throw Error('grant')
 }
 await click('删除')
 if(rows.length!==1||document.querySelectorAll('.role-item').length!==1)throw Error('delete')
 document.body.dataset.result='pass'
}
run().catch(e=>document.body.dataset.result=String(e))
`
const output=await build({configFile:false,resolve:{alias:{"@":resolve("src")}},define:{'process.env.NODE_ENV':JSON.stringify('production')},logLevel:'error',plugins:[vue(),{
 name:'role-fixture',resolveId(id){if(id.endsWith('roles-test.js'))return entry},load(id){if(id===entry)return fixture}
}],build:{write:false,lib:{entry,name:'RoleSmoke',formats:['iife']}}})
const js=[output].flat()[0].output.find(x=>x.type==='chunk').code
const dir=mkdtempSync(resolve(tmpdir(),'aies-roles-'))
process.on('exit',()=>{if(dir.startsWith(resolve(tmpdir(),'aies-roles-')))rmSync(dir,{recursive:true,force:true,maxRetries:3})})
const file=resolve(dir,'roles.html')
writeFileSync(file,'<!doctype html><meta charset="utf-8"><div id="test" style="width:310px"></div><script>window.onerror=(m)=>document.body.dataset.result=m</script><script>'+js.replace(/<\/script/gi,'<\\/script')+'</script>')
const chrome=process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe'
const html=execFileSync(chrome,['--headless','--disable-background-networking','--disable-gpu','--user-data-dir='+resolve(dir,'profile'),'--virtual-time-budget=12000','--dump-dom',pathToFileURL(file).href],{encoding:'utf8',timeout:25000,maxBuffer:5e6,windowsHide:true,stdio:['ignore','pipe','ignore']})
assert.ok(html.includes('data-result="pass"'),html.match(/<body[^>]*>/)?.[0])
console.log('RolesPanel browser: create, rename, grant, revoke and delete OK')
