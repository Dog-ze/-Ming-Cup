<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { ChatDotRound, CircleCheck, Timer, Warning, Refresh, Search, ArrowRight } from '@element-plus/icons-vue'
import {
  buildCardNavigation, canOpenCard, buildTrendNavigation, buildIntentNavigation,
  buildTeaNavigation, buildMissingTeaNavigation,
} from '@/utils/ai-navigation'
import { getAiOverview } from '@/api/admin-ai'
import {
  DEFAULT_OVERVIEW_DAYS, OVERVIEW_DATE_OPTIONS, buildOverviewParams, checkOverviewData,
  formatCount, formatSuccessRate, formatAverageDuration, formatOverviewDate,
} from '@/utils/ai-overview'
import { useLatestRequest } from './useAiLogs.js'
import { prepareCharts } from '@/utils/ai-chart'
import AiTrendChart from './AiTrendChart.vue'
import AiIntentChart from './AiIntentChart.vue'
import AiTeaRanking from './AiTeaRanking.vue'
import AiMissingTeaRanking from './AiMissingTeaRanking.vue'

const emit = defineEmits(['open-records'])
const selectedDays = ref(DEFAULT_OVERVIEW_DAYS)
const dateRange = ref([])
// 刷新和重试沿用已提交的条件，避免把未提交的日期带入请求。
let applied = { days: DEFAULT_OVERVIEW_DAYS }
const { data: overview, loading, error, load } = useLatestRequest(async (params, signal) =>
  prepareCharts(checkOverviewData(await getAiOverview(params, signal))),
)

function refresh() {
  return load(applied)
}

function search() {
  try {
    applied = buildOverviewParams(selectedDays.value, dateRange.value)
    return refresh()
  } catch (cause) {
    ElMessage.warning(cause.message)
  }
}

function changePeriod(value) {
  selectedDays.value = value
  if (value === 'custom') return
  dateRange.value = []
  return search()
}

function openRecords(builder, ...args) {
  if (loading.value || !overview.value) return
  try {
    const payload = builder(overview.value, ...args)
    // 离开前还原已提交条件，防止返回时日期控件显示未查询的草稿。
    selectedDays.value = applied.days ?? 'custom'
    dateRange.value = applied.days ? [] : [applied.startDate, applied.endDate]
    emit('open-records', payload)
  } catch (cause) {
    ElMessage.warning(cause.message)
  }
}

function openCard(key) {
  if (canOpenCard(key, overview.value)) openRecords(data => buildCardNavigation(key, data))
}

const cards = computed(() => {
  const data = overview.value
  if (!data) return []
  return [
    {
      key: 'total', action: '查看全部问答记录',
      title: '问答总次数', value: formatCount(data.totalCount), icon: ChatDotRound,
      description: '处理中 ' + formatCount(data.processingCount) + ' 次', theme: 'green',
    },
    {
      key: 'success', action: '查看正常完成记录',
      title: '处理成功率', value: formatSuccessRate(data.successRate), icon: CircleCheck,
      description: '正常完成 ' + formatCount(data.normalCount) + ' 次', theme: 'blue',
    },
    {
      key: 'duration', action: '查看参与耗时统计的记录',
      title: '平均响应时间', value: formatAverageDuration(data.averageDurationMs), icon: Timer,
      description: '重试共 ' + formatCount(data.retryTotal) + ' 次', theme: 'orange',
    },
    {
      key: 'failure', action: '查看已失败记录',
      title: '异常次数', value: formatCount(data.failureCount), icon: Warning,
      description: data.failureCount ? '含问答失败和积分退还异常' : '暂无已失败记录',
      theme: data.failureCount ? 'red' : 'green',
    },
  ]
})

onMounted(refresh)
</script>

