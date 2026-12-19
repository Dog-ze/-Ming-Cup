<script setup>
import { computed } from 'vue'
import { createTeaRankingOption } from '@/utils/ai-chart'
import { useAiChart } from './useAiChart.js'

const props = defineProps({ rows: { type: Array, required: true } })
const option = computed(() => props.rows.length ? createTeaRankingOption(props.rows) : null)
const emit = defineEmits(['select-tea'])
const chartElement = useAiChart(option, ({ seriesId, dataIndex }) => {
  const row = props.rows[dataIndex]
  if (seriesId === 'tea-ranking' && row?.count > 0) emit('select-tea', row.teaName)
})
</script>

<template>
  <section>
    <h3>热门茶叶 TOP10</h3>
    <p>包含茶库未命中的茶叶，点击条形查看该茶的问答记录</p>
    <div v-if="option" ref="chartElement" class="bars" :style="{ minHeight: Math.max(300, rows.length * 36 + 40) + 'px' }"
      role="img" :aria-label="rows.map(row => row.teaName + ' ' + row.count + ' 次').join('，')" />
    <el-empty v-else description="暂无茶叶提问记录" :image-size="88" />
  </section>
</template>

<style scoped>
.bars { width: 100%; flex: 1; }
</style>
