<template>
  <details class="archive">
    <summary>跨实例日志检索与导出</summary>
    <form @submit.prevent="search">
      <input type="date" aria-label="日志日期" v-model="day" required />
      <select v-model="level" aria-label="日志级别">
        <option value="">所有级别</option>
        <option v-for="entry in ['ERROR','WARN','INFO','DEBUG']" :key="entry">{{ entry }}</option>
      </select>
      <input v-model.trim="trace" maxlength="64" placeholder="完整 TraceId（X-Request-Id）" aria-label="请求编号"/>
      <input v-model.trim="keyword" maxlength="100" placeholder="关键词或异常名称" aria-label="日志关键词"/>
      <el-button native-type="submit" type="primary" :loading="busy">查询文件</el-button>
      <el-button :disabled="!result?.rows.length || busy" @click="download">导出结果</el-button>
    </form>
    <p class="note">每个实例读取所选日期最近 4 MiB，合并显示最近 200 条匹配记录。点击请求编号可精确检索。</p>
    <p role="alert" v-if="error">{{ error }}</p>
    <template v-if="result">
      <p role="status">匹配结果 {{ result.rows.length }} 条 · 错误 {{ result.errors }} 条 · 慢请求 {{ result.slow }} 条</p>
      <p v-for="note in result.notices" :key="note" class="note">{{ note }}</p>
      <div class="entries">
        <article v-for="(row,index) in result.rows" :key="index">
          <header>
            <strong :class="{ red: row.level === 'ERROR' }">{{ row.level }}</strong>
            <span>{{ row.instance }} · {{ row.time }}</span>
            <button type="button" v-if="row.traceId" @click="focusTrace(row.traceId)">{{ row.traceId }}</button>
            <el-button size="small" @click="copy(row)">复制详情</el-button>
          </header>
          <pre>{{ row.message }}</pre>
        </article>
      </div>
    </template>
  </details>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { adminApi, type ArchivePage, type ArchiveRow } from '@/api/admin'
const now = new Date()
const day = ref(new Date(now.getTime() - now.getTimezoneOffset()*60000).toISOString().slice(0,10))
const level = ref('')
const trace = ref('')
const keyword = ref('')
const busy = ref(false)
const error = ref('')
const result = ref<ArchivePage>()
async function search() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  result.value = undefined
  try {
    result.value = await adminApi.archiveLogs({
      date: day.value, level: level.value, traceId: trace.value, keyword: keyword.value
    })
  } catch {
    error.value = '日志检索失败，请核对访问权限或稍后重试。'
  } finally {
    busy.value = false
  }
}
function focusTrace(id: string) {
  trace.value = id
  level.value = keyword.value = ''
  void search()
}
function download() {
  if (!result.value) return
  const file = new Blob([JSON.stringify(result.value, null, 2)], { type: 'application/json' })
  const link = document.createElement('a')
  link.href = URL.createObjectURL(file)
  link.download = 'aies-logs-' + Date.now() + '.json'
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}
async function copy(row: ArchiveRow) {
  try {
    await navigator.clipboard.writeText(JSON.stringify(row, null, 2))
    ElMessage.success('已复制脱敏日志')
  } catch {
    ElMessage.warning('无法访问剪贴板，请手动复制')
  }
}
</script>
<style scoped>
.archive { padding: 14px; border: 1px solid var(--aies-border); border-radius: 12px; font-size: 13px; }
summary { font-weight: 600; cursor: pointer; }
form, header { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
form { margin-top: 12px; }
input, select { border: 1px solid var(--aies-border); border-radius: 6px; padding: 8px; max-width: 100%; }
.note { color: var(--aies-ink3); }
.red, [role=alert] { color: var(--aies-danger); }
.entries { max-height: 48vh; overflow: auto; }
article { padding: 12px 0; border-top: 1px solid var(--aies-border); }
header button { cursor: pointer; overflow-wrap: anywhere; color: var(--aies-brand); }
pre { white-space: pre-wrap; overflow-wrap: anywhere; margin: 6px 0; }
</style>
