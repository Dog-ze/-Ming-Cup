<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import 'element-plus/es/components/message/style/css'
import { formatPeriod } from '@/utils/analytics'
import { defaultAnalyticsFilter, formatRegionName } from '@/utils/analytics-filter'
import { useAnalyticsPage } from './analytics/useAnalyticsPage'
import { useAnalyticsRouteFilters } from './analytics/useAnalyticsRouteFilters'
import AnalyticsFilter from './analytics/AnalyticsFilter.vue'
import AnalyticsOverview from './analytics/AnalyticsOverview.vue'
import RegionMap from './analytics/RegionMap.vue'
import RegionRanking from './analytics/RegionRanking.vue'
import TeaPreferenceChart from './analytics/TeaPreferenceChart.vue'
import TeaConversionTable from './analytics/TeaConversionTable.vue'
import AnalyticsTrendChart from './analytics/AnalyticsTrendChart.vue'

const {
  applied,
  metric,
  rankOrder,
  regionLevel,
  overviewData,
  overviewLoading,
  overviewError,
  regionMapData,
  regionMapLoading,
  regionMapError,
  regionsData,
  regionsLoading,
  regionsError,
  categoriesData,
  categoriesLoading,
  categoriesError,
  teaRankingData,
  teaRankingLoading,
  teaRankingError,
  conversionData,
  conversionLoading,
  conversionError,
  trendData,
  trendLoading,
  trendError,
  loading,
  applyFilters,
  refresh,
  changeRegionLevel,
  changeRegionPage,
  changeConversionPage,
  retryOverview,
  retryRegions,
  retryRegionMap,
  retryCategories,
  retryTeaRanking,
  retryConversion,
  retryTrend,
} = useAnalyticsPage()

const route = useRoute()
const router = useRouter()
const { filters, submit } = useAnalyticsRouteFilters({
  getRoute: () => route, router, applyFilters, refresh,
})

const periodText = computed(() => formatPeriod(applied.value.startDate, applied.value.endDate))
const regionText = computed(() => formatRegionName(applied.value.provinceCode, applied.value.cityCode))

function handleProvinceSelect(code) {
  if ((filters.value.provinceCode || '') === (code || '') && !filters.value.cityCode) return
  return submitSearch({ ...filters.value, provinceCode: code || '', cityCode: '' })
}

function handleMetricChange(value) {
  if (filters.value.metric === value) return
  return submitSearch({ ...filters.value, metric: value })
}

async function submitSearch(input) {
  try {
    await submit(input)
  } catch (cause) {
    ElMessage.warning(cause?.message || '请检查查询条件')
  }
}

function submitReset() {
  regionLevel.value = 'city'
  return submitSearch(defaultAnalyticsFilter())
}
</script>

