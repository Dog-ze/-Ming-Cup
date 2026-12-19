<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { getAiErrors, getAiErrorSummary } from '@/api/admin-ai'
import { buildErrorFilters, buildSummaryParams, checkErrorSummary, dateTime, display, duration,
  emptyErrorFilters, errorReason, errorTypes, label, stages } from '@/utils/ai-log'
import AiLogDetail from './AiLogDetail.vue'
import { useAiLogs, useLatestRequest } from './useAiLogs.js'
import { navigationToForm } from '@/utils/ai-navigation'

const props = defineProps({ navigation: { type: Object, default: null } })
const emit = defineEmits(['clear-navigation'])
const { form, page, pageSize, data, loading, error, refresh, search, reset, changePage, changeSize,
  appliedFilters, patchApplied } = useAiLogs(getAiErrors, {
  createFilters: emptyErrorFilters, serializeFilters: buildErrorFilters,
  initialFilters: navigationToForm(props.navigation),
})
// 父组件按来源重新挂载列表，关联条件只在清除筛选时解除。
const availableTypes = form.failedOnly
  ? { FAILED: errorTypes.FAILED, REFUND_FAILED: errorTypes.REFUND_FAILED }
  : errorTypes
const cards = [
  ['', form.failedOnly ? '全部已失败记录' : '全部异常', 'totalCount'],
  ['FAILED', errorTypes.FAILED, 'failedCount'],
  ['REFUND_FAILED', errorTypes.REFUND_FAILED, 'refundFailedCount'],
]
if (!form.failedOnly) cards.push(['TIMEOUT_PENDING', errorTypes.TIMEOUT_PENDING, 'timeoutPendingCount'])
const { data: summary, loading: counting, error: summaryError, load } = useLatestRequest(
  async (params, signal) => checkErrorSummary(await getAiErrorSummary(params, signal)),
)
const visible = ref(false)
const selected = ref(null)

function update(action) {
  try {
    action()
    load(buildSummaryParams(appliedFilters.value))
  } catch (e) {
    ElMessage.warning(e.message)
  }
}

function handleReset() {
  if (props.navigation) emit('clear-navigation')
  else update(reset)
}

function choose(type) {
  if (type && !Object.hasOwn(availableTypes, type)) return
  form.errorType = type
  update(() => patchApplied({ errorType: type }))
}

function openDetail(row) {
  selected.value = row
  visible.value = true
}

onMounted(() => update(refresh))
</script>

