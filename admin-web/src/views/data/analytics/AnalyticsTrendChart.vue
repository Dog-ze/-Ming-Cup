<script setup>
import { computed } from 'vue'
import { createAnalyticsTrendOption } from '@/utils/analytics-chart'
import { formatPeriod } from '@/utils/analytics'
import { useAnalyticsChart } from './useAnalyticsChart.js'

const props = defineProps({
  data: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
})
const emit = defineEmits(['retry'])

const hasData = computed(() => props.data?.points?.some((point) =>
  point.recommendUsers > 0 || point.favoriteUsers > 0
    || point.recommendCount > 0 || point.validFavoriteCount > 0 || point.cancelFavoriteCount > 0))
const option = computed(() => hasData.value ? createAnalyticsTrendOption(props.data.points) : null)
const chartElement = useAnalyticsChart(option)
</script>

<template>
  <section class="trend-chart" aria-label="每日趋势">
    <header class="section-head">
      <div>
        <h2>每日趋势</h2>
        <p v-if="data">{{ formatPeriod(data.startDate, data.endDate) }} · 按行为发生日期统计</p>
      </div>
    </header>

    <el-alert v-if="error" type="error" title="趋势数据加载失败" :closable="false" show-icon>
      {{ error }}
      <el-button type="primary" link @click="emit('retry')">重新加载</el-button>
    </el-alert>
    <el-skeleton v-else-if="loading && !data" :rows="5" animated />
    <template v-else-if="data">
      <div v-if="option" ref="chartElement" class="trend" role="img" aria-label="每日推荐用户与收藏用户折线图" />
      <el-empty v-else description="当前统计周期内暂无趋势数据或样本不足" :image-size="88" />
      <p v-if="data.points?.some(point => point.recommendUsers === null || point.favoriteUsers === null)" class="note">部分趋势样本不足，已隐藏对应系列。</p>
      <p v-if="data.observationPending" class="note">最近一天仍在统计观察期，归因结果可能继续变化。</p>
    </template>
    <el-empty v-else description="暂无趋势数据" :image-size="88" />
  </section>
</template>

<style scoped>
.trend-chart { min-width: 0; }
.section-head { margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.5; color: #62766a; }
.trend { width: 100%; min-height: 300px; }
.note { margin: 8px 0 0; font-size: 12px; color: #8a6a36; }
.el-alert :deep(.el-alert__content) { line-height: 1.7; }
</style>
