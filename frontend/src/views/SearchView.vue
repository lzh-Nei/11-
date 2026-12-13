<template>
  <!-- 全文搜索结果页：BM25 排序 + search_after 游标分页；四态齐全 -->
  <PageShell>
    <PageHeader title="全文搜索" :subtitle="subtitle">
      <el-button v-if="q" size="small" :loading="loading" @click="run(null, false)">刷新</el-button>
    </PageHeader>

    <div class="search-bar">
      <el-input
        v-model="draft"
        class="search-input"
        size="large"
        placeholder="输入关键词，搜索任务、提交文件、评价与用户"
        maxlength="64"
        clearable
        @keyup.enter="applySearch"
      >
        <template #append>
          <el-button :loading="loading" @click="applySearch">搜索</el-button>
        </template>
      </el-input>
    </div>

    <TaskFilterBar
      v-model="type"
      class="type-bar"
      :options="typeOptions"
      @update:model-value="onTypeChange"
    />

    <p v-if="q" class="meta-line">
      耗时 {{ tookMs }} ms · 匹配约 {{ total }} 条
    </p>

    <AppSkeleton v-if="loading && !records.length" :rows="3" :row-height="76" />
    <ErrorState v-else-if="error" :message="error" @retry="run(null, false)" />
    <EmptyState
      v-else-if="!records.length"
      :description="q ? `没有找到与「${q}」相关的内容。可尝试更短的关键词，或切换上方类型筛选（不限类型/任务/提交/评价/用户）` : '输入关键词开始搜索'"
      :action-text="q ? '返回功能模块' : '去功能模块'"
      @action="router.push('/modules')"
    />
    <template v-else>
      <ul class="hit-list">
        <li v-for="hit in records" :key="hit.id">
          <button class="hit" type="button" @click="open(hit)">
            <span class="hit-type">{{ TYPE_LABELS[hit.type] ?? '其他' }}</span>
            <span class="hit-body">
              <span class="hit-title" v-html="highlight(hit.title)" />
              <span v-if="hit.snippet" class="hit-snippet" v-html="highlight(hit.snippet)" />
            </span>
            <span class="hit-score" :title="`相关度 ${Number(hit.score || 0).toFixed(2)}`">
              {{ Number(hit.score || 0).toFixed(1) }}
            </span>
          </button>
        </li>
      </ul>

      <div class="more">
        <el-button v-if="nextCursor" :loading="loadingMore" @click="loadMore">加载更多</el-button>
        <span v-else class="dim">已加载全部结果</span>
      </div>
    </template>

    <!-- 零结果兜底：ES 无命中时给出本班/本人可见的任务，避免搜索"死胡同" -->
    <RecommendList
      v-if="!loading && !error && q && !records.length"
      scene="search_empty"
      :q="q"
      title="没有完全匹配，看看这些任务"
      :limit="5"
    />
  </PageShell>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { searchApi, type SearchEntityType, type SearchHit, type SearchType } from '@/api/search'
import { useAuthStore } from '@/stores/auth'
import { apiErrorMessage } from '@/utils/error'
import { toast } from '@/utils/toast'
import { track } from '@/utils/track'
import PageShell from '@/components/ui/PageShell.vue'
import PageHeader from '@/components/ui/PageHeader.vue'
import TaskFilterBar from '@/components/ui/TaskFilterBar.vue'
import AppSkeleton from '@/components/ui/AppSkeleton.vue'
import ErrorState from '@/components/ui/ErrorState.vue'
import EmptyState from '@/components/ui/EmptyState.vue'
import RecommendList from '@/components/ui/RecommendList.vue'

const TYPE_LABELS: Record<SearchEntityType, string> = {
  task: '任务',
  submission: '提交',
  evaluation: '评价',
  user: '用户'
}
const TYPE_OPTIONS: { value: SearchType; label: string }[] = [
  { value: 'all', label: '全部' },
  { value: 'task', label: '任务' },
  { value: 'submission', label: '提交' },
  { value: 'evaluation', label: '评价' },
  { value: 'user', label: '用户' }
]

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const q = ref(String(route.query.q ?? '').trim())
const draft = ref(q.value)
/** 用 string 承接筛选 chip 的 v-model（SearchType 为子集，调用接口时再收敛） */
const type = ref<string>(normalizeType(route.query.type))
const records = ref<SearchHit[]>([])
const total = ref(0)
const nextCursor = ref<string | null>(null)
const tookMs = ref(0)
const loading = ref(false)
const loadingMore = ref(false)
const error = ref<string | null>(null)
let requestSeq = 0

const subtitle = computed(() =>
  q.value ? `「${q.value}」的检索结果` : '跨任务、提交文件、评价与用户的统一检索'
)
/** 用户类型仅管理员可见（后端也只对 ADMIN 返回） */
const typeOptions = computed(() =>
  TYPE_OPTIONS.filter((item) => item.value !== 'user' || auth.role === 'ADMIN')
)

function normalizeType(value: unknown): SearchType {
  const text = String(value ?? '')
  return ['task', 'submission', 'evaluation', 'user'].includes(text) ? (text as SearchType) : 'all'
}

