<!-- 数据大屏（登录首页）：按角色聚合 KPI、分布、雷达、趋势与最近动态；
     15 秒静默轮询 + WebSocket 事件触发刷新，标签页隐藏时暂停。 -->
<template>
  <div class="screen">
    <header class="head">
      <div class="brand">
        <div class="logo">AI</div>
        <div>
          <h1>教学 AI 评价数据大屏</h1>
          <p>{{ roleLabel(auth.role) }} · {{ auth.me?.realName || auth.me?.username }} · 实时总览</p>
        </div>
      </div>
      <div class="head-right">
        <span class="live" :class="{ on: realtimeConnected }">
          <i></i>{{ realtimeConnected ? '实时在线' : '重连中' }}
        </span>
        <span class="clock">{{ clock }}</span>
        <el-button size="small" plain @click="toggleFullscreen">全屏</el-button>
        <el-button size="small" type="primary" @click="router.push('/modules')">进入工作台</el-button>
      </div>
    </header>

    <div v-if="error" class="error-bar">{{ error }}</div>
    <div v-else-if="loading && !lastUpdated" class="loading-bar">数据加载中…</div>

    <section class="kpis">
      <div v-for="item in kpis" :key="item.label" class="kpi">
        <p>{{ item.label }}</p>
        <strong>{{ item.value }}</strong>
        <span>{{ item.hint }}</span>
      </div>
    </section>

    <main class="grid">
      <section class="card">
        <h3>成绩区间分布</h3>
        <div v-if="scoreBars.length" class="bars">
          <div v-for="bar in scoreBars" :key="bar.label" class="bar-row">
            <span class="bar-label">{{ bar.label }}</span>
            <div class="bar-track">
              <div class="bar-fill" :style="{ width: `${bar.percent}%` }"></div>
            </div>
            <span class="bar-value">{{ bar.count }}</span>
          </div>
        </div>
        <p v-else class="empty">暂无成绩数据</p>
      </section>

      <section class="card">
        <h3>{{ isAdmin ? '评价状态分布' : '指标能力雷达' }}</h3>
        <template v-if="isAdmin">
          <div v-if="statusBars.length" class="bars">
            <div v-for="bar in statusBars" :key="bar.label" class="bar-row">
              <span class="bar-label">{{ bar.label }}</span>
              <div class="bar-track">
                <div class="bar-fill alt" :style="{ width: `${bar.percent}%` }"></div>
              </div>
              <span class="bar-value">{{ bar.count }}</span>
            </div>
          </div>
          <p v-else class="empty">暂无评价数据</p>
        </template>
        <div v-else class="radar-wrap">
          <DimensionRadar
            v-if="radarKeys.length >= 3"
            :scores="radarScores"
            :size="260"
            grid-color="rgba(125,211,252,0.18)"
            fill-color="rgba(34,211,238,0.18)"
            line-color="#22d3ee"
            label-color="#bae6fd"
          />
          <p v-else class="empty">指标数据不足，暂无法绘制雷达</p>
        </div>
      </section>

      <section class="card wide">
        <h3>{{ isAdmin ? '最近评价分数趋势' : '任务得分趋势' }}</h3>
        <ScoreTrend v-if="rawTrend.length" :rows="rawTrend" />
        <p v-else class="empty">暂无趋势数据</p>
      </section>

      <section class="card">
        <h3>{{ isAdmin ? '最近评价' : '任务完成率' }}</h3>
        <ul v-if="isAdmin" class="rows">
          <li v-for="row in recentEvaluations" :key="row.id">
            <div>
              <b>{{ row.studentName ?? '—' }}</b>
              <span>{{ row.taskTitle ?? '—' }}</span>
            </div>
            <div class="row-right">
              <em>{{ row.totalScore ?? '—' }}</em>
              <span :class="['tag', row.status === 'REVIEWED' ? 'ok' : 'info']">
                {{ statusMeta(row.status).label }}
              </span>
            </div>
          </li>
          <li v-if="!recentEvaluations.length" class="empty-row">暂无评价</li>
        </ul>
        <ul v-else class="rows">
          <li v-for="row in taskRates" :key="row.id">
            <div>
              <b>{{ row.title }}</b>
              <span>{{ row.hint }}</span>
            </div>
            <div class="rate">
              <div class="rate-track"><div class="rate-fill" :style="{ width: `${row.rate}%` }"></div></div>
              <em>{{ row.rate.toFixed(0) }}%</em>
            </div>
          </li>
          <li v-if="!taskRates.length" class="empty-row">暂无任务</li>
        </ul>
      </section>

      <section class="card">
        <h3>{{ isAdmin ? '系统规模' : '最近任务' }}</h3>
        <ul class="rows">
          <li v-for="row in sideList" :key="row.id">
            <div>
              <b>{{ row.title }}</b>
              <span>{{ row.sub }}</span>
            </div>
            <em class="side-value">{{ row.value }}</em>
          </li>
          <li v-if="!sideList.length" class="empty-row">暂无数据</li>
        </ul>
      </section>
    </main>

    <footer class="foot">
      <span :class="{ stale }" role="status">{{ stale ? "数据已过期 · " : "" }}{{ failures ? "连续失败 " + failures + " 次 · " : "" }}最近刷新：{{ lastUpdated || '—' }}</span>
      <span>数据每 15 秒自动刷新 · 实时事件触发即时更新</span>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { adminApi, type AdminEvaluation, type AdminSystemConfig } from '@/api/admin'
