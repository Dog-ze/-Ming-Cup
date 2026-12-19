<script setup>
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import * as echarts from 'echarts'
import {
  MAP_COLORS, MAP_LEGEND, getProvinceName, isSupportedProvince,
  buildMapItems, readRegionMetric, createRegionMapOption,
} from '@/utils/region-map'
import { loadProvinceMap, ONLINE_PROVINCE_MAP_ATTRIBUTION } from '@/utils/region-map-source'

const props = defineProps({
  data: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  selectedProvince: { type: String, default: '' },
  metric: { type: String, default: 'recommend' },
})
const emit = defineEmits(['select-province', 'change-metric', 'retry'])
const MAP_NAME = 'ming-cup-china-provinces'
const chartElement = ref(null)
const metric = computed(() => props.metric === 'favorite' ? 'favorite' : 'recommend')
const mapLoading = ref(false)
const mapError = ref('')
const mapReady = ref(false)
const mapSource = ref('')
let chart, observer, controller, frame
let disposed = false

// 请求等待或失败时不显示上一次筛选的数值。
const rows = computed(() => props.loading || props.error ? [] : props.data?.list ?? [])
const items = computed(() => buildMapItems(rows.value, metric.value, props.selectedProvince))
const option = computed(() => createRegionMapOption(MAP_NAME, items.value, metric.value))
const unmappedRows = computed(() => rows.value
  .filter((row) => !isSupportedProvince(row.provinceCode))
  .map((row) => ({
    code: row.provinceCode,
    name: row.provinceCode === 'UNKNOWN' ? '未知地区' : row.provinceName || '未覆盖地区',
    text: readRegionMetric(row, metric.value).text,
  })))

function chooseProvince(code) {
  if (code === '' || isSupportedProvince(code)) emit('select-province', code)
}

function handleProvinceClick(params) {
  if (params?.componentType === 'series' && isSupportedProvince(params.name)) {
    chooseProvince(params.name)
  }
}

function releaseChart() {
  observer?.disconnect()
  observer = undefined
  window.removeEventListener('resize', resizeChart)
  if (frame !== undefined) cancelAnimationFrame(frame)
  frame = undefined
  chart?.off('click', handleProvinceClick)
  chart?.dispose()
  chart = undefined
}

function resizeChart() {
  if (!disposed && frame === undefined) {
    frame = requestAnimationFrame(() => {
      frame = undefined
      if (chartElement.value?.clientWidth && chartElement.value?.clientHeight) {
        if (chart) chart.resize()
        else drawChart()
      }
    })
  }
}

function drawChart() {
  const element = chartElement.value
  if (disposed || !mapReady.value || !element?.clientWidth || !element.clientHeight) return
  try {
    if (!chart) {
      chart = echarts.init(element)
      chart.on('click', handleProvinceClick)
    }
    chart.setOption(option.value, { notMerge: true })
  } catch {
    releaseChart()
    mapReady.value = false
    mapError.value = '地图渲染失败，请检查地图资源'
  }
}

async function loadMap() {
  controller?.abort()
  releaseChart()
  const current = new AbortController()
  controller = current
  mapLoading.value = true
  mapError.value = ''
  mapReady.value = false
  mapSource.value = ''
  try {
    const { data, source } = await loadProvinceMap({
      localUrl: `${import.meta.env.BASE_URL}maps/china-provinces.geojson`,
      signal: current.signal,
    })
    if (disposed || controller !== current) return
    echarts.registerMap(MAP_NAME, data)
    mapSource.value = source
    mapReady.value = true
  } catch (cause) {
    if (disposed || controller !== current) return
    mapError.value = cause?.message || '地图加载失败'
  } finally {
    if (!disposed && controller === current) {
      controller = undefined
      mapLoading.value = false
    }
  }
}

watch(chartElement, (element) => {
  releaseChart()
  if (!element || disposed) return
  if (typeof ResizeObserver !== 'undefined') {
    observer = new ResizeObserver(resizeChart)
    observer.observe(element)
  }
  window.addEventListener('resize', resizeChart)
  resizeChart()
}, { flush: 'post' })
watch(option, drawChart, { flush: 'post' })
onMounted(loadMap)
onBeforeUnmount(() => {
  disposed = true
  controller?.abort()
  releaseChart()
})
</script>

