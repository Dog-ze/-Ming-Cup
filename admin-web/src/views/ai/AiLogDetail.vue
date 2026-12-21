<script setup>
import { watch } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { CopyDocument } from '@element-plus/icons-vue'
import { getAiLogDetail } from '@/api/admin-ai'
import { dateTime, display, duration, errorReason, intents, label, scopes, stages, statuses, tagType } from '@/utils/ai-log'
import { useLatestRequest } from './useAiLogs.js'

const visible = defineModel({ type: Boolean, required: true })
const props = defineProps({ logId: { type: [Number, String], default: null }, errorType: String })
const { data: detail, loading, error, load, clear } = useLatestRequest(async (id, signal) => {
  const row = await getAiLogDetail(id, signal)
  if (String(row?.id) !== String(id)) throw new Error('问答记录详情返回异常')
  return row
})

watch([visible, () => props.logId], ([open, id]) => {
  clear()
  if (open && id != null) load(id)
}, { immediate: true })

async function copyId() {
  try {
    await navigator.clipboard.writeText(detail.value.requestId)
    ElMessage.success('请求 ID 已复制')
  } catch {
    ElMessage.warning('请选中请求 ID 手动复制')
  }
}
</script>

<template>
  <el-drawer v-model="visible" title="AI 问答详情" size="520px" destroy-on-close append-to-body>
    <div v-loading="loading" class="detail">
      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
      <template v-else-if="detail">
        <div class="summary">
          <el-tag :type="tagType(detail.status)" size="large">{{ label(statuses, detail.status) }}</el-tag>
          <span>处理耗时　<strong>{{ duration(detail.durationMs, true) }}</strong></span>
        </div>
        <el-descriptions title="基本信息" :column="1" label-width="106px" border>
          <el-descriptions-item label="日志 ID">{{ display(detail.id) }}</el-descriptions-item>
          <el-descriptions-item label="用户 ID">{{ display(detail.userId) }}</el-descriptions-item>
          <el-descriptions-item label="请求 ID">
            <code>{{ display(detail.requestId) }}</code>
            <el-button v-if="detail.requestId" link type="primary" :icon="CopyDocument" @click="copyId">
              复制
            </el-button>
          </el-descriptions-item>
          <el-descriptions-item label="提问时间">{{ dateTime(detail.createdAt) }}</el-descriptions-item>
          <el-descriptions-item label="更新时间">{{ dateTime(detail.updatedAt) }}</el-descriptions-item>
        </el-descriptions>
        <el-descriptions title="AI 分类与处理" :column="1" label-width="106px" border>
          <el-descriptions-item label="问题相关性">{{ label(scopes, detail.scope) }}</el-descriptions-item>
          <el-descriptions-item label="问题类型">{{ label(intents, detail.intent) }}</el-descriptions-item>
          <el-descriptions-item label="识别茶名">{{ display(detail.teaName) }}</el-descriptions-item>
          <el-descriptions-item label="重试次数">{{ display(detail.retryCount) }}</el-descriptions-item>
        </el-descriptions>
        <el-descriptions v-if="detail.retryCount > 0" title="自动重试" :column="1" label-width="106px" border>
          <el-descriptions-item label="重试阶段">{{ label(stages, detail.retryStage) }}</el-descriptions-item>
          <el-descriptions-item label="重试原因">
            {{ detail.retryReason ? errorReason(detail.retryReason) : '该记录未保存重试原因' }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.retryReason" label="原因编码"><code>{{ detail.retryReason }}</code></el-descriptions-item>
          <el-descriptions-item label="首次尝试耗时">{{ duration(detail.retryElapsedMs, true) }}</el-descriptions-item>
          <el-descriptions-item label="重试前等待">{{ duration(detail.retryDelayMs, true) }}</el-descriptions-item>
        </el-descriptions>
        <el-alert v-if="props.errorType === 'TIMEOUT_PENDING' && detail.status === 'PROCESSING'"
          title="已超过 2 分钟，可能仍在处理或日志未更新。请刷新详情并核对积分流水。"
          type="warning" show-icon :closable="false" />
        <el-alert v-else-if="detail.status === 'PROCESSING'" title="记录仍显示处理中，可刷新详情查看最新状态。"
          type="info" show-icon :closable="false" />
        <el-alert v-else-if="props.errorType === 'TIMEOUT_PENDING'" title="处理状态已更新，请刷新异常列表。"
          type="info" show-icon :closable="false" />
        <el-alert v-if="detail.status === 'FAILED'" title="请核对积分流水，确认退还是否到账。"
          type="warning" show-icon :closable="false" />
        <el-alert v-if="detail.status === 'REFUND_FAILED'" title="积分退还发生异常，请核对积分流水。"
          type="error" show-icon :closable="false" />
        <el-descriptions v-if="detail.errorCode || detail.errorStage || ['FAILED', 'REFUND_FAILED'].includes(detail.status)"
          title="异常信息" :column="1" label-width="106px" border>
          <el-descriptions-item label="异常阶段">{{ label(stages, detail.errorStage) }}</el-descriptions-item>
          <el-descriptions-item label="异常原因">{{ errorReason(detail.errorCode) }}</el-descriptions-item>
          <el-descriptions-item label="原始错误码"><code>{{ display(detail.errorCode) }}</code></el-descriptions-item>
        </el-descriptions>
      </template>
    </div>
    <template #footer>
      <el-button @click="visible = false">关闭</el-button>
      <el-button type="primary" :loading="loading" @click="load(props.logId)">
        {{ error ? '重新加载' : '刷新详情' }}
      </el-button>
    </template>
  </el-drawer>
</template>

<style scoped>
.detail { min-height: 250px; display: grid; gap: 20px; align-content: start; }
.summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 18px;
  background: #f4f8f4;
  border-radius: 10px;
  color: #476554;
  font-size: 14px;
}
.summary strong { color: #246047; font-size: 18px; }
.detail :deep(.el-descriptions__content) { overflow-wrap: anywhere; }
.detail :deep(.el-descriptions__header) { margin-bottom: 10px; }
code { user-select: text; margin-right: 8px; }
</style>