import { reportApi, type ReportOverview } from '@/api/report'
import { taskApi, type TaskInfo } from '@/api/task'
import { onRealtimeEvent, realtimeConnected, type RealtimeEvent } from '@/utils/realtime'
import { statusMeta } from '@/constants/status'
import { roleLabel } from '@/constants/admin'
import { apiErrorMessage } from '@/utils/error'
import DimensionRadar from '@/components/ui/DimensionRadar.vue'

const ScoreTrend = defineAsyncComponent(() => import('@/components/ui/ScoreTrend.vue'))
const REFRESH_MS = 15000
const SERIES_MAX = 8

const auth = useAuthStore()
const router = useRouter()

const error = ref<string | null>(null)
const loading = ref(true)
const lastUpdated = ref('')
const clock = ref('')
const overview = ref<ReportOverview | null>(null)
const tasks = ref<TaskInfo[]>([])
const adminCounts = ref<AdminSystemConfig['counts'] | null>(null)
const adminEvaluations = ref<AdminEvaluation[]>([])

const isAdmin = computed(() => auth.role === 'ADMIN')

/* ---------- KPI ---------- */
const kpis = computed(() => {
  if (isAdmin.value) {
    const c = adminCounts.value
    return [
      { label: '账号总数', value: c?.users ?? '—', hint: '学生 / 教师 / 管理员' },
      { label: '提交总量', value: c?.submissions ?? '—', hint: '含历史版本' },
      { label: '评价总量', value: c?.evaluations ?? '—', hint: 'AI 与人工复核' },
      { label: '班级总数', value: c?.classes ?? '—', hint: '教学组织单元' }
    ]
  }
  if (auth.role === 'TEACHER') {
    const list = overview.value?.tasks ?? []
    const submitted = list.reduce((sum, item) => sum + item.submitted, 0)
    const scored = list.reduce((sum, item) => sum + item.scored, 0)
    const scores = list.map((item) => item.avgScore).filter((v): v is number => v != null)
    const avg = scores.length ? scores.reduce((a, b) => a + b, 0) / scores.length : null
    return [
      { label: '任务总数', value: list.length, hint: '已发布/已截止' },
      { label: '提交总量', value: submitted, hint: '学生累计提交' },
      { label: '已出分', value: scored, hint: '含 AI 与复核' },
      { label: '任务平均分', value: avg == null ? '—' : avg.toFixed(1), hint: '按任务均分再平均' }
    ]
  }
  const mine = tasks.value
  const submitted = mine.filter((t) => t.mySubmissionStatus).length
  const scored = mine.filter((t) => t.myEvaluationId).length
  const scores = mine.map((t) => t.myTotalScore).filter((v): v is number => v != null)
  const avg = scores.length ? scores.reduce((a, b) => a + b, 0) / scores.length : null
  return [
    { label: '我的任务', value: mine.length, hint: '本班全部任务' },
    { label: '已提交', value: submitted, hint: '含已出分' },
    { label: '已出分', value: scored, hint: '可查看评价' },
    { label: '我的平均分', value: avg == null ? '—' : avg.toFixed(1), hint: '已出分任务' }
  ]
})