/** 关键词高亮前先转义 HTML，避免 v-html 注入 */
function escapeHtml(text: string): string {
  return text.replace(/[&<>"']/g, (ch) => {
    const map: Record<string, string> = {
      '&': '&amp;',
      '<': '&lt;',
      '>': '&gt;',
      '"': '&quot;',
      "'": '&#39;'
    }
    return map[ch] ?? ch
  })
}

function highlight(text: string): string {
  const safe = escapeHtml(text ?? '')
  const keyword = q.value.trim()
  if (!keyword) return safe
  const pattern = keyword.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return safe.replace(new RegExp(pattern, 'gi'), (matched) => `<mark>${matched}</mark>`)
}

async function run(cursor: string | null, append: boolean) {
  if (!q.value) {
    records.value = []
    total.value = 0
    nextCursor.value = null
    return
  }
  const seq = ++requestSeq
  if (append) loadingMore.value = true
  else {
    loading.value = true
    error.value = null
  }
  try {
    const page = await searchApi.search({
      q: q.value,
      type: type.value as SearchType,
      size: 20,
      cursor
    })
    if (seq !== requestSeq) return
    records.value = append ? [...records.value, ...page.records] : page.records
    total.value = page.total
    nextCursor.value = page.nextCursor
    tookMs.value = page.tookMs
    if (!append) {
      track({
        eventType: 'SEARCH',
        scene: 'search',
        objectType: 'keyword',
        keyword: q.value,
        extra: { resultCount: page.total, tookMs: page.tookMs }
      })
    }
  } catch (e) {
    if (seq !== requestSeq) return
    if (append) toast.error(apiErrorMessage(e, '加载更多失败，请稍后重试'))
    else error.value = apiErrorMessage(e, '搜索失败，请稍后重试')
  } finally {
    if (seq === requestSeq) {
      loading.value = false
      loadingMore.value = false
    }
  }
}

function loadMore() {
  if (nextCursor.value) run(nextCursor.value, true)
}

/** 提交搜索：同步 URL（可分享/可刷新），相同关键词时直接重发 */
function applySearch() {
  const value = draft.value.trim()
  q.value = value
  const query: Record<string, string> = {}
  if (value) query.q = value
  if (type.value !== 'all') query.type = type.value
  router.replace({ path: '/search', query })
  run(null, false)
}

function onTypeChange(value: string) {
  type.value = normalizeType(value)
  applySearch()
}

function open(hit: SearchHit) {
  if (!hit.url) return
  const [hitType, rawId] = hit.id.split(':')
  track({
    eventType: 'SEARCH_CLICK',
    scene: 'search',
    objectType: hitType as SearchEntityType,
    objectId: Number(rawId) || null
  })
  if (hit.url.startsWith('/')) router.push(hit.url)
  else window.open(hit.url, '_blank', 'noopener')
}

// 顶栏搜索跳转 /search?q=... 时同步刷新结果
watch(
  () => [route.query.q, route.query.type],
  () => {
    const nextQ = String(route.query.q ?? '').trim()
    const nextType = normalizeType(route.query.type)
    if (nextQ === q.value && nextType === type.value) return
    q.value = nextQ
    draft.value = nextQ
    type.value = nextType
    run(null, false)
  }
)

onMounted(() => run(null, false))
</script>

<style scoped>
.search-bar {
  display: flex;
  gap: 10px;
  margin-bottom: var(--aies-gap);
}
.search-input {
  max-width: 720px;
}
.type-bar {
  margin-bottom: var(--aies-gap);
}
.meta-line {
  margin: 0 0 var(--aies-gap);
  font-size: 12px;
  color: var(--aies-ink3);
}
.hit-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.hit {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  width: 100%;
  padding: 14px 16px;
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  background: var(--aies-surface);
  box-shadow: var(--aies-shadow);
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition:
    box-shadow var(--aies-t),
    border-color var(--aies-t),
    transform var(--aies-t);
}
.hit:hover {
  box-shadow: var(--aies-shadow-hover);
  border-color: var(--aies-ink4);
  transform: var(--aies-lift);
}
.hit-type {
  flex: none;
  margin-top: 2px;
  font-size: 11px;
  line-height: 18px;
  color: var(--aies-brand);
  background: var(--aies-brand-soft);
  border-radius: var(--aies-radius-pill);
  padding: 0 8px;
}
.hit-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.hit-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--aies-ink);
  line-height: 1.5;
}
.hit-snippet {
  font-size: 13px;
  color: var(--aies-ink3);
  line-height: 1.7;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.hit-score {
  flex: none;
  font: 600 12px var(--aies-mono);
  color: var(--aies-ink3);
}
.hit-title :deep(mark),
.hit-snippet :deep(mark) {
  background: var(--aies-brand-soft);
  color: var(--aies-brand);
  border-radius: 2px;
  padding: 0 1px;
}
.more {
  display: flex;
  justify-content: center;
  margin-top: var(--aies-gap-lg);
}
.dim {
  font-size: 12px;
  color: var(--aies-ink3);
}
@media (max-width: 640px) {
  .search-input {
    max-width: none;
  }
  .hit {
    padding: 12px;
  }
  .hit-score {
    display: none;
  }
}
</style>
