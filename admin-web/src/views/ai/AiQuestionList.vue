<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { Refresh, Search } from '@element-plus/icons-vue'
import { getAiLogs } from '@/api/admin-ai'
import { dateTime, display, duration, intents, label, scopes, statuses, statusGroups, tagType } from '@/utils/ai-log'
import { navigationToForm } from '@/utils/ai-navigation'
import { useAiLogs } from './useAiLogs.js'
import AiLogDetail from './AiLogDetail.vue'

const props = defineProps({ navigation: { type: Object, default: null } })
const emit = defineEmits(['clear-navigation'])
const { form, page, pageSize, data, loading, error, refresh, search, reset, changePage, changeSize } =
  useAiLogs(getAiLogs, { initialFilters: navigationToForm(props.navigation) })
const detailVisible = ref(false)
const selectedId = ref(null)
const selects = [
  { field: 'scope', title: '问题相关性', options: scopes },
  { field: 'intent', title: '问题类型', options: intents },
  { field: 'status', title: '处理状态', options: statuses },
]

function isFieldLocked(field) {
  const filters = props.navigation?.filters
  if (!filters) return false
  if (field === 'teaName') return Boolean(filters.exactTeaName && filters.teaName)
  if (field === 'status' && filters.statusGroup) return true
  return Object.hasOwn(filters, field)
}

function submit() {
  try {
    search()
  } catch (cause) {
    ElMessage.warning(cause.message)
  }
}

function handleReset() {
  if (props.navigation) emit('clear-navigation')
  else reset()
}

function showDetail(row) {
  selectedId.value = row.id
  detailVisible.value = true
}

onMounted(refresh)
</script>

<template>
  <el-form class="filters" label-position="top" @submit.prevent="submit">
    <el-form-item label="用户 ID">
      <el-input v-model="form.userId" inputmode="numeric" placeholder="请输入用户 ID" clearable />
    </el-form-item>
    <el-form-item label="请求 ID">
      <el-input v-model="form.requestId" placeholder="完整请求 ID" clearable />
    </el-form-item>
    <el-form-item label="茶叶名称">
      <el-input v-model="form.teaName" :disabled="isFieldLocked('teaName')" placeholder="例如：龙井" clearable />
    </el-form-item>
    <el-form-item v-for="item in selects" :key="item.field" :label="item.title">
      <el-input v-if="item.field === 'status' && form.statusGroup"
        :model-value="statusGroups[form.statusGroup]" disabled />
      <el-select v-else v-model="form[item.field]" :disabled="isFieldLocked(item.field)" placeholder="全部" clearable>
        <el-option v-for="(text, key) in item.options" :key="key" :value="key" :label="text" />
      </el-select>
    </el-form-item>
    <el-form-item class="dates" label="提问时间">
      <el-date-picker v-model="form.dateRange" :disabled="!!navigation" type="daterange" value-format="YYYY-MM-DD"
        start-placeholder="开始日期" end-placeholder="结束日期" range-separator="至" clearable />
    </el-form-item>
    <div class="actions">
      <el-button native-type="submit" type="primary" :icon="Search">查询</el-button>
      <el-button @click="handleReset">重置</el-button>
    </div>
  </el-form>
  <el-alert v-if="form.hasDuration" class="duration-notice" type="info" :closable="false" show-icon
    title="当前仅展示已结束且具有响应耗时的问答记录。" />

  <el-alert v-if="form.exactTeaName" class="duration-notice" type="info" :closable="false" show-icon
    :title="'当前精确查询「' + form.teaName + '」的问答记录，清除筛选后可恢复模糊查询。'" />

  <div class="toolbar">
    <span v-if="error">查询失败</span>
    <span v-else-if="loading">正在查询…</span>
    <span v-else>共 {{ data?.total ?? 0 }} 条记录</span>
    <el-button :icon="Refresh" :loading="loading" @click="refresh">刷新</el-button>
  </div>

  <div v-if="error" class="failure">
    <el-alert :title="error" type="error" :closable="false" show-icon />
    <el-button @click="refresh">重新加载</el-button>
  </div>
  <template v-else>
    <el-table v-loading="loading" :data="data?.list ?? []" row-key="id" stripe>
      <el-table-column label="提问时间" width="172">
        <template #default="{ row }">{{ dateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column prop="userId" label="用户 ID" min-width="85" show-overflow-tooltip />
      <el-table-column label="茶叶名称" min-width="110" show-overflow-tooltip>
        <template #default="{ row }">{{ display(row.teaName) }}</template>
      </el-table-column>
      <el-table-column label="问题相关性" width="128">
        <template #default="{ row }">
          <el-tag v-if="row.scope" :type="tagType(row.scope)">{{ label(scopes, row.scope) }}</el-tag>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="问题类型" min-width="120">
        <template #default="{ row }">{{ label(intents, row.intent) }}</template>
      </el-table-column>
      <el-table-column label="处理状态" width="132">
        <template #default="{ row }">
          <el-tag :type="tagType(row.status)">{{ label(statuses, row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="重试次数" width="90" align="center">
        <template #default="{ row }">
          <span :class="{ retried: row.retryCount > 0 }">{{ display(row.retryCount) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="处理耗时" width="108">
        <template #default="{ row }">{{ duration(row.durationMs) }}</template>
      </el-table-column>
      <el-table-column label="操作" fixed="right" align="center" width="74">
        <template #default="{ row }">
          <el-button link type="primary" :disabled="loading" @click="showDetail(row)">详情</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <el-empty v-if="!loading" description="暂无符合条件的问答记录" :image-size="86" />
      </template>
    </el-table>
    <el-pagination v-if="data?.total" class="pager" background
      :current-page="page" :page-size="pageSize" :page-sizes="[10, 20, 50, 100]" :total="data.total"
      layout="total, sizes, prev, pager, next, jumper"
      @update:current-page="changePage" @update:page-size="changeSize" />
  </template>
  <AiLogDetail v-model="detailVisible" :log-id="selectedId" />
</template>

<style scoped>
.duration-notice { margin-top: 14px; }
.filters {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px 18px;
  padding: 18px 20px;
  border: 1px solid #e4ebe5;
  border-radius: 10px;
  background: #f7faf7;
}
.filters .el-form-item { min-width: 0; margin: 0; }
.filters :deep(.el-form-item__label) { color: #405b4e; font-size: 13px; margin-bottom: 5px; }
.dates { grid-column: span 2; }
.dates :deep(.el-date-editor) { width: 100%; min-width: 0; }
.actions { grid-column: 1 / -1; text-align: right; }
.toolbar, .failure { display: flex; align-items: center; justify-content: space-between; gap: 14px; }
.toolbar { margin: 20px 0 12px; font-size: 14px; color: #486555; }
.el-table { --el-table-header-bg-color: #f2f6f3; --el-table-header-text-color: #405b4e; }
.retried { color: #a45c11; font-weight: 600; }
.pager { justify-content: flex-end; margin-top: 20px; }
@media (max-width: 1450px) {
  .filters { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .actions { grid-column: 3; align-self: end; }
}
</style>
