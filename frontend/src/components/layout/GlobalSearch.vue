<template>
  <!-- 全局搜索：顶栏入口 + 300ms 防抖联想 + 键盘导航（↑/↓/Enter/Esc）
       结果页 /search 负责完整检索与 search_after 翻页 -->
  <div ref="root" class="global-search">
    <el-input
      ref="inputRef"
      v-model="keyword"
      class="gs-input"
      placeholder="搜索任务、提交、评价、用户"
      aria-label="全局搜索：任务、提交、评价、用户"
      clearable
      role="combobox"
      :aria-expanded="panelOpen"
      aria-controls="gs-panel"
      aria-autocomplete="list"
      @focus="onFocus"
      @keydown.down.prevent="move(1)"
      @keydown.up.prevent="move(-1)"
      @keydown.enter.prevent="onEnter"
      @keydown.esc.prevent="close"
    >
      <template #prefix>
        <span class="gs-icon" aria-hidden="true">⌕</span>
      </template>
      <template #suffix>
        <kbd v-if="!keyword" class="gs-kbd" aria-hidden="true">Ctrl K</kbd>
      </template>
    </el-input>

    <div v-if="panelOpen" id="gs-panel" class="gs-panel" role="listbox">
      <p v-if="loading" class="gs-hint">搜索中…</p>
      <button v-else-if="error" class="gs-hint gs-error" type="button" @click="runSuggest()">
        {{ error }}
      </button>
      <template v-else>
        <p v-if="!suggestions.length" class="gs-hint">没有匹配项，按 Enter 查看全部结果</p>
        <button
          v-for="(item, index) in suggestions"
          :key="`${item.type}-${item.text}-${index}`"
          class="gs-item"
          :class="{ active: index === activeIndex }"
          type="button"
          role="option"
          :aria-selected="index === activeIndex"
          @mouseenter="activeIndex = index"
          @mousedown.prevent="choose(item)"
        >
          <span class="gs-type">{{ TYPE_LABELS[item.type] || item.type }}</span>
          <span class="gs-text" v-html="highlight(item.text)" />
          <span v-if="item.count > 0" class="gs-count">{{ item.count }}</span>
        </button>
        <button class="gs-all" type="button" @mousedown.prevent="goSearch">
          查看全部结果 →
        </button>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { searchApi, type SearchEntityType, type SearchSuggestion } from '@/api/search'
import { apiErrorMessage } from '@/utils/error'

const TYPE_LABELS: Record<SearchEntityType, string> = {
  task: '任务',
  submission: '提交',
  evaluation: '评价',
  user: '用户'
}

const router = useRouter()
const root = ref<HTMLElement | null>(null)
const inputRef = ref<{ focus: () => void } | null>(null)
const keyword = ref('')
const suggestions = ref<SearchSuggestion[]>([])
const panelOpen = ref(false)
const loading = ref(false)
const error = ref<string | null>(null)
const activeIndex = ref(-1)

let debounceTimer: number | undefined
let requestSeq = 0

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
  const kw = keyword.value.trim()
  if (!kw) return safe
  const pattern = kw.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  return safe.replace(new RegExp(pattern, 'gi'), (matched) => `<mark>${matched}</mark>`)
}

