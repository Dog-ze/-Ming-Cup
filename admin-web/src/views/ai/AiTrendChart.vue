<script setup>
import { computed } from 'vue'
import { createTrendOption } from '@/utils/ai-chart'
import { useAiChart } from './useAiChart.js'

const props = defineProps({ rows: { type: Array, required: true } })
const option = computed(() => props.rows.some(row => row.totalCount) ? createTrendOption(props.rows) : null)
const emit = defineEmits(['select-trend'])
const chartElement = useAiChart(option, ({ seriesId, dataIndex }) => {
  const row = props.rows[dataIndex]
  if (!row || !['total', 'failure'].includes(seriesId)) return
  const count = seriesId === 'total' ? row.totalCount : row.failureCount
  if (count > 0) emit('select-trend', { date: row.date, type: seriesId })
})
</script>

<template>
  <section>
    <h3>问答与异常趋势</h3>
    <p>点击折线数据点，查看当天的问答或异常记录。点重叠时可用图例隐藏一条线。</p>
    <div v-if="option" ref="chartElement" class="trend" role="img" aria-label="每日问答与异常次数折线图" />
    <el-empty v-else description="当前统计周期内暂无问答数据" :image-size="88" />
  </section>
</template>

<style scoped>
.trend { width: 100%; min-height: 300px; flex: 1; }
@container (max-width: 520px) { .trend { min-height: 260px; } }
</style>