<template>
  <section class="region-map" aria-label="地区偏好地图">
    <header class="section-head">
      <div>
        <h2>地区偏好地图</h2>
        <p>选择省份，查看当地推荐、收藏及转化情况。</p>
      </div>
      <div class="map-actions">
        <el-radio-group :model-value="metric" size="small" aria-label="地图指标" @change="emit('change-metric', $event)">
          <el-radio-button value="recommend">推荐人数</el-radio-button>
          <el-radio-button value="favorite">收藏人数</el-radio-button>
        </el-radio-group>
        <el-button v-if="selectedProvince" size="small" @click="chooseProvince('')">返回全国</el-button>
      </div>
    </header>

    <div v-if="selectedProvince" class="selected-region">当前地区：{{ getProvinceName(selectedProvince) }}</div>

    <el-alert v-if="error" type="error" title="地图统计数据加载失败" :closable="false" show-icon>
      {{ error }}
      <el-button link type="primary" @click="emit('retry')">重新查询</el-button>
    </el-alert>

    <el-alert v-if="mapError" class="map-alert" type="info" title="地图暂不可用" :closable="false" show-icon>
      {{ mapError }}。可通过下方省份列表继续分析。
      <el-button link type="primary" @click="loadMap">重新加载地图</el-button>
    </el-alert>
    <el-skeleton v-if="mapLoading" :rows="3" animated />
    <div v-if="mapReady" v-loading="loading" class="map-content">
      <div ref="chartElement" class="chart" />
      <p v-if="mapSource === 'online'" class="map-source">
        地图数据：<a href="https://geojson.cn/data/atlas/tiandi" target="_blank" rel="noopener noreferrer">{{ ONLINE_PROVINCE_MAP_ATTRIBUTION }}</a>
      </p>
    </div>

    <!-- 地图缺失/失败时仍可按省份筛选；同时提供键盘可操作入口。 -->
    <div v-if="!mapReady && !mapLoading" v-loading="loading" class="province-grid">
      <button
        v-for="item in items"
        :key="item.name"
        type="button"
        :disabled="!item.supported"
        :aria-pressed="item.name === selectedProvince"
        :class="{ selected: item.name === selectedProvince, dark: item.itemStyle.areaColor === MAP_COLORS.veryHigh || item.itemStyle.areaColor === MAP_COLORS.high }"
        :style="{ backgroundColor: item.itemStyle.areaColor }"
        @click="chooseProvince(item.name)"
      >
        <strong>{{ item.displayName }}</strong>
        <span>{{ item.displayText }}</span>
      </button>
    </div>
    <div v-if="mapReady" class="province-select">
      <el-select
        :model-value="selectedProvince"
        placeholder="选择省份"
        aria-label="选择省份"
        @change="chooseProvince"
      >
        <el-option label="全国" value="" />
        <el-option v-for="item in items.filter((region) => region.supported)"
          :key="item.name" :label="item.displayName" :value="item.name" />
      </el-select>
    </div>
    <div v-if="!mapLoading" class="map-legend">
      <div v-for="item in MAP_LEGEND" :key="item.text" class="legend-item">
        <span class="color-block" :style="{ backgroundColor: item.color }" />
        {{ item.text }}
      </div>
    </div>
    <div v-if="unmappedRows.length" class="unmapped-data">
      <div v-for="row in unmappedRows" :key="row.code">
        {{ row.name }}：<strong>{{ row.text }}</strong>
      </div>
    </div>
  </section>
</template>

<style scoped>
.region-map { min-width: 0; }
.section-head { display: flex; justify-content: space-between; align-items: flex-start; flex-wrap: wrap; gap: 14px; margin-bottom: 16px; }
h2 { margin: 0; font-size: 17px; color: #263f32; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.6; color: #62766a; }
.map-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
.selected-region { padding: 10px 14px; margin-bottom: 12px; color: #246047; background: #eef5f0; border-radius: 8px; font-size: 14px; }
.map-alert { margin: 10px 0; }
.chart { width: 100%; height: clamp(340px, 48vw, 520px); }
.map-source { text-align: right; font-size: 12px; }
.map-source a { color: #246047; }
.province-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(124px, 1fr)); gap: 9px; margin-top: 12px; }
.province-grid button { min-height: 60px; border: 1px solid #dce7df; border-radius: 7px; padding: 8px; text-align: left; color: #173f2e; cursor: pointer; }
.province-grid button.dark { color: white; }
.province-grid button.selected { outline: 2px solid #173f2e; outline-offset: 1px; }
.province-grid button:disabled { cursor: default; }
.province-grid strong, .province-grid span { display: block; font-size: 13px; }
.province-grid span { margin-top: 4px; font-size: 12px; }
.province-select { display: flex; justify-content: flex-end; }
.province-select :deep(.el-select) { width: 180px; max-width: 100%; }
.map-legend { display: flex; justify-content: center; flex-wrap: wrap; gap: 14px; padding: 14px 0; }
.legend-item { display: flex; align-items: center; gap: 6px; font-size: 12px; color: #53695c; }
.color-block { width: 15px; height: 15px; border: 1px solid #dce7df; border-radius: 3px; }
.unmapped-data { display: flex; flex-wrap: wrap; gap: 14px; padding: 12px 14px; background: #f5f7f5; border-radius: 8px; color: #62766a; font-size: 13px; }
</style>
