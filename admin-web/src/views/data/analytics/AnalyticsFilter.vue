<script setup>
import { computed, reactive, watch } from 'vue'
import { Refresh, Search } from '@element-plus/icons-vue'
import { defaultDateRange } from '@/utils/analytics'
import { PROVINCE_OPTIONS, VIEW_METRICS, CONVERSION_SORTS, getCityOptions } from '@/utils/analytics-filter'

const props = defineProps({
  filters: { type: Object, required: true },
  loading: { type: Boolean, default: false },
})
const emit = defineEmits(['search', 'reset', 'refresh'])
const form = reactive({ dateRange: [], provinceCode: '', cityCode: '', metric: 'recommend',
  rankOrder: 'desc', conversionSort: 'conversionRate' })
const presets = [{ label: '今天', days: 1 }, { label: '近 7 天', days: 7 }, { label: '近 30 天', days: 30 }]
const cityOptions = computed(() => getCityOptions(form.provinceCode))
const activePreset = computed(() => presets.find(({ days }) => {
  const range = defaultDateRange(new Date(), days)
  return range[0] === form.dateRange?.[0] && range[1] === form.dateRange?.[1]
})?.days ?? null)

watch(() => props.filters, (filters) => {
  form.dateRange = [filters.startDate, filters.endDate]
  form.provinceCode = filters.provinceCode || ''
  form.cityCode = filters.cityCode || ''
  form.metric = filters.metric
  form.rankOrder = filters.rankOrder
  form.conversionSort = filters.conversionSort
}, { immediate: true })

function chooseDate(days) {
  form.dateRange = defaultDateRange(new Date(), days)
}
function changeProvince(code) {
  form.provinceCode = code || ''
  form.cityCode = ''
}
function submit() {
  emit('search', {
    startDate: form.dateRange?.[0],
    endDate: form.dateRange?.[1],
    provinceCode: form.provinceCode,
    cityCode: form.cityCode,
    metric: form.metric,
    rankOrder: form.rankOrder,
    conversionSort: form.conversionSort,
  })
}
</script>

<template>
  <section class="analytics-filter" aria-label="统计筛选">
    <div class="filter-row">
      <span class="filter-label">统计时间</span>
      <el-button-group>
        <el-button v-for="item in presets" :key="item.days"
          :type="activePreset === item.days ? 'primary' : 'default'"
          @click="chooseDate(item.days)">{{ item.label }}</el-button>
      </el-button-group>
      <el-date-picker v-model="form.dateRange" type="daterange"
        value-format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期"
        end-placeholder="结束日期" :editable="false" :clearable="false" unlink-panels />
    </div>
    <div class="filter-row">
      <span class="filter-label">统计地区</span>
      <el-select :model-value="form.provinceCode" placeholder="选择省份" aria-label="选择省份"
        :empty-values="[null, undefined]" filterable class="region-select" @change="changeProvince">
        <el-option v-for="item in PROVINCE_OPTIONS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <el-select v-model="form.cityCode" :disabled="!form.provinceCode" placeholder="选择城市"
        aria-label="选择城市" :empty-values="[null, undefined]" filterable class="region-select">
        <el-option v-for="item in cityOptions" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
    </div>
    <div class="filter-row">
      <span class="filter-label">统计视角</span>
      <el-radio-group v-model="form.metric" aria-label="统计视角">
        <el-radio-button v-for="item in VIEW_METRICS" :key="item.value" :value="item.value">{{ item.label }}</el-radio-button>
      </el-radio-group>
    </div>
    <div class="filter-row">
      <span class="filter-label">地区排行</span>
      <el-select v-model="form.rankOrder" class="sort-select" aria-label="地区排行排序">
        <el-option label="从高到低" value="desc" />
        <el-option label="从低到高" value="asc" />
      </el-select>
      <span class="secondary-label">推荐效果排序</span>
      <el-select v-model="form.conversionSort" class="sort-select" aria-label="推荐效果排序">
        <el-option v-for="item in CONVERSION_SORTS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
    </div>
    <div class="filter-footer">
      <el-button type="primary" :icon="Search" :loading="loading" @click="submit">查询</el-button>
      <el-button @click="emit('reset')">重置</el-button>
      <el-button :icon="Refresh" :loading="loading" @click="emit('refresh')">刷新</el-button>
      <span class="filter-tip">默认近 7 天，单次最多 90 天</span>
    </div>
  </section>
</template>

<style scoped>
.analytics-filter { display: grid; gap: 18px; }
.filter-row { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; min-width: 0; }
.filter-label { width: 72px; color: #53695c; font-size: 14px; font-weight: 500; }
.region-select { width: 180px; max-width: 100%; }
.sort-select { width: 165px; max-width: 100%; }
.secondary-label { color: #62766a; font-size: 13px; }
.filter-row :deep(.el-range-editor) { width: 280px; max-width: 100%; }
.filter-footer { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; padding-top: 14px; border-top: 1px solid #e4ebe5; }
.filter-footer :deep(.el-button + .el-button) { margin-left: 0; }
.filter-tip { margin-left: auto; font-size: 12px; color: #83968b; }
@media (max-width: 600px) {
  .filter-label { flex-basis: 100%; }
  .filter-tip { flex-basis: 100%; margin-left: 0; }
}
</style>
