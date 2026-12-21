<template>
  <!-- 规则推荐位：无推荐时整块不渲染（空态交给页面本身） -->
  <section v-if="items.length" ref="root" class="rec">
    <header class="rec-head">
      <h3 class="rec-title">{{ title }}</h3>
      <el-button link type="primary" :aria-expanded="showStats" @click="toggleStats">
        {{ showStats ? '收起推荐依据' : '查看推荐依据' }}
      </el-button>
    </header>
    <div v-if="showStats" class="rec-hint">
      本人近 24 小时最多 500 条行为。临期任务优先，结合任务互动、搜索匹配和热度排序。
      <p v-if="stats">
        浏览 {{ stats.views }} 次 · 搜索 {{ stats.searches }} 次 · 推荐曝光 {{ stats.impressions }} 次 ·
        点击 {{ stats.clicks }} 次 · 点击率 {{ stats.impressions ? (stats.ctr * 100).toFixed(1) + '%' : '—' }}
      </p>
      <p v-else>{{ statsError ? '统计暂不可用' : '正在读取统计…' }}</p>
    </div>
    <ul class="rec-list">
      <li v-for="(item, index) in items" :key="`${item.objectType}:${item.objectId}`">
        <button class="rec-item" type="button" @click="open(item, index)">
          <span class="rec-item-main">
            <span class="rec-item-title">{{ item.title }}</span>
            <span class="rec-item-sub">{{ item.subtitle }}</span>
          </span>
          <span class="rec-reason">{{ item.reason }}</span>
        </button>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { recommendApi, type RecommendItem, type RecommendScene, type MyFeatures } from '@/api/recommend'
import { onRealtimeEvent, realtimeConnected } from '@/utils/realtime'
import { track } from '@/utils/track'

const props = withDefaults(
  defineProps<{
    scene: RecommendScene
    objectId?: number
    q?: string
    title?: string
    limit?: number
  }>(),
  { title: '为你推荐', limit: 5 }
)

const router = useRouter()
const items = ref<RecommendItem[]>([])
const root = ref<HTMLElement | null>(null)
let observer: IntersectionObserver | null = null
let impressionTimer: ReturnType<typeof setTimeout> | null = null
let impressed = false

const showStats = ref(false)
const stats = ref<MyFeatures | null>(null)
const statsError = ref(false)
async function refreshStats() {
  if (!showStats.value) return
  statsError.value = false
  try {
    stats.value = await recommendApi.myFeatures()
  } catch {
    stats.value = null
    statsError.value = true
  }
}
function toggleStats() {
  showStats.value = !showStats.value
  void refreshStats()
}
let version = 0
let refresh: number | undefined
function scheduleUpdate() {
  if (refresh !== undefined) return
  refresh = window.setTimeout(() => {
    refresh = undefined
    void refreshStats()
    void load()
  }, 600)
}
const unsubscribe = onRealtimeEvent(event => {
  if (event.type === 'recommend.updated') scheduleUpdate()
})
watch(realtimeConnected, online => { if (online) scheduleUpdate() })
async function load(): Promise<void> {
  const request = ++version
  clearImpression()
  observer?.disconnect()
  try {
    const result = await recommendApi.get({
      scene: props.scene,
      objectId: props.objectId,
      q: props.q,
      limit: props.limit
    })
    if (request !== version) return
    const next = result.items ?? []
    if (next.map(item => item.objectId).join() !== items.value.map(item => item.objectId).join()) {
      impressed = false
    }
    items.value = next
    await nextTick()
    if (request === version) observe()
  } catch {
    if (request !== version) return
    items.value = []
    observer?.disconnect()
    observer = null
  }
}

/** 清掉上一轮曝光计时，避免旧计时器把新结果记成曝光 */
function clearImpression(): void {
  if (impressionTimer) {
    clearTimeout(impressionTimer)
    impressionTimer = null
  }
}

/** 推荐位进入视口满 1 秒才记曝光，避免"渲染但没看到"污染 CTR 分母 */
function observe(): void {
  observer?.disconnect()
  if (!root.value || !items.value.length) return
  observer = new IntersectionObserver(
    (entries) => {
      const visible = entries.some((entry) => entry.isIntersecting && entry.intersectionRatio >= 0.5)
      if (visible && !impressed && !impressionTimer) {
        impressionTimer = setTimeout(() => {
          impressionTimer = null
          if (impressed) return
          impressed = true
          items.value.forEach((item, index) => {
            track({
              eventType: 'RECOMMEND_IMPRESSION',
              scene: 'recommend',
              objectType: item.objectType,
              objectId: item.objectId,
              extra: { position: index + 1, recommendScene: props.scene }
            })
          })
        }, 1000)
      } else if (!visible && impressionTimer) {
        clearImpression()
      }
    },
    { threshold: 0.5 }
  )
  observer.observe(root.value)
}

function open(item: RecommendItem, index: number): void {
  track({
    eventType: 'RECOMMEND_CLICK',
    scene: 'recommend',
    objectType: item.objectType,
    objectId: item.objectId,
    extra: { position: index + 1, recommendScene: props.scene }
  })
  if (item.url?.startsWith('/')) router.push(item.url)
}

watch(() => [props.scene, props.objectId, props.q, props.limit], () => void load())
onMounted(load)
onBeforeUnmount(() => {
  version++
  unsubscribe()
  window.clearTimeout(refresh)
  observer?.disconnect()
  clearImpression()
})
</script>

<style scoped>
.rec {
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius-lg);
  background: var(--aies-surface);
  padding: 14px 16px;
  margin-bottom: var(--aies-gap);
}
.rec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}
.rec-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--aies-ink);
}
.rec-hint {
  font-size: 12px;
  color: var(--aies-ink3);
}
.rec-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rec-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
  padding: 10px 12px;
  border: 1px solid var(--aies-border);
  border-radius: var(--aies-radius);
  background: var(--aies-paper);
  text-align: left;
  font-family: inherit;
  cursor: pointer;
  transition:
    border-color var(--aies-t),
    box-shadow var(--aies-t);
}
.rec-item:hover {
  border-color: var(--aies-ink3);
  box-shadow: var(--aies-shadow-hover);
}
.rec-item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.rec-item-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--aies-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rec-item-sub {
  font-size: 12px;
  color: var(--aies-ink3);
}
.rec-reason {
  flex: none;
  font-size: 11px;
  line-height: 18px;
  color: var(--aies-brand);
  background: var(--aies-brand-soft);
  border-radius: var(--aies-radius-pill);
  padding: 0 8px;
}
</style>