/* ---------- 分布 ---------- */
interface BarItem {
  label: string
  count: number
  percent: number
}

function withPercent(list: { label: string; count: number }[]): BarItem[] {
  const max = Math.max(1, ...list.map((item) => item.count))
  return list.map((item) => ({ ...item, percent: (item.count / max) * 100 }))
}

const scoreBars = computed<BarItem[]>(() => {
  if (isAdmin.value) {
    const buckets = ['0-59', '60-69', '70-79', '80-89', '90-100']
    const counts = buckets.map(() => 0)
    adminEvaluations.value.forEach((row) => {
      const score = row.totalScore
      if (score == null) return
      if (score < 60) counts[0] += 1
      else if (score < 70) counts[1] += 1
      else if (score < 80) counts[2] += 1
      else if (score < 90) counts[3] += 1
      else counts[4] += 1
    })
    return withPercent(buckets.map((label, index) => ({ label, count: counts[index] })))
  }
  return withPercent(
    (overview.value?.scoreDist ?? []).map((item) => ({ label: item.range, count: item.count }))
  )
})

const statusBars = computed<BarItem[]>(() => {
  const map = new Map<string, number>()
  adminEvaluations.value.forEach((row) => map.set(row.status, (map.get(row.status) ?? 0) + 1))
  return withPercent(
    [...map.entries()].map(([key, count]) => ({
      label: statusMeta(key).label,
      count
    }))
  )
})

/* ---------- 雷达 ---------- */
const radarScores = computed<Record<string, number>>(() => {
  const result: Record<string, number> = {}
  ;(overview.value?.metricRadar ?? []).forEach((item) => {
    result[item.metricName] = Number(item.avgScore ?? 0)
  })
  return result
})
const radarKeys = computed(() => Object.keys(radarScores.value))

/* ---------- 趋势 ---------- */
const rawTrend = computed<{ label: string; value: number }[]>(() => {
  if (isAdmin.value) {
    return [...adminEvaluations.value]
      .filter((row) => row.totalScore != null)
      .sort((a, b) => String(a.updateTime ?? '').localeCompare(String(b.updateTime ?? '')))
      .slice(-SERIES_MAX)
      .map((row) => ({
        label: row.studentName?.slice(0, 3) || `#${row.submissionId}`,
        value: Number(row.totalScore)
      }))
  }
  return (overview.value?.tasks ?? [])
    .filter((item) => item.avgScore != null)
    .slice(-SERIES_MAX)
    .map((item, index) => ({
      label: item.title.length > 4 ? item.title.slice(0, 4) : item.title || `T${index + 1}`,
      value: Number(item.avgScore)
    }))
})

/* ---------- 列表 ---------- */
const taskRates = computed(() =>
  [...(overview.value?.tasks ?? [])]
    .sort((a, b) => b.rate - a.rate)
    .slice(0, 6)
    .map((item) => ({
      id: item.taskId,
      title: item.title,
      hint: `提交 ${item.submitted} · 已出分 ${item.scored}`,
      rate: Math.max(0, Math.min(100, Number(item.rate ?? 0)))
    }))
)