<template>
  <section class="overview" aria-label="AI 问答数据概览">
    <div class="toolbar">
      <el-radio-group v-model="selectedDays" aria-label="统计时间" @change="changePeriod">
        <el-radio-button v-for="option in OVERVIEW_DATE_OPTIONS" :key="option.value" :value="option.value">
          {{ option.label }}
        </el-radio-button>
      </el-radio-group>
      <template v-if="selectedDays === 'custom'">
        <el-date-picker v-model="dateRange" type="daterange" value-format="YYYY-MM-DD"
          start-placeholder="开始日期" end-placeholder="结束日期" range-separator="至"
          unlink-panels :editable="false" clearable />
        <el-button type="primary" :icon="Search" @click="search">查询</el-button>
        <el-button @click="changePeriod(DEFAULT_OVERVIEW_DAYS)">重置</el-button>
      </template>
      <el-button class="refresh" :icon="Refresh" :loading="loading" @click="refresh">刷新</el-button>
    </div>
    <p v-if="selectedDays === 'custom'" class="tip">最多选择 90 个自然日，点击查询后生效。</p>

    <div v-loading="loading" class="content" element-loading-text="正在加载统计数据…" :aria-busy="loading">
      <el-alert v-if="error" type="error" title="数据概览加载失败" :closable="false" show-icon>
        {{ error }}
        <el-button type="primary" link @click="refresh">重新加载</el-button>
      </el-alert>

      <template v-else-if="overview">
        <header>
          <h2>问答统计</h2>
          <span>统计周期　{{ formatOverviewDate(overview) }}</span>
        </header>
        <div class="cards">
          <button v-for="card in cards" :key="card.key" type="button" class="stat-card" :class="card.theme"
            :disabled="loading || !canOpenCard(card.key, overview)" @click="openCard(card.key)"
            :aria-label="[card.title, card.value, canOpenCard(card.key, overview) ? card.action : '暂无对应记录'].join('，')">
            <span class="title">
              {{ card.title }}
              <el-icon :size="21" aria-hidden="true"><component :is="card.icon" /></el-icon>
            </span>
            <strong>{{ card.value }}</strong>
            <span class="description">{{ card.description }}</span>
            <span v-if="canOpenCard(card.key, overview)" class="action">
              查看明细 <el-icon aria-hidden="true"><ArrowRight /></el-icon>
            </span>
            <span v-else class="action empty">暂无对应记录</span>
          </button>
        </div>

        <el-alert v-if="overview.totalCount === 0" type="info" title="当前统计周期内暂无问答记录"
          :closable="false" show-icon />
        <el-alert v-else-if="overview.finishedCount === 0" type="info" :closable="false" show-icon
          title="当前问答均在处理中，暂无已结束请求的统计数据。" />
        <el-alert v-else-if="overview.failureCount" type="warning" :closable="false" show-icon
          :title="'本期有 ' + formatCount(overview.failureCount) + ' 次问答异常，可在异常记录中查看详情。'" />

        <div class="charts">
          <AiTrendChart :rows="overview.trend" @select-trend="openRecords(buildTrendNavigation, $event.date, $event.type)" />
          <AiIntentChart :rows="overview.intentDistribution" @select-intent="openRecords(buildIntentNavigation, $event)" />
          <AiTeaRanking :rows="overview.teaRanking" @select-tea="openRecords(buildTeaNavigation, $event)" />
          <AiMissingTeaRanking :rows="overview.missingTeaRanking" @select-missing-tea="openRecords(buildMissingTeaNavigation, $event)" />
        </div>

        <aside>
          <h3>统计说明</h3>
          <ul>
            <li>问答总次数包含处理中的请求。</li>
            <li>处理成功率按已结束请求计算。正常拒答、追问及茶库未命中均计入正常完成，该指标不代表回答准确率。</li>
            <li>平均响应时间只统计已结束且有耗时记录的请求。</li>
            <li>异常次数包含问答失败和积分退还异常，不含超时待核对记录。</li>
          </ul>
        </aside>
      </template>
    </div>
  </section>
</template>

