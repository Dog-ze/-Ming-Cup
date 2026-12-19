<script setup>
import { ref, shallowRef } from 'vue'
import { ArrowLeft, Close } from '@element-plus/icons-vue'
import { formatOverviewDate } from '@/utils/ai-overview'
import AiOverview from './AiOverview.vue'
import AiErrorList from './AiErrorList.vue'
import AiQuestionList from './AiQuestionList.vue'
import AiSettlementList from './AiSettlementList.vue'
const activeTab = ref('overview')
const navigation = shallowRef(null)

function openRecords(payload) {
  if (activeTab.value !== 'overview' || !['logs', 'errors'].includes(payload.target)) return
  navigation.value = payload
  activeTab.value = payload.target
}

function changeTab(tab) {
  if (activeTab.value === tab) return
  navigation.value = null
  activeTab.value = tab
}
</script>

<template>
  <section class="ai-management">
    <h1>AI 问答管理</h1>
    <p>查看问答使用情况、用户提问记录和异常处理情况。</p>
    <el-card shadow="never">
      <div v-if="navigation" class="source">
        <div>
          <el-tag type="success">来自数据概览</el-tag>
          <strong>{{ navigation.title }}</strong>
          <span>统计周期　{{ formatOverviewDate(navigation.filters) }}</span>
        </div>
        <div>
          <el-button type="primary" plain :icon="ArrowLeft" @click="changeTab('overview')">返回数据概览</el-button>
          <el-button :icon="Close" @click="navigation = null">清除筛选</el-button>
        </div>
      </div>
      <el-tabs :model-value="activeTab" @update:model-value="changeTab">
        <el-tab-pane label="数据概览" name="overview">
          <AiOverview @open-records="openRecords" />
        </el-tab-pane>
        <el-tab-pane label="问答记录" name="logs" lazy>
          <AiQuestionList v-if="activeTab === 'logs'" :key="navigation?.cardKey || 'all-logs'"
            :navigation="navigation" @clear-navigation="navigation = null" />
        </el-tab-pane>
        <el-tab-pane label="异常记录" name="errors" lazy>
          <AiErrorList v-if="activeTab === 'errors'" :key="navigation?.cardKey || 'all-errors'"
            :navigation="navigation" @clear-navigation="navigation = null" />
        </el-tab-pane>
        <el-tab-pane label="异常积分核对" name="settlements" lazy>
          <AiSettlementList v-if="activeTab === 'settlements'" />
        </el-tab-pane>
      </el-tabs>
    </el-card>
  </section>
</template>

<style scoped>
.ai-management { min-width: 0; --el-color-primary: #246047; }
h1 { margin: 0; font-size: 24px; }
p { margin: 10px 0 20px; color: #63796d; font-size: 14px; }
.el-card { border-color: #e4ebe5; border-radius: 12px; }
.ai-management :deep(.el-tabs__item) { font-size: 15px; }
.ai-management :deep(.el-tabs__header) { margin-bottom: 20px; }
.source, .source > div { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.source { justify-content: space-between; padding: 14px 16px; margin-bottom: 16px; color: #496656;
  font-size: 13px; background: #f1f8f3; border: 1px solid #d6e8dc; border-radius: 10px; }
.source strong { color: #246047; font-size: 15px; }
.source .el-button + .el-button { margin-left: 0; }
@media (max-width: 768px) {
  .ai-management > .el-card :deep(.el-card__body) { padding: 14px; }
}
</style>
