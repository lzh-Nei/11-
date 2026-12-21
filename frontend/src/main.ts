import { createApp } from 'vue'
import { createPinia } from 'pinia'
import * as common from './commonUi'
import 'element-plus/dist/index.css'
/* D-39-WP4：主题层必须在 EP css 之后引入（后到者赢），覆盖 --el-* 为品牌琥珀 */
import './style.css'
import App from './App.vue'
import { receiveAuthHandoff, startAuthHandoffResponder } from '@/utils/authSession'

async function bootstrap() {
  // 新标签页先完成一次性登录态交接再挂载路由
  startAuthHandoffResponder()
  await receiveAuthHandoff()
  // 路由模块在交接清理 URL 后再加载，避免 createWebHistory 捕获带 handoff 的初始地址
  const { default: router } = await import('./router')
  const app = createApp(App).use(createPinia())
  for (const [name, component] of Object.entries(common)) app.component(name, component)
  let installed = false
  router.beforeResolve(async (to) => {
    if (installed || to.meta.public) return
    const components = await import('./businessUi')
    if (installed) return
    for (const [name, component] of Object.entries(components)) app.component(name, component)
    installed = true
  })
  app.use(router)
  app.mount('#app')
}

void bootstrap()