<style scoped>
.overview { min-width: 0; container-type: inline-size; color: #263f32; }
.toolbar, header, .title { display: flex; align-items: center; gap: 12px; }
.toolbar, header { flex-wrap: wrap; }
.toolbar { padding-bottom: 18px; border-bottom: 1px solid #edf1ee; }
.toolbar .el-button + .el-button { margin-left: 0; }
.toolbar .el-button.refresh { margin-left: auto; }
.toolbar :deep(.el-range-editor) { width: 270px; max-width: 100%; flex-grow: 0; }
.toolbar :deep(.el-radio-button__inner) { padding-inline: 12px; }
.tip, header span, .description { font-size: 13px; color: #62766a; }
.tip { margin: 12px 0 0; }
.content { min-height: 220px; padding-top: 22px; }
header, .title { justify-content: space-between; }
header { margin-bottom: 16px; }
h2, h3 { margin: 0; font-size: 17px; font-weight: 600; }
.cards { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 16px; }
.stat-card { display: flex; flex-direction: column; min-width: 0; padding: 20px; text-align: left; font: inherit;
  color: inherit; border: 1px solid #e1eae4; border-radius: 12px; background: #fff; cursor: pointer;
  transition: transform .2s, border-color .2s, box-shadow .2s; }
.stat-card:disabled { cursor: default; }
.stat-card:not(:disabled):hover { transform: translateY(-2px); border-color: #87b49a; box-shadow: 0 6px 18px #24604718; }
.stat-card:focus-visible { outline: 2px solid #246047; outline-offset: 2px; }
.stat-card .title { width: 100%; }
.action { display: flex; align-items: center; gap: 4px; margin-top: auto; padding-top: 15px;
  font-size: 13px; color: #246047; font-weight: 500; }
.action.empty { color: #73877b; }
.red .action { color: #b43a33; }
.title { font-size: 14px; color: #50695b; }
.title .el-icon { flex-shrink: 0; width: 40px; height: 40px; border-radius: 11px; }
.green .title .el-icon { color: #246047; background: #eaf5ee; }
.blue .title .el-icon { color: #3977b9; background: #eaf2fc; }
.orange .title .el-icon { color: #ae6e1a; background: #fff3e5; }
.red .title .el-icon { color: #bd4039; background: #fdecea; }
strong { display: block; margin: 14px 0 10px; font-size: clamp(24px, 3cqw, 32px);
  font-weight: 650; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.red { background: #fffdfc; border-color: #f0d7d3; }
.red strong { color: #b43a33; }
.el-alert { margin-top: 18px; }
.charts { display: grid; grid-template-columns: minmax(0, 3fr) minmax(0, 2fr); gap: 18px; margin-top: 22px; }
.charts > section { min-width: 0; padding: 20px; border: 1px solid #e1eae4; border-radius: 12px;
  background: white; display: flex; flex-direction: column; }
.charts :deep(h3) { margin: 0; font-size: 16px; font-weight: 600; color: #263f32; }
.charts :deep(p) { margin: 6px 0 16px; font-size: 13px; line-height: 1.5; color: #62766a; }
.charts :deep(.el-empty) { flex: 1; min-height: 260px; }
@container (max-width: 900px) {
  .charts { grid-template-columns: minmax(0, 1fr); }
}
@container (max-width: 520px) {
  .charts { gap: 14px; margin-top: 16px; }
  .charts > section { padding: 14px; }
}
aside { margin-top: 22px; padding: 16px 20px; border-radius: 10px; background: #f6f9f7;
  color: #586e60; font-size: 13px; line-height: 1.9; }
h3 { color: #405b4b; font-size: 14px; }
ul { margin: 6px 0 0; padding-left: 19px; }
@container (max-width: 890px) {
  .cards { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
  .stat-card { padding: 16px; }
}
@container (max-width: 440px) {
  .cards { grid-template-columns: 1fr; }
  .toolbar :deep(.el-radio-button__inner) { padding-inline: 7px; }
  .toolbar :deep(.el-range-editor) { width: 100%; }
}
</style>