const recentEvaluations = computed(() => adminEvaluations.value.slice(0, 6))

const sideList = computed(() => {
  if (isAdmin.value) {
    const c = adminCounts.value
    return [
      { id: 1, title: '账号', sub: '学生 / 教师 / 管理员', value: c?.users ?? '—' },
      { id: 2, title: '班级', sub: '教学组织单元', value: c?.classes ?? '—' },
      { id: 3, title: '提交', sub: '含历史版本', value: c?.submissions ?? '—' },
      { id: 4, title: '评价', sub: 'AI 与人工复核', value: c?.evaluations ?? '—' }
    ]
  }
  return [...tasks.value]
    .sort((a, b) => b.deadline.localeCompare(a.deadline))
    .slice(0, 6)
    .map((task) => ({
      id: task.id,
      title: task.title,
      sub: `截止 ${new Date(task.deadline).toLocaleDateString('zh-CN')}`,
      value: task.status === 'PUBLISHED' ? '进行中' : '已截止'
    }))
})

/* ---------- 数据加载与刷新 ---------- */
let timer: number | undefined
let debounce: number | undefined
let clockTimer: number | undefined
let unsubscribe: (() => void) | undefined

const failures = ref(0)
const stale = ref(false)
let lastSuccess = Date.now()
let disposed = false
let running = false
let queued = false

function resume() {
  if (!document.hidden) void load()
}
watch(realtimeConnected, online => { if (online) resume() })

async function load() {
  if (disposed || document.hidden) return
  if (running) {
    queued = true
    return
  }
  running = true
  loading.value = true
  try {
    if (isAdmin.value) {
      const [config, evaluations] = await Promise.all([
        adminApi.systemConfig(),
        adminApi.evaluations({ page: 1, size: 100 })
      ])
      adminCounts.value = config.counts
      adminEvaluations.value = evaluations.records
    } else {
      const [report, taskRows] = await Promise.all([
        auth.role === 'TEACHER' ? reportApi.overview() : reportApi.overviewMe(),
        auth.role === 'STUDENT' ? taskApi.listAll() : taskApi.list(1, 50).then(page => page.records)
      ])
      overview.value = report
      tasks.value = taskRows
    }
    error.value = null
    lastSuccess = Date.now()
    stale.value = false
    failures.value = 0
    lastUpdated.value = new Date().toLocaleString('zh-CN', { hour12: false })
  } catch (e) {
    failures.value++
    error.value = apiErrorMessage(e, '大屏数据加载失败，请稍后重试')
  } finally {
    loading.value = false
    running = false
    if (queued) { queued = false; scheduleRefresh() }
  }
}

/** 实时事件合并刷新，避免短时间多次请求 */
function scheduleRefresh() {
  if (disposed || document.hidden) return
  if (debounce !== undefined) window.clearTimeout(debounce)
  debounce = window.setTimeout(() => {
    debounce = undefined
    void load()
  }, 1500)
}

function tickClock() {
  stale.value = Date.now() - lastSuccess >= 2 * REFRESH_MS
  clock.value = new Date().toLocaleString('zh-CN', { hour12: false })
}

function onRealtime(event: RealtimeEvent) {
  if (['chat.message', 'recommend.updated'].includes(event.type)) return
  scheduleRefresh()
}

function toggleFullscreen() {
  if (document.fullscreenElement) {
    void document.exitFullscreen()
  } else {
    void document.documentElement.requestFullscreen()
  }
}

onMounted(() => {
  document.addEventListener("visibilitychange", resume)
  window.addEventListener("online", resume)
  tickClock()
  clockTimer = window.setInterval(tickClock, 1000)
  timer = window.setInterval(() => {
    if (!document.hidden) void load()
  }, REFRESH_MS)
  unsubscribe = onRealtimeEvent(onRealtime)
  void load()
})

