import assert from 'node:assert/strict'
import { createServer } from 'vite'
import { createSSRApp, h } from 'vue'
import { renderToString } from 'vue/server-renderer'
import { createRouter, createMemoryHistory } from 'vue-router'
import { createPinia } from 'pinia'
import { ID_INJECTION_KEY, ZINDEX_INJECTION_KEY } from 'element-plus'

// 仅测试组件与前端权限展示，不请求真实账号或业务数据。
globalThis.sessionStorage = { getItem: () => null }
globalThis.window = { addEventListener() {}, removeEventListener() {} }
const server = await createServer({
  server: { middlewareMode: true, hmr: false },
  optimizeDeps: { noDiscovery: true, include: [] },
  appType: 'custom'
})
try {
  const { fetchAllPages } = await server.ssrLoadModule('/src/utils/pagination.ts')
  const data = Array.from({ length: 205 }, (_, id) => ({ id }))
  const requested = []
  const all = await fetchAllPages(async (page, size) => {
    requested.push(page)
    const actualSize = Math.min(size, 80)
    return { current: page, size: actualSize, total: data.length,
      records: data.slice((page - 1) * actualSize, page * actualSize) }
  }, row => row.id)
  assert.deepEqual(requested, [1, 2, 3])
  assert.deepEqual(all, data)
  assert.deepEqual(await fetchAllPages(async (page, size) => ({
    current: page, size, total: 0, records: []
  }), row => row.id), [])
  await assert.rejects(fetchAllPages(async (page, size) => ({
    current: page + 1, size, total: 1, records: [{ id: 1 }]
  }), row => row.id), /分页/)
  const { permEntry } = await server.ssrLoadModule('/src/constants/permissions.ts')
  assert.equal(permEntry('report:view').toByRole.STUDENT, '/screen')
  assert.equal(permEntry('report:view').toByRole.TEACHER, '/modules?group=analysis&child=teaching-outcomes')
  assert.equal(permEntry('report:future').denyByRole.ADMIN, '管理员暂不开放全局报表')
  console.log('Pagination: 205 records, page cap, empty page, invalid page; report navigation OK')
  const panel = (await server.ssrLoadModule('/src/views/ModulesView.vue')).default
  const { useAuthStore } = await server.ssrLoadModule('/src/stores/auth.ts')
  const common = await server.ssrLoadModule('/src/commonUi.ts')
  const business = await server.ssrLoadModule('/src/businessUi.ts')
  const cases = [
    ['TEACHER', 'analysis', 'teaching-outcomes', '教学成果看板', true],
    ['STUDENT', 'study', 'tasks', '任务中心', false],
    ['STUDENT', 'study', 'submissions', '提交档案', false],
    ['ADMIN', 'access', 'users', '新建用户', false],
    ['TEACHER', 'analysis', 'report', '教学成果看板', true],
    ['STUDENT', 'analysis', 'report', '提交档案', false],
    ['TEACHER', 'teaching', 'returns', '打回申请', false]
  ]
  for (const [role, group, child, label, allowed] of cases) {
    const pinia = createPinia()
    const router = createRouter({
      routes: [{ path: '/modules', component: panel }],
      history: createMemoryHistory()
    })
    const app = createSSRApp({ render: () => h(panel) }).use(pinia).use(router)
    app.provide(ID_INJECTION_KEY, { prefix: 100, current: 0 })
    app.provide(ZINDEX_INJECTION_KEY, { current: 0 })
    for (const [name, component] of Object.entries({ ...common, ...business })) {
      app.component(name, component)
    }
    useAuthStore(pinia).me = {
      userId: 1, realName: '本地验证', roles: [role],
      permissions: [
        role === 'ADMIN' ? 'user:manage' : role === 'TEACHER' ? 'report:view:teacher' : 'report:view',
        ...(allowed ? ['report:export'] : [])
      ]
    }
    await router.push({ path: '/modules', query: { group, child } })
    await router.isReady()
    const html = await renderToString(app)
    assert.ok(html.includes(label), role + ' ' + label)
    assert.equal(html.includes('导出报表'), allowed)
    if (role === 'STUDENT') {
      for (const removed of ['学习分析', '待办任务', '评分标准速查', '提交版本记录']) assert.ok(!html.includes(removed))
    }
    console.log(role, label, 'export', allowed)
  }
} finally {
  await server.close()
}
