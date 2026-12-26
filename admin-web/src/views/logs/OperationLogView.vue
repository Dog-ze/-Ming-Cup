<script setup>
import { isCanceledAdminRequest } from '@/utils/request'
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getOperationLogs } from '@/api/admin-operation-logs'

const filters = reactive({
  adminId: undefined,
  module: undefined,
  action: undefined,
  dateRange: [],
})

const moduleOptions = [
  { value: 'auth', label: '登录会话' },
  { value: 'user', label: '用户管理' },
  { value: 'tea', label: '茶叶知识库' },
  { value: 'pairing_rule', label: '茶食规则' },
  { value: 'pairing_store', label: '店铺与推广' },
]

const actionOptions = [
  { value: 'login', label: '登录' },
  { value: 'logout', label: '退出登录' },
  { value: 'create', label: '新增' },
  { value: 'update', label: '编辑' },
  { value: 'enable', label: '启用/上架' },
  { value: 'disable', label: '停用/下架' },
  { value: 'promotion', label: '推广设置' },
  { value: 'delete', label: '删除' },
]

const rows = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(10)
const loading = ref(false)
const errorMessage = ref('')
const detailDialogVisible = ref(false)
const selectedRow = ref(null)

function queryParams() {
  const [startDate, endDate] = filters.dateRange || []
  return {
    page: page.value,
    pageSize: pageSize.value,
    adminId: filters.adminId || undefined,
    module: filters.module || undefined,
    action: filters.action || undefined,
    startDate: startDate || undefined,
    endDate: endDate || undefined,
  }
}

let listRequest = 0

async function loadLogs(resetPage = false) {
  const requestId = ++listRequest
  if (resetPage) page.value = 1
  loading.value = true
  errorMessage.value = ''

  try {
    const data = await getOperationLogs(queryParams())
    if (requestId !== listRequest) return
    rows.value = data.list
    total.value = data.total
  } catch (error) {
    if (requestId !== listRequest || isCanceledAdminRequest(error)) return
    errorMessage.value = error.message || '操作日志加载失败，请稍后重试'
    ElMessage.error(errorMessage.value)
  } finally {
    if (requestId === listRequest) loading.value = false
  }
}

function resetFilters() {
  filters.adminId = undefined
  filters.module = undefined
  filters.action = undefined
  filters.dateRange = []
  loadLogs(true)
}

function moduleLabel(module) {
  return moduleOptions.find((item) => item.value === module)?.label || module
}

function actionLabel(action) {
  return actionOptions.find((item) => item.value === action)?.label || action
}

function adminLabel(row) {
  return row.adminDisplayName || row.adminUsername || `管理员 #${row.adminId}`
}

function formatDetail(detail) {
  if (!detail || detail === '{}') return '本次操作没有额外摘要。'
  try {
    return JSON.stringify(JSON.parse(detail), null, 2)
  } catch {
    return '历史日志摘要格式异常，无法格式化显示。'
  }
}

function openDetail(row) {
  selectedRow.value = row
  detailDialogVisible.value = true
}

onMounted(() => loadLogs())
</script>

<template>
  <section>
    <h1>操作日志</h1>
    <p class="sub-title">仅用于追溯后台关键操作，日志不能在此页面修改或删除。</p>

    <el-alert
      v-if="errorMessage && rows.length"
      :title="errorMessage"
      type="error"
      show-icon
      closable
      class="error-alert"
      @close="errorMessage = ''"
    />

    <el-card shadow="never" class="filter-card">
      <el-input-number
        v-model="filters.adminId"
        :min="1"
        :precision="0"
        controls-position="right"
        placeholder="管理员 ID"
      />
      <el-select v-model="filters.module" clearable placeholder="全部模块">
        <el-option v-for="item in moduleOptions" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-select v-model="filters.action" clearable placeholder="全部动作">
        <el-option v-for="item in actionOptions" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-date-picker
        v-model="filters.dateRange"
        type="daterange"
        value-format="YYYY-MM-DD"
        range-separator="至"
        start-placeholder="开始日期"
        end-placeholder="结束日期"
      />
      <el-button type="primary" :loading="loading" @click="loadLogs(true)">查询</el-button>
      <el-button @click="resetFilters">重置</el-button>
    </el-card>

    <el-table v-loading="loading" :data="rows" stripe empty-text="暂无符合条件的操作日志">
      <el-table-column label="操作时间" prop="createdAt" width="180" />
      <el-table-column label="管理员" min-width="145">
        <template #default="{ row }">
          {{ adminLabel(row) }}（ID：{{ row.adminId }}）
        </template>
      </el-table-column>
      <el-table-column label="模块" width="130">
        <template #default="{ row }"><el-tag type="success">{{ moduleLabel(row.module) }}</el-tag></template>
      </el-table-column>
      <el-table-column label="动作" width="120">
        <template #default="{ row }"><el-tag>{{ actionLabel(row.action) }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="targetId" label="目标 ID" width="105" align="center" />
      <el-table-column label="操作摘要" min-width="150">
        <template #default="{ row }">
          <el-button link type="primary" @click="openDetail(row)">查看摘要</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-pagination
      v-model:current-page="page"
      v-model:page-size="pageSize"
      :total="total"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      class="pager"
      @size-change="() => loadLogs(true)"
      @current-change="() => loadLogs()"
    />

    <el-dialog v-model="detailDialogVisible" title="操作摘要" width="560px">
      <el-descriptions v-if="selectedRow" :column="1" border>
        <el-descriptions-item label="管理员">{{ adminLabel(selectedRow) }}</el-descriptions-item>
        <el-descriptions-item label="模块">{{ moduleLabel(selectedRow.module) }}</el-descriptions-item>
        <el-descriptions-item label="动作">{{ actionLabel(selectedRow.action) }}</el-descriptions-item>
        <el-descriptions-item label="目标 ID">{{ selectedRow.targetId }}</el-descriptions-item>
        <el-descriptions-item label="操作时间">{{ selectedRow.createdAt }}</el-descriptions-item>
      </el-descriptions>
      <pre class="detail-json">{{ formatDetail(selectedRow?.detail) }}</pre>
    </el-dialog>
  </section>
</template>

<style scoped>
h1 { margin: 0; color: #213a31; font-size: 24px; }
.sub-title { margin: 10px 0 20px; color: #83968b; }
.error-alert { margin-bottom: 16px; }
.filter-card { display: flex; flex-wrap: wrap; gap: 12px; margin-bottom: 16px; }
.filter-card .el-input-number { width: 150px; }
.filter-card .el-select { width: 150px; }
.pager { justify-content: flex-end; margin-top: 16px; }
.detail-json { max-height: 260px; margin: 16px 0 0; padding: 12px; overflow: auto; border-radius: 6px; background: #f5f7f4; color: #40574b; font-family: Consolas, Monaco, monospace; white-space: pre-wrap; word-break: break-all; }
@media (max-width: 900px) {
  .filter-card > * { width: 100% !important; }
}
</style>
