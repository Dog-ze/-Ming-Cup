<script setup>
import { computed } from 'vue'
import { createIntentOption } from '@/utils/ai-chart'
import { intents } from '@/utils/ai-log'
import { formatCount } from '@/utils/ai-overview'
import { useAiChart } from './useAiChart.js'

const props = defineProps({ rows: { type: Array, required: true } })
const total = computed(() => props.rows.reduce((sum, item) => sum + item.value, 0))
const option = computed(() => total.value ? createIntentOption(props.rows) : null)
const emit = defineEmits(['select-intent'])
const selectable = item => item?.value > 0 && Object.hasOwn(intents, item.intent)
const chartElement = useAiChart(option, ({ seriesId, dataIndex }) => {
  const item = props.rows[dataIndex]
  if (seriesId === 'intent' && selectable(item)) emit('select-intent', item.intent)
})
</script>

<template>
  <section>
    <h3>问题类型分布</h3>
    <p>仅统计服务范围内已分类的提问，点击扇区或分类查看记录</p>
    <template v-if="total">
      <div class="ring">
        <div ref="chartElement" class="chart" aria-hidden="true" />
        <div class="center">
          <strong :class="{ compact: total >= 100000 }">{{ formatCount(total) }}</strong>
          已分类问题
        </div>
      </div>
      <ul>
        <li v-for="item in rows" :key="item.intent">
          <button type="button" :disabled="!selectable(item)" @click="emit('select-intent', item.intent)">
            <i :style="{ backgroundColor: item.itemStyle.color }" />
            <span>{{ item.name }}</span>
            <span>{{ formatCount(item.value) }} 次</span>
            <b>{{ (item.value / total * 100).toFixed(2) }}%</b>
          </button>
        </li>
      </ul>
    </template>
    <el-empty v-else description="暂无问题分类数据" :image-size="88" />
  </section>
</template>

<style scoped>
.ring { position: relative; height: 210px; margin-top: -12px; }
.chart { width: 100%; height: 100%; }
.center { position: absolute; top: 50%; left: 50%; transform: translate(-50%, -50%);
  width: 96px; pointer-events: none; text-align: center; font-size: 12px; color: #61786a; }
strong { display: block; margin-bottom: 3px; color: #246047; font-size: 23px; }
.compact { font-size: 15px; overflow-wrap: anywhere; }
ul { padding: 0; margin: 0; display: grid; gap: 9px; }
li { list-style: none; }
button { display: grid; grid-template-columns: 9px minmax(0, 1fr) auto 64px; align-items: center; gap: 8px;
  width: 100%; padding: 3px 0; border: none; background: transparent; text-align: left; font: inherit;
  color: #50695b; font-size: 13px; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
button:enabled { cursor: pointer; }
button:enabled:hover span:first-of-type { text-decoration: underline; }
button:focus-visible { outline: 2px solid #246047; }
i { width: 9px; height: 9px; border-radius: 50%; }
b { text-align: right; color: #294c38; }
</style>
