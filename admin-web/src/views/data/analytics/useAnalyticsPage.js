import { computed, ref } from 'vue'
import {
  getAnalyticsCategoryRanking,
  getAnalyticsConversion,
  getAnalyticsOverview,
  getAnalyticsRegions,
  getAnalyticsTeaRanking,
  getAnalyticsTrend,
} from '@/api/admin-analytics'
import {
  ANALYTICS_PAGE_SIZE,
  buildAnalyticsParams,
  defaultDateRange,
  validateDateRange,
  validateOverview,
  validatePage,
  validateTrend,
} from '@/utils/analytics'
import { useLatestRequest } from './useLatestRequest.js'
import { isSupportedProvince } from '@/utils/region-map'

export function useAnalyticsPage() {
  const initialRange = defaultDateRange()
  const dateRange = ref([...initialRange])
  const applied = ref(buildAnalyticsParams({ startDate: initialRange[0], endDate: initialRange[1] }))
  const metric = ref('recommend')
  const rankOrder = ref('desc')
  const conversionSort = ref('conversionRate')
  const regionLevel = ref('city')
  const regionPage = ref(1)
  const conversionPage = ref(1)
  let mapRequested = false

  const overview = useLatestRequest(async (params, signal) =>
    validateOverview(await getAnalyticsOverview(params, signal)))

  const regions = useLatestRequest(async (params, signal) =>
    validatePage(await getAnalyticsRegions(params, signal), '地区排行'))

  // 全国省级统计独立于当前排行页码、地区筛选。
  const regionMap = useLatestRequest(async (params, signal) => {
    const result = validatePage(await getAnalyticsRegions(params, signal), '地区地图')
    if (result.total !== result.list.length) throw new Error('地图统计结果不完整')
    return result
  })

  const categories = useLatestRequest(async (params, signal) =>
    validatePage(await getAnalyticsCategoryRanking(
      buildAnalyticsParams({
        ...params, page: 1, pageSize: 100, sortBy: 'recommendUsers', sortOrder: 'desc',
      }),
      signal,
    ), '茶类偏好'))

  const teaRanking = useLatestRequest(async (params, signal) => {
    const common = { ...params, page: 1, pageSize: 10, sortOrder: 'desc' }
    const [recommend, favorite] = await Promise.all([
      getAnalyticsTeaRanking(buildAnalyticsParams({ ...common, sortBy: 'recommendUsers' }), signal),
      getAnalyticsTeaRanking(buildAnalyticsParams({ ...common, sortBy: 'favoriteUsers' }), signal),
    ])
    return {
      recommend: validatePage(recommend, '茶叶排行').list,
      favorite: validatePage(favorite, '茶叶排行').list,
    }
  })

  const conversion = useLatestRequest(async (params, signal) =>
    validatePage(await getAnalyticsConversion(params, signal), '推荐效果'))

  const trend = useLatestRequest(async (params, signal) =>
    validateTrend(await getAnalyticsTrend(params, signal)))

  function regionParams() {
    return buildAnalyticsParams({
      ...applied.value,
      level: regionLevel.value,
      page: regionPage.value,
      pageSize: ANALYTICS_PAGE_SIZE,
      sortBy: metric.value === 'favorite' ? 'favoriteUsers' : 'recommendUsers',
      sortOrder: rankOrder.value,
    })
  }

  function conversionParams() {
    return buildAnalyticsParams({
      ...applied.value,
      page: conversionPage.value,
      pageSize: ANALYTICS_PAGE_SIZE,
      sortBy: conversionSort.value,
      sortOrder: 'desc',
    })
  }

  function mapParams() {
    return buildAnalyticsParams({
      startDate: applied.value.startDate,
      endDate: applied.value.endDate,
      level: 'province',
      page: 1,
      pageSize: 100,
      sortBy: 'recommendUsers',
      sortOrder: 'desc',
    })
  }

  function loadRegionDetails() {
    overview.load(applied.value)
    regions.load(regionParams())
    categories.load(applied.value)
    teaRanking.load(applied.value)
    conversion.load(conversionParams())
    trend.load(applied.value)
  }

  function loadMap() {
    mapRequested = true
    regionMap.load(mapParams())
  }

  function loadAll() {
    loadRegionDetails()
    loadMap()
  }

  // 筛选栏、地图与 URL 使用同一个筛选提交入口。
  function applyFilters(filters) {
    const next = buildAnalyticsParams({
      startDate: filters.startDate,
      endDate: filters.endDate,
      provinceCode: filters.provinceCode,
      cityCode: filters.cityCode,
    })
    const dateChanged = next.startDate !== applied.value.startDate || next.endDate !== applied.value.endDate
    const regionChanged = next.provinceCode !== applied.value.provinceCode || next.cityCode !== applied.value.cityCode
    applied.value = next
    dateRange.value = [next.startDate, next.endDate]
    metric.value = filters.metric === 'favorite' ? 'favorite' : 'recommend'
    rankOrder.value = filters.rankOrder === 'asc' ? 'asc' : 'desc'
    conversionSort.value = ['conversionRate', 'convertedUsers', 'recommendUsers'].includes(filters.conversionSort)
      ? filters.conversionSort : 'conversionRate'
    if (regionChanged || next.cityCode) regionLevel.value = 'city'
    regionPage.value = 1
    conversionPage.value = 1
    loadRegionDetails()
    // 地图始终显示全国，切换地区或指标不重复请求地图统计。
    if (dateChanged || !mapRequested) loadMap()
  }

  function search() {
    const range = validateDateRange(dateRange.value)
    applied.value = buildAnalyticsParams({ ...applied.value, ...range })
    regionPage.value = 1
    conversionPage.value = 1
    loadAll()
  }

  function reset() {
    dateRange.value = defaultDateRange()
    metric.value = 'recommend'
    rankOrder.value = 'desc'
    conversionSort.value = 'conversionRate'
    applied.value = buildAnalyticsParams({
      startDate: dateRange.value[0], endDate: dateRange.value[1],
    })
    regionLevel.value = 'city'
    return search()
  }

  function refresh() {
    loadAll()
  }

  function selectProvince(provinceCode) {
    const code = String(provinceCode ?? '').trim()
    if (code && !isSupportedProvince(code)) throw new Error('所选地区暂不支持统计')
    if ((applied.value.provinceCode || '') === code && !applied.value.cityCode) return
    regionLevel.value = 'city'
    applyFilters({
      startDate: applied.value.startDate,
      endDate: applied.value.endDate,
      provinceCode: code,
      cityCode: '',
      metric: metric.value,
      rankOrder: rankOrder.value,
      conversionSort: conversionSort.value,
    })
  }

  function changeRegionLevel(level) {
    if (!['city', 'province'].includes(level) || (applied.value.cityCode && level === 'province')) return
    if (regionLevel.value === level) return
    regionLevel.value = level
    regionPage.value = 1
    regions.load(regionParams())
  }

  function changeRegionPage(page) {
    if (regionPage.value === page) return
    regionPage.value = page
    regions.load(regionParams())
  }

  function changeConversionPage(page) {
    if (conversionPage.value === page) return
    conversionPage.value = page
    conversion.load(conversionParams())
  }

  function retryOverview() {
    overview.load(applied.value)
  }

  function retryRegions() {
    regions.load(regionParams())
  }

  function retryRegionMap() {
    loadMap()
  }

  function retryCategories() {
    categories.load(applied.value)
  }

  function retryTeaRanking() {
    teaRanking.load(applied.value)
  }

  function retryConversion() {
    conversion.load(conversionParams())
  }

  function retryTrend() {
    trend.load(applied.value)
  }

  const loading = computed(() =>
    overview.loading.value
    || regions.loading.value
    || regionMap.loading.value
    || categories.loading.value
    || teaRanking.loading.value
    || conversion.loading.value
    || trend.loading.value)

  return {
    dateRange,
    applied,
    metric,
    rankOrder,
    conversionSort,
    regionLevel,
    regionPage,
    conversionPage,
    overviewData: overview.data,
    overviewLoading: overview.loading,
    overviewError: overview.error,
    regionsData: regions.data,
    regionsLoading: regions.loading,
    regionsError: regions.error,
    regionMapData: regionMap.data,
    regionMapLoading: regionMap.loading,
    regionMapError: regionMap.error,
    categoriesData: categories.data,
    categoriesLoading: categories.loading,
    categoriesError: categories.error,
    teaRankingData: teaRanking.data,
    teaRankingLoading: teaRanking.loading,
    teaRankingError: teaRanking.error,
    conversionData: conversion.data,
    conversionLoading: conversion.loading,
    conversionError: conversion.error,
    trendData: trend.data,
    trendLoading: trend.loading,
    trendError: trend.error,
    loading,
    applyFilters,
    search,
    reset,
    refresh,
    selectProvince,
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
  }
}