<template>
  <div class="cards" :class="{ 'failed-only': form.failedOnly }" v-loading="counting">
    <button v-for="[type, title, key] in cards" :key="key" type="button"
      :aria-pressed="(appliedFilters.errorType || '') === type" @click="choose(type)">
      {{ title }}
      <strong :class="{ danger: type === 'REFUND_FAILED' && summary?.[key] }">{{ summary?.[key] ?? '—' }}</strong>
    </button>
  </div>
  <el-alert v-if="summaryError" :title="'统计加载失败，请刷新。' + summaryError" type="error" :closable="false" />
  <el-alert v-else-if="summary?.refundFailedCount" type="error" show-icon :closable="false"
    :title="'当前筛选范围内有 ' + summary.refundFailedCount + ' 条积分退还异常，请优先核对积分流水。'" />
  <p v-if="form.failedOnly">当前仅展示问答失败和积分退还异常，已排除超时待核对记录。</p>
  <p v-else>处理中超过 2 分钟的记录标为待核对，可能仍在处理或日志未更新。刷新可查看最新状态。</p>
  <el-form inline :model="form" @submit.prevent="update(search)">
    <el-form-item label="用户 ID"><el-input v-model="form.userId" placeholder="用户 ID" clearable /></el-form-item>
    <el-form-item label="请求 ID"><el-input v-model="form.requestId" placeholder="完整请求 ID" clearable /></el-form-item>
    <el-form-item label="异常类别">
      <el-select v-model="form.errorType" clearable placeholder="全部类别">
        <el-option v-for="(title, key) in availableTypes" :key="key" :value="key" :label="title" />
      </el-select>
    </el-form-item>
    <el-form-item label="异常阶段">
      <el-select v-model="form.errorStage" clearable placeholder="全部阶段">
        <el-option v-for="(title, key) in stages" :key="key" :value="key" :label="title" />
      </el-select>
    </el-form-item>
    <el-form-item label="异常编码"><el-input v-model="form.errorCode" placeholder="如 READ_TIMEOUT" clearable /></el-form-item>
    <el-form-item label="提问日期">
      <el-date-picker v-model="form.dateRange" :disabled="!!navigation" type="daterange" value-format="YYYY-MM-DD"
        start-placeholder="开始日期" end-placeholder="结束日期" range-separator="至" />
    </el-form-item>
    <el-form-item>
      <el-button type="primary" native-type="submit">查询</el-button>
      <el-button @click="handleReset">重置</el-button>
      <el-button :loading="loading || counting" @click="update(refresh)">刷新</el-button>
    </el-form-item>
  </el-form>
  <el-alert v-if="error" :title="error" type="error" :closable="false">
    <el-button link type="primary" @click="update(refresh)">重新加载</el-button>
  </el-alert>
  <el-table v-else v-loading="loading" :data="data?.list || []" row-key="id" empty-text="暂无异常记录"
    :row-class-name="({ row }) => row.errorType === 'REFUND_FAILED' ? 'refund' : ''">
    <el-table-column label="提问时间" width="174" #default="{ row }">{{ dateTime(row.createdAt) }}</el-table-column>
    <el-table-column prop="userId" label="用户 ID" width="100" show-overflow-tooltip />
    <el-table-column label="异常类别" width="132" #default="{ row }">
      <el-tag :type="row.errorType === 'REFUND_FAILED' ? 'danger' : 'warning'">{{ label(errorTypes, row.errorType) }}</el-tag>
    </el-table-column>
    <el-table-column label="异常阶段" width="140" #default="{ row }">{{ label(stages, row.errorStage) }}</el-table-column>
    <el-table-column label="异常原因" min-width="184" #default="{ row }">
      {{ row.errorType === 'TIMEOUT_PENDING' ? '处理超过 2 分钟' : errorReason(row.errorCode) }}
    </el-table-column>
    <el-table-column label="异常编码" min-width="160" show-overflow-tooltip #default="{ row }">{{ display(row.errorCode) }}</el-table-column>
    <el-table-column prop="retryCount" label="重试次数" width="92" />
    <el-table-column label="耗时" width="110" #default="{ row }">{{ duration(row.durationMs) }}</el-table-column>
    <el-table-column prop="requestId" label="请求 ID" width="172" show-overflow-tooltip />
    <el-table-column fixed="right" label="操作" width="76" #default="{ row }">
      <el-button link type="primary" @click="openDetail(row)">详情</el-button>
    </el-table-column>
  </el-table>
  <div v-if="data" class="pages">
    <el-pagination :current-page="page" :page-size="pageSize" :page-sizes="[10, 20, 50, 100]" :total="data.total"
      layout="total, sizes, prev, pager, next" @update:current-page="changePage" @update:page-size="changeSize" />
  </div>
  <AiLogDetail v-model="visible" :log-id="selected?.id" :error-type="selected?.errorType" />
</template>

<style scoped>
.cards { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 16px; }
.cards button { text-align: left; padding: 14px 18px; font: inherit; font-size: 14px; color: #53685c;
  background: white; border: 1px solid #dce6de; border-radius: 9px; cursor: pointer; }
.cards button:hover, .cards button[aria-pressed=true] { background: #f1f8f3; border-color: #246047; }
strong { display: block; margin-top: 6px; font-size: 24px; color: #204c36; }
.danger { color: #bc3328; }
p { color: #617368; font-size: 13px; line-height: 1.6; }
.el-form-item { margin: 0 18px 14px 0; max-width: 100%; }
.el-input, .el-select { width: 166px; }
.el-form :deep(.el-range-editor) { width: 256px; max-width: 100%; }
:deep(.el-table .refund) { --el-table-tr-bg-color: #fff5f3; }
.pages { margin-top: 18px; overflow-x: auto; }
.el-pagination { justify-content: flex-end; min-width: max-content; }
.cards.failed-only { grid-template-columns: repeat(3, minmax(0, 1fr)); }
@media (max-width: 860px) {
  .cards, .cards.failed-only { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .el-form :deep(.el-form-item__content) { min-width: 0; }
}
@media (max-width: 520px) {
  .cards, .cards.failed-only { grid-template-columns: 1fr; }
}
</style>
