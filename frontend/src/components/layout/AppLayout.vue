<template>
  <!-- 应用外壳（WP8-C1）：左侧功能模块导航 + 右侧模块页面
       模块按角色/权限生成；下钻页（提交/报告/复核台）在同一外壳内以新窗口打开 -->
  <div class="shell">
    <aside class="side">
      <div class="brand">
        <div class="mark">A</div>
        <div class="brand-text">
          <b>AIES</b>
          <small>教学AI检查评价系统</small>
        </div>
        <NotificationBell class="brand-bell" />
      </div>

      <nav class="nav">
        <div v-for="g in groups" :key="g.label" class="group">
          <p class="group-label">{{ g.label }}</p>
          <router-link
            v-for="item in g.items"
            :key="item.key"
            :to="item.to"
            class="nav-item"
            :class="{ active: isActive(item) }"
            :title="item.label"
          >
            <NavIcon :name="item.icon" />
            <span class="nav-text">{{ item.label }}</span>
            <span v-if="item.key === 'messages' && chatStore.totalUnread > 0" class="nav-badge">
              {{ chatStore.totalUnread > 99 ? '99+' : chatStore.totalUnread }}
            </span>
            <span v-if="item.newWindow" class="nav-ext" aria-hidden="true">↗</span>
          </router-link>
        </div>
      </nav>
    </aside>

    <main class="content">
      <div v-if="!isModulesPage && !isSearchPage" class="content-topbar">
        <GlobalSearch class="topbar-search" />
        <UserBadge />
      </div>
      <router-view />
    </main>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useChatStore } from '@/stores/chat'
import NavIcon from '@/components/ui/NavIcon.vue'
import UserBadge from '@/components/layout/UserBadge.vue'
import NotificationBell from '@/components/layout/NotificationBell.vue'
import GlobalSearch from '@/components/layout/GlobalSearch.vue'

interface ModuleItem {
  key: string
  label: string
  icon: string
  to: string
  newWindow?: boolean
  match: (path: string) => boolean
}
interface ModuleGroup {
  label: string
  items: ModuleItem[]
}

const route = useRoute()
const auth = useAuthStore()
const chatStore = useChatStore()
const isModulesPage = computed(() => route.path === '/modules')
/** 搜索页自带输入框，隐藏顶栏搜索避免双输入 */
const isSearchPage = computed(() => route.path === '/search')
/** 入口可见性按权限点（chat:use）而非角色硬编码 */
const canUseChat = computed(() => (auth.me?.permissions ?? []).includes('chat:use'))

/** 左侧模块栏：功能模块 + 文件中心（仅管理员）+ 个人中心 */
const groups = computed<ModuleGroup[]>(() => {
  const items: ModuleItem[] = [
    {
      key: 'screen',
      label: '数据大屏',
      icon: 'chart',
      to: '/screen',
      match: (p) => p === '/screen'
    },
    {
      key: 'search',
      label: '全文搜索',
      icon: 'search',
      to: '/search',
      match: (p) => p === '/search'
    },
    {
      key: 'modules',
      label: '功能模块',
      icon: 'dashboard',
      to: '/modules',
      match: (p) =>
        p === '/modules' ||
        p === '/tasks' ||
        p === '/tasks/manage' ||
        p === '/submissions' ||
        p === '/my-evaluations' ||
        p === '/review' ||
        /^\/tasks\/\d+\/submit$/.test(p) ||
        /^\/evaluations\/\d+(\/review)?$/.test(p)
    }
  ]
  if (canUseChat.value) {
    items.push({
      key: 'messages',
      label: '消息',
      icon: 'chat',
      to: '/messages',
      match: (p) => p === '/messages'
    })
  }
  if (auth.role === 'ADMIN') {
    items.push({
      key: 'files',
      label: '文件中心',
      icon: 'files',
      to: '/files',
      match: (p) => p === '/files'
    })
  }
  items.push({
    key: 'account',
    label: '个人中心',
    icon: 'user',
    to: '/account',
    match: (p) => p === '/account' || p === '/change-password'
  })
  return [{ label: '工作区', items }]
})

function isActive(item: ModuleItem): boolean {
  return item.match(route.path)
}
</script>

<style scoped>
.shell {
  display: flex;
  min-height: 100vh;
  background: var(--aies-paper);
}
.side {
  width: 236px;
  flex: none;
  display: flex;
  flex-direction: column;
  background: var(--aies-surface);
  border-right: 1px solid var(--aies-border);
  position: sticky;
  top: 0;
  height: 100vh;
}
.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 20px 18px 16px;
}
.mark {
  width: 36px;
  height: 36px;
  flex: none;
  border-radius: 10px;
  background: var(--aies-brand);
  color: #fff;
  display: grid;
  place-items: center;
  font: 700 17px var(--aies-mono, monospace);
}
.brand-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.brand-text b {
  font-size: 15px;
  color: var(--aies-ink);
  letter-spacing: 0.02em;
}
.brand-text small {
  font-size: 11px;
  color: var(--aies-ink3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.brand-bell {
  margin-left: auto;
}
.nav {
  flex: 1;
  overflow-y: auto;
  padding: 4px 10px 16px;
}
.group + .group {
  margin-top: 14px;
}
.group-label {
  margin: 0 0 6px;
  padding: 0 10px;
  font-size: 11px;
  letter-spacing: 0.12em;
  color: var(--aies-ink3);
}
.nav-item {
  position: relative;
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  min-height: 44px;
  box-sizing: border-box;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--aies-ink2);
  font-size: 13.5px;
  font-family: inherit;
  text-align: left;
  text-decoration: none;
  cursor: pointer;
  transition:
    background var(--aies-t),
    color var(--aies-t);
}
.nav-item + .nav-item {
  margin-top: 2px;
}
.nav-item:hover {
  background: var(--aies-paper);
  color: var(--aies-ink);
}
.nav-item.active {
  background: var(--aies-brand-soft, #f7ede6);
  color: var(--aies-brand);
  font-weight: 600;
}
.nav-item.active::before {
  content: '';
  position: absolute;
  left: -10px;
  top: 8px;
  bottom: 8px;
  width: 3px;
  border-radius: 0 3px 3px 0;
  background: var(--aies-brand);
}
.nav-text {
  flex: 1;
  white-space: nowrap;
}
.nav-ext {
  font-size: 11px;
  color: var(--aies-ink3);
}
.nav-badge {
  flex: none;
  min-width: 17px;
  height: 17px;
  padding: 0 5px;
  border-radius: 9px;
  background: var(--aies-brand);
  color: #fff;
  font-size: 10.5px;
  line-height: 17px;
  text-align: center;
}
.content-topbar {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding: 10px 18px 0;
}
.topbar-search {
  flex: 1;
  max-width: 420px;
  margin-right: auto;
}
.content {
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  height: 100vh;
}

@media (max-width: 900px) {
  .side {
    width: 72px;
  }
  .brand {
    justify-content: center;
    padding: 16px 8px 12px;
  }
  .brand-text,
  .group-label,
  .nav-text,
  .nav-ext {
    display: none;
  }
  .nav {
    padding: 4px 8px 12px;
  }
  .nav-item {
    justify-content: center;
    padding: 10px 0;
  }
  .content-topbar {
    padding: 8px 10px 0;
  }
}
</style>