onBeforeUnmount(() => {
  disposed = true
  document.removeEventListener("visibilitychange", resume)
  window.removeEventListener("online", resume)
  if (timer !== undefined) window.clearInterval(timer)
  if (clockTimer !== undefined) window.clearInterval(clockTimer)
  if (debounce !== undefined) window.clearTimeout(debounce)
  unsubscribe?.()
})
</script>

<style scoped>
.screen {
  min-height: 100vh;
  padding: 16px 22px 10px;
  display: flex;
  flex-direction: column;
  gap: 12px;
  color: #e0f2fe;
  background:
    radial-gradient(circle at 12% 0%, rgba(14, 165, 233, 0.22), transparent 42%),
    radial-gradient(circle at 88% 8%, rgba(34, 211, 238, 0.16), transparent 40%),
    linear-gradient(160deg, #06101d 0%, #08192b 55%, #061422 100%);
}
.head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}
.brand {
  display: flex;
  align-items: center;
  gap: 14px;
}
.logo {
  width: 46px;
  height: 46px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  font-weight: 800;
  font-size: 18px;
  color: #041320;
  background: linear-gradient(135deg, #38bdf8, #22d3ee);
  box-shadow: 0 0 26px rgba(34, 211, 238, 0.45);
}
h1 {
  margin: 0;
  font-size: 21px;
  letter-spacing: 2px;
}
.brand p {
  margin: 3px 0 0;
  font-size: 12px;
  color: #7dd3fc;
}
.head-right {
  display: flex;
  align-items: center;
  gap: 12px;
}
.live {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #fca5a5;
}
.live i {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: currentColor;
}
.live.on {
  color: #34d399;
}
.clock {
  font-size: 13px;
  color: #bae6fd;
  font-variant-numeric: tabular-nums;
}
.error-bar {
  padding: 8px 12px;
  border-radius: 8px;
  font-size: 12px;
  color: #fecaca;
  background: rgba(185, 28, 28, 0.22);
  border: 1px solid rgba(248, 113, 113, 0.35);
}
.loading-bar {
  padding: 8px 12px;
  border-radius: 8px;
  font-size: 12px;
  color: #7dd3fc;
  background: rgba(14, 165, 233, 0.12);
  border: 1px solid rgba(56, 189, 248, 0.28);
}
.kpis {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}
.kpi {
  position: relative;
  overflow: hidden;
  padding: 12px 16px;
  border-radius: 12px;
  border: 1px solid rgba(56, 189, 248, 0.28);
  background: linear-gradient(160deg, rgba(14, 165, 233, 0.18), rgba(2, 132, 199, 0.04));
}
.kpi p {
  margin: 0;
  font-size: 12px;
  color: #7dd3fc;
  letter-spacing: 1px;
}
.kpi strong {
  display: block;
  margin: 4px 0 2px;
  font-size: 30px;
  line-height: 1.1;
  color: #67e8f9;
  font-variant-numeric: tabular-nums;
}
.kpi span {
  font-size: 11px;
  color: #64748b;
}
.grid {
  flex: 1;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  min-height: 0;
}
.card {
  padding: 12px 16px 14px;
  border-radius: 12px;
  border: 1px solid rgba(56, 189, 248, 0.18);
  background: rgba(8, 25, 42, 0.72);
  display: flex;
  flex-direction: column;
  min-height: 176px;
}
.card.wide {
  grid-column: span 2;
}
.card h3 {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 1px;
  color: #7dd3fc;
}
.bars {
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.bar-row {
  display: grid;
  grid-template-columns: 64px minmax(0, 1fr) 40px;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}
.bar-label {
  color: #bae6fd;
}
.bar-track {
  height: 10px;
  border-radius: 999px;
  background: rgba(125, 211, 252, 0.12);
  overflow: hidden;
}
.bar-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #0ea5e9, #22d3ee);
  transition: none;
}
.bar-fill.alt {
  background: linear-gradient(90deg, #14b8a6, #67e8f9);
}
.bar-value {
  text-align: right;
  color: #e0f2fe;
  font-variant-numeric: tabular-nums;
}
.radar-wrap {
  flex: 1;
  display: grid;
  place-items: center;
}
.rows {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow: auto;
}
.rows li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 8px;
  border-bottom: 1px dashed rgba(125, 211, 252, 0.12);
  font-size: 12px;
}
.rows li:last-child {
  border-bottom: none;
}
.rows b {
  display: block;
  font-size: 13px;
  color: #e0f2fe;
  font-weight: 600;
}
.rows span {
  color: #64748b;
  font-size: 11px;
}
.rows em {
  font-style: normal;
  color: #67e8f9;
  font-variant-numeric: tabular-nums;
}
.row-right {
  display: flex;
  align-items: center;
  gap: 8px;
}
.tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 10px;
  border: 1px solid rgba(125, 211, 252, 0.25);
}
.tag.ok {
  color: #6ee7b7;
  border-color: rgba(52, 211, 153, 0.4);
}
.tag.info {
  color: #7dd3fc;
}
.rate {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 110px;
}
.rate-track {
  flex: 1;
  height: 8px;
  border-radius: 999px;
  background: rgba(125, 211, 252, 0.12);
  overflow: hidden;
}
.rate-fill {
  height: 100%;
  background: linear-gradient(90deg, #14b8a6, #22d3ee);
}
.side-value {
  font-size: 13px;
}
.empty,
.empty-row {
  margin: auto;
  color: #475569;
  font-size: 12px;
  text-align: center;
}
.foot {
  display: flex;
  justify-content: space-between;
  padding: 2px 4px 4px;
  font-size: 11px;
  color: #475569;
}
@media (max-width: 980px) {
  .kpis {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .grid {
    grid-template-columns: minmax(0, 1fr);
  }
  .card.wide {
    grid-column: span 1;
  }
  .head {
    flex-direction: column;
    align-items: flex-start;
  }
}

@media (min-width: 981px) and (min-height: 680px) {
  .screen { height: 100dvh; box-sizing: border-box; padding: 1.3vh 1.4vw; gap: 1vh; }
  .grid {
    grid-template-columns: repeat(2,minmax(0,1fr));
    grid-template-rows: minmax(0,1fr) minmax(0,1fr) minmax(0,1.22fr);
    gap: 1vh;
  }
  .card { min-height: 0; min-width: 0; padding: .8vh 1vw; }
  .card h3 { margin: 0 0 .5vh; font-size: clamp(12px,1.45vh,18px); }
  .kpi { padding: .8vh 1vw; }
  .kpi b { font-size: clamp(20px,3vh,36px); }
  .bars { flex: 1; min-height: 0; justify-content: space-evenly; gap: 0; overflow: auto; }
  .bar-row { font-size: clamp(11px,1.45vh,16px); }
  .radar-wrap { min-height: 0; flex: 1; }
  .radar-wrap :deep(svg) { height: 100%; width: 100%; min-height: 0; }
  .rows { flex: 1; gap: 0; }
  .rows li { flex: 1; padding: 0; min-height: 19px; }
  .rows li > div:first-child { display: flex; gap: 10px; align-items: center; min-width: 0; }
  .rows b, .rows span { white-space: nowrap; text-overflow: ellipsis; overflow: hidden; }
  .rows .row-right, .rows .rate { flex-shrink: 0; }
  .rows li > div:first-child span { color: #9bbcd6; }
  .screen > .error-bar, .screen > .loading-bar { padding: 3px 10px; }
}
@media (max-width: 980px), (max-height: 679px) {
  .score-trend { min-height: 180px; }
  .head-right, .foot { flex-wrap: wrap; }
}
.foot .stale { color: #fbbf24; font-weight: 700; }

</style>