/** 请求联想：用序号丢弃过期响应，避免慢请求覆盖新结果 */
async function runSuggest() {
  const query = keyword.value.trim()
  if (!query) return
  const seq = ++requestSeq
  loading.value = true
  error.value = null
  panelOpen.value = true
  try {
    const page = await searchApi.suggest(query, 8)
    if (seq !== requestSeq) return
    suggestions.value = page.records
  } catch (e) {
    if (seq !== requestSeq) return
    suggestions.value = []
    error.value = apiErrorMessage(e, '联想加载失败，可回车直接搜索')
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

watch(keyword, () => {
  window.clearTimeout(debounceTimer)
  activeIndex.value = -1
  const query = keyword.value.trim()
  if (!query) {
    suggestions.value = []
    error.value = null
    loading.value = false
    panelOpen.value = false
    return
  }
  panelOpen.value = true
  debounceTimer = window.setTimeout(runSuggest, 300)
})

function onFocus() {
  if (keyword.value.trim()) panelOpen.value = true
}

function close() {
  panelOpen.value = false
  activeIndex.value = -1
}

function goSearch() {
  const query = keyword.value.trim()
  if (!query) return
  close()
  router.push({ path: '/search', query: { q: query } })
}

function choose(item: SearchSuggestion) {
  close()
  router.push(item.url || { path: '/search', query: { q: keyword.value.trim() } })
}

function move(delta: number) {
  if (!panelOpen.value) {
    panelOpen.value = true
    return
  }
  const total = suggestions.value.length
  if (!total) return
  activeIndex.value = (activeIndex.value + delta + total) % total
}

function onEnter() {
  const item = suggestions.value[activeIndex.value]
  if (panelOpen.value && activeIndex.value >= 0 && item) choose(item)
  else goSearch()
}

function onDocumentDown(event: MouseEvent) {
  if (!root.value?.contains(event.target as Node)) close()
}

function onShortcut(event: KeyboardEvent) {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    inputRef.value?.focus()
  }
}

onMounted(() => {
  document.addEventListener('mousedown', onDocumentDown)
  document.addEventListener('keydown', onShortcut)
})

onBeforeUnmount(() => {
  window.clearTimeout(debounceTimer)
  document.removeEventListener('mousedown', onDocumentDown)
  document.removeEventListener('keydown', onShortcut)
})
</script>

<style scoped>
.global-search {
  position: relative;
  flex: 1;
  max-width: 420px;
  min-width: 0;
}
.gs-input {
  width: 100%;
}
.gs-icon {
  font-size: 15px;
  color: var(--aies-ink3);
}
.gs-kbd {
  font: 600 10.5px var(--aies-mono);
  color: var(--aies-ink3);
  border: 1px solid var(--aies-border);
  border-radius: 4px;
  padding: 1px 5px;
  background: var(--aies-paper);
}
.gs-panel {
  position: absolute;
  z-index: 40;
  top: calc(100% + 6px);
  left: 0;
  right: 0;
  max-height: 380px;
  overflow-y: auto;
  background: var(--aies-surface);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  box-shadow: var(--aies-shadow-lg);
  padding: 6px;
}
.gs-hint {
  margin: 0;
  padding: 10px 12px;
  font-size: 13px;
  color: var(--aies-ink3);
}
.gs-error {
  display: block;
  width: 100%;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
  color: var(--aies-danger);
}
.gs-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 10px;
  border: none;
  border-radius: var(--aies-radius);
  background: transparent;
  color: var(--aies-ink2);
  font-family: inherit;
  font-size: 13.5px;
  text-align: left;
  cursor: pointer;
}
.gs-item.active,
.gs-item:hover {
  background: var(--aies-brand-soft);
  color: var(--aies-ink);
}
.gs-type {
  flex: none;
  font-size: 11px;
  color: var(--aies-brand);
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-pill);
  padding: 0 7px;
  line-height: 18px;
}
.gs-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.gs-count {
  flex: none;
  font-size: 11.5px;
  color: var(--aies-ink3);
}
.gs-all {
  width: 100%;
  margin-top: 4px;
  padding: 9px 10px;
  border: none;
  border-top: 1px solid var(--aies-border);
  background: transparent;
  color: var(--aies-brand);
  font-family: inherit;
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}
.gs-all:hover {
  background: var(--aies-paper);
}
.gs-text :deep(mark) {
  background: var(--aies-brand-soft);
  color: var(--aies-brand);
  border-radius: 2px;
  padding: 0 1px;
}
@media (max-width: 640px) {
  .global-search {
    max-width: none;
  }
}
</style>
