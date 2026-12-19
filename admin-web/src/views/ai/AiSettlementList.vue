<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { getAiSettlementDetail, getAiSettlements } from '@/api/admin-ai'
import { isCanceledAdminRequest } from '@/utils/request'
import { dateTime, display } from '@/utils/ai-log'

const statuses = {
  PROCESSING: { label: '处理中', type: 'info' },
  SUCCESS: { label: '已成功', type: 'success' },
  REFUND_PENDING: { label: '等待退款', type: 'warning' },
  REFUNDING: { label: '退款中', type: 'warning' },
  REFUNDED: { label: '已退款', type: 'success' },
  REVIEW_REQUIRED: { label: '待人工核对', type: 'danger' },
}
const pointTypes = { AI_CHAT_DEBIT: 'AI 问答扣分', AI_CHAT_REFUND: 'AI 问答退款' }
const pointStatuses = { SUCCESS: '成功', PENDING: '处理中', FAILED: '失败', REFUNDED: '已退款' }
const emptyFilters = () => ({ userId: '', requestId: '', status: '', onlyAbnormal: true })

const form = reactive(emptyFilters())
let applied = emptyFilters()
const page = ref(1)
const pageSize = ref(10)
const data = ref(null)
const loading = ref(false)
const error = ref('')
let listController = null

const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detail = ref(null)
let detailController = null
let detailSequence = 0

const statusInfo = (value) => statuses[value] || { label: display(value), type: 'info' }
const reason = (row) => [row.errorReason, row.refundErrorReason].filter(Boolean).join('；') || '—'
const clean = (value) => String(value ?? '').trim()

async function refresh() {
  listController?.abort()
  const controller = new AbortController()
  listController = controller
  loading.value = true
  error.value = ''
  try {
    const result = await getAiSettlements({
      page: page.value,
      pageSize: pageSize.value,
      userId: clean(applied.userId) || undefined,
      requestId: clean(applied.requestId) || undefined,
      status: applied.status || undefined,
      onlyAbnormal: applied.onlyAbnormal,
    }, controller.signal)
    if (listController !== controller) return
    data.value = result
  } catch (failure) {
    if (isCanceledAdminRequest(failure) || listController !== controller) return
    error.value = failure?.message || '结算记录加载失败，请重试'
  } finally {
    if (listController === controller) loading.value = false
  }
}

function search() {
  applied = { ...form }
  page.value = 1
  refresh()
}

function reset() {
  Object.assign(form, emptyFilters())
  search()
}

function changePage(next) {
  page.value = next
  refresh()
}

function changeSize(next) {
  pageSize.value = next
  page.value = 1
  refresh()
}

function closeDetail() {
  detailController?.abort()
  detailSequence += 1
  detailController = null
  detailLoading.value = false
}

async function openDetail(row) {
  detailVisible.value = true
  detail.value = null
  detailError.value = ''
  detailLoading.value = true
  closeDetail()
  detailVisible.value = true
  detailLoading.value = true
  const sequence = ++detailSequence
  const controller = new AbortController()
  detailController = controller
  try {
    const result = await getAiSettlementDetail(row.id, controller.signal)
    if (sequence !== detailSequence) return
    detail.value = result
  } catch (failure) {
    if (isCanceledAdminRequest(failure) || sequence !== detailSequence) return
    detailError.value = failure?.message || '结算详情加载失败，请重试'
  } finally {
    if (sequence === detailSequence) detailLoading.value = false
  }
}

function retryDetail() {
  if (detail.value?.id) return
  const row = data.value?.list?.find(item => item.id === lastDetailId)
  if (row) openDetail(row)
}
let lastDetailId = null

onMounted(refresh)
onBeforeUnmount(() => {
  listController?.abort()
  detailController?.abort()
  detailSequence += 1
})
</script>