<template>
  <section class="regional-analytics">
    <header class="page-head">
      <h1>地区偏好分析</h1>
      <p>查看不同地区与茶类的推荐、收藏偏好和推荐效果。仅展示聚合统计，不展示个人明细记录。</p>
    </header>

    <el-card shadow="never" class="condition-card">
      <div class="conditions">
        <div>
          <span class="label">研究期间</span>
          <strong>{{ periodText }}</strong>
        </div>
        <div>
          <span class="label">地区</span>
          <strong>{{ regionText }}</strong>
        </div>
        <div class="definition">
          <span class="label">样本阈值</span>
          <span>非零样本至少 {{ overviewData?.sampleThreshold ?? 1 }} 人；小样本及可反推的同组指标不展示</span>
        </div>
      </div>
    </el-card>

    <el-alert type="info" :closable="false" show-icon class="definition-alert">
      <template #title>数据口径</template>
      <p>推荐、收藏按行为发生日期统计；转化率 = 推荐后 24 小时内有效收藏的去重用户数 ÷ 推荐用户数，按推荐日期归属。最近一天的归因结果可能仍在统计观察期。</p>
    </el-alert>

    <el-card shadow="never" class="filter-card">
      <AnalyticsFilter :filters="filters" :loading="loading"
        @search="submitSearch" @reset="submitReset" @refresh="refresh" />
    </el-card>

    <div class="analytics-grid">
      <el-card shadow="never" class="panel-card">
        <AnalyticsOverview
          :data="overviewData"
          :loading="overviewLoading"
          :error="overviewError"
          @retry="retryOverview"
        />
      </el-card>

      <el-card shadow="never" class="panel-card">
        <RegionMap
          :data="regionMapData"
          :loading="regionMapLoading"
          :error="regionMapError"
          :selected-province="applied.provinceCode || ''"
          :metric="metric"
          @select-province="handleProvinceSelect"
          @change-metric="handleMetricChange"
          @retry="retryRegionMap"
        />
      </el-card>

      <el-card shadow="never" class="panel-card">
        <RegionRanking
          :page-data="regionsData"
          :loading="regionsLoading"
          :error="regionsError"
          :level="regionLevel"
          :metric="metric"
          :rank-order="rankOrder"
          :city-selected="Boolean(applied.cityCode)"
          @change-level="changeRegionLevel"
          @page-change="changeRegionPage"
          @retry="retryRegions"
        />
      </el-card>

      <el-card shadow="never" class="panel-card">
        <TeaPreferenceChart
          :category-data="categoriesData"
          :category-loading="categoriesLoading"
          :category-error="categoriesError"
          :tea-data="teaRankingData"
          :tea-loading="teaRankingLoading"
          :tea-error="teaRankingError"
          :metric="metric"
          @retry-categories="retryCategories"
          @retry-teas="retryTeaRanking"
        />
      </el-card>

      <el-card shadow="never" class="panel-card">
        <TeaConversionTable
          :page-data="conversionData"
          :loading="conversionLoading"
          :error="conversionError"
          @page-change="changeConversionPage"
          @retry="retryConversion"
        />
      </el-card>

      <el-card shadow="never" class="panel-card">
        <AnalyticsTrendChart
          :data="trendData"
          :loading="trendLoading"
          :error="trendError"
          @retry="retryTrend"
        />
      </el-card>
    </div>
  </section>
</template>

<style scoped>
.regional-analytics { min-width: 0; --el-color-primary: #246047; container-type: inline-size; color: #263f32; }
.page-head { margin-bottom: 18px; }
h1 { margin: 0; font-size: 24px; color: #213a31; }
.page-head p { margin: 10px 0 0; font-size: 14px; color: #63796d; }
.condition-card, .filter-card, .panel-card { border-color: #e4ebe5; border-radius: 12px; }
.condition-card, .filter-card { margin-bottom: 16px; }
.condition-card :deep(.el-card__body) { padding: 16px 20px; }
.conditions { display: grid; grid-template-columns: 1.2fr 0.7fr 2fr; gap: 18px; align-items: center; }
.conditions > div { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; min-width: 0; }
.label { font-size: 12px; color: #83968b; }
.conditions strong { font-size: 15px; color: #246047; }
.definition { color: #4b6659; font-size: 13px; line-height: 1.6; }
.definition .label { flex-basis: 100%; }
.definition-alert { margin-bottom: 16px; border-radius: 10px; }
.definition-alert p { margin: 4px 0 0; font-size: 13px; line-height: 1.6; color: #4b6659; }
.filter-card :deep(.el-card__body) { padding: 16px 20px; }
.analytics-grid { display: grid; grid-template-columns: minmax(0, 1fr); gap: 18px; }
.panel-card { min-width: 0; }
.panel-card :deep(.el-card__body) { padding: 20px; }
@container (max-width: 900px) {
  .conditions { grid-template-columns: 1fr; gap: 10px; }
  .panel-card :deep(.el-card__body) { padding: 14px; }
}
@container (max-width: 440px) {
  .page-head p { line-height: 1.6; }
}
</style>