<template>
  <div class="settlements">
    <el-alert type="info" :closable="false" show-icon
      title="本页仅用于核对异常积分：不提供人工退款、修改结算状态或补写积分流水的操作。" />
    <p class="hint">每次 AI 问答按实际扣分值记账。明确失败且未输出内容会自动按原扣分金额退款；超时或交付结果不明只转人工核对。定时任务自动补偿，刷新可查看最新状态。</p>
    <el-form inline :model="form" @submit.prevent="search">
      <el-form-item label="用户 ID"><el-input v-model="form.userId" placeholder="用户 ID" clearable /></el-form-item>
      <el-form-item label="请求编号"><el-input v-model="form.requestId" placeholder="完整请求编号" clearable /></el-form-item>
      <el-form-item label="退款状态">
        <el-select v-model="form.status" clearable placeholder="全部状态">
          <el-option v-for="(info, key) in statuses" :key="key" :value="key" :label="info.label" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="form.onlyAbnormal">仅看待处理 / 异常记录</el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" native-type="submit" :loading="loading">查询</el-button>
        <el-button :disabled="loading" @click="reset">重置</el-button>
        <el-button :loading="loading" @click="refresh">刷新</el-button>
      </el-form-item>
    </el-form>

    <el-alert v-if="error" :title="error" type="error" :closable="false">
      <el-button link type="primary" @click="refresh">重新加载</el-button>
    </el-alert>
    <el-table v-else v-loading="loading" :data="data?.list || []" row-key="id" empty-text="暂无符合条件的结算记录"
      :row-class-name="({ row }) => ['REVIEW_REQUIRED', 'REFUND_PENDING', 'REFUNDING'].includes(row.status) ? 'attention' : ''">
      <el-table-column prop="userId" label="用户 ID" width="100" show-overflow-tooltip />
      <el-table-column prop="requestId" label="请求编号" min-width="190" show-overflow-tooltip />
      <el-table-column prop="chargedPoints" label="实际扣除积分" width="116" align="right" />
      <el-table-column label="退款状态" width="126">
        <template #default="{ row }"><el-tag :type="statusInfo(row.status).type">{{ statusInfo(row.status).label }}</el-tag></template>
      </el-table-column>
      <el-table-column prop="retryCount" label="重试次数" width="88" align="center" />
      <el-table-column label="异常原因" min-width="230" show-overflow-tooltip>
        <template #default="{ row }">{{ reason(row) }}</template>
      </el-table-column>
      <el-table-column label="更新时间" width="170">
        <template #default="{ row }">{{ dateTime(row.updatedAt) }}</template>
      </el-table-column>
      <el-table-column fixed="right" label="操作" width="76">
        <template #default="{ row }"><el-button link type="primary" @click="openDetail(row)">详情</el-button></template>
      </el-table-column>
    </el-table>
    <div v-if="data" class="pages">
      <el-pagination :current-page="page" :page-size="pageSize" :page-sizes="[10, 20, 50, 100]" :total="data.total"
        layout="total, sizes, prev, pager, next" @update:current-page="changePage" @update:page-size="changeSize" />
    </div>

    <el-drawer v-model="detailVisible" title="异常积分核对详情" size="min(760px, 96vw)" @closed="closeDetail">
      <div v-loading="detailLoading">
        <el-alert v-if="detailError" :title="detailError" type="error" :closable="false" />
        <template v-else-if="detail">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="用户 ID">{{ detail.userId }}</el-descriptions-item>
            <el-descriptions-item label="请求编号"><span class="break">{{ detail.requestId }}</span></el-descriptions-item>
            <el-descriptions-item label="实际扣除积分">{{ detail.chargedPoints }}</el-descriptions-item>
            <el-descriptions-item label="退款状态">
              <el-tag :type="statusInfo(detail.status).type">{{ statusInfo(detail.status).label }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="重试次数">{{ detail.retryCount }}</el-descriptions-item>
            <el-descriptions-item label="下次重试时间">{{ dateTime(detail.refundNextRetryAt) }}</el-descriptions-item>
            <el-descriptions-item label="异常原因" :span="2">{{ display(detail.errorReason) }}</el-descriptions-item>
            <el-descriptions-item label="退款异常原因" :span="2">{{ display(detail.refundErrorReason) }}</el-descriptions-item>
            <el-descriptions-item label="开始交付时间">{{ dateTime(detail.deliveryStartedAt) }}</el-descriptions-item>
            <el-descriptions-item label="完成时间">{{ dateTime(detail.finishedAt) }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{ dateTime(detail.createdAt) }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{ dateTime(detail.updatedAt) }}</el-descriptions-item>
          </el-descriptions>
          <h3>关联积分流水</h3>
          <el-table :data="detail.transactions || []" empty-text="未找到关联积分流水，请结合结算原因核对" size="small">
            <el-table-column label="类型" width="120">
              <template #default="{ row }">{{ pointTypes[row.type] || display(row.type) }}</template>
            </el-table-column>
            <el-table-column prop="changeAmount" label="积分变化" width="86" align="right" />
            <el-table-column prop="balanceAfter" label="变动后余额" width="98" align="right" />
            <el-table-column label="流水状态" width="86">
              <template #default="{ row }">{{ pointStatuses[row.status] || display(row.status) }}</template>
            </el-table-column>
            <el-table-column label="说明" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">{{ display(row.description) }}</template>
            </el-table-column>
            <el-table-column label="关联业务键" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">{{ display(row.businessKey) }}</template>
            </el-table-column>
            <el-table-column label="流水时间" width="164">
              <template #default="{ row }">{{ dateTime(row.createdAt) }}</template>
            </el-table-column>
          </el-table>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.settlements { min-width: 0; }
.hint { color: #617368; font-size: 13px; line-height: 1.7; }
.el-form-item { margin: 0 18px 14px 0; max-width: 100%; }
.el-input, .el-select { width: 178px; }
.pages { margin-top: 18px; overflow-x: auto; }
.el-pagination { justify-content: flex-end; min-width: max-content; }
:deep(.el-table .attention) { --el-table-tr-bg-color: #fff7ed; }
.break { overflow-wrap: anywhere; }
h3 { margin: 22px 0 10px; font-size: 16px; color: #204c36; }
.el-drawer :deep(.el-descriptions__label) { width: 118px; white-space: nowrap; }
@media (max-width: 860px) {
  .el-form :deep(.el-form-item__content) { min-width: 0; }
}
</style>
