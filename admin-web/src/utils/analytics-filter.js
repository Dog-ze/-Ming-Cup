import regionDictionary from '../assets/analytics-regions.json' with { type: 'json' }
import { defaultDateRange, validateDateRange, buildAnalyticsParams } from './analytics.js'

export const VIEW_METRICS = [
  { value: 'recommend', label: '推荐人数' },
  { value: 'favorite', label: '收藏人数' },
]
export const CONVERSION_SORTS = [
  { value: 'conversionRate', label: '转化率' },
  { value: 'convertedUsers', label: '归因收藏人数' },
  { value: 'recommendUsers', label: '推荐人数' },
]
const provinceMap = new Map()
const citiesMap = new Map()
for (const region of regionDictionary) {
  provinceMap.set(region.provinceCode, region.provinceName)
  if (!citiesMap.has(region.provinceCode)) citiesMap.set(region.provinceCode, [])
  citiesMap.get(region.provinceCode).push({ value: region.cityCode, label: region.cityName })
}
export const PROVINCE_OPTIONS = [
  { value: '', label: '全国' },
  ...[...provinceMap].map(([value, label]) => ({ value, label }))
    .sort((a, b) => a.value.localeCompare(b.value)),
]
export function getCityOptions(provinceCode) {
  if (!provinceCode || !provinceMap.has(provinceCode)) return []
  return [{ value: '', label: '全部城市' }, ...citiesMap.get(provinceCode)]
}
export const isValidProvince = (code) => code === '' || provinceMap.has(code)
export const isValidCity = (province, city) => !city || (citiesMap.get(province) || []).some(({ value }) => value === city)

export function formatRegionName(provinceCode, cityCode) {
  if (!provinceCode) return '全国'
  const provinceName = provinceMap.get(provinceCode) || '未知地区'
  const cityName = (citiesMap.get(provinceCode) || []).find(({ value }) => value === cityCode)?.label
  return !cityName || cityName === provinceName ? provinceName : `${provinceName} / ${cityName}`
}

export function defaultAnalyticsFilter(now = new Date()) {
  const [startDate, endDate] = defaultDateRange(now)
  return { startDate, endDate, provinceCode: '', cityCode: '', metric: 'recommend',
    rankOrder: 'desc', conversionSort: 'conversionRate' }
}

export function validateAnalyticsFilter(input) {
  const range = validateDateRange([input.startDate, input.endDate])
  const provinceCode = String(input.provinceCode ?? '').trim()
  const cityCode = String(input.cityCode ?? '').trim()
  if (!isValidProvince(provinceCode)) throw new Error('省份选择不正确')
  if (!isValidCity(provinceCode, cityCode)) throw new Error('城市不属于当前省份')
  if (!VIEW_METRICS.some(({ value }) => value === input.metric)) throw new Error('统计指标不正确')
  if (!['asc', 'desc'].includes(input.rankOrder)) throw new Error('排行榜排序方式不正确')
  if (!CONVERSION_SORTS.some(({ value }) => value === input.conversionSort)) throw new Error('推荐效果排序字段不正确')
  return { ...range, provinceCode, cityCode, metric: input.metric, rankOrder: input.rankOrder, conversionSort: input.conversionSort }
}

export function readFilterQuery(query = {}, now = new Date()) {
  const defaults = defaultAnalyticsFilter(now)
  const text = (value) => typeof value === 'string' ? value : ''
  let range
  try { range = validateDateRange([text(query.startDate), text(query.endDate)]) }
  catch { range = { startDate: defaults.startDate, endDate: defaults.endDate } }
  let provinceCode = text(query.provinceCode)
  let cityCode = text(query.cityCode)
  if (!isValidProvince(provinceCode)) provinceCode = cityCode = ''
  if (!isValidCity(provinceCode, cityCode)) cityCode = ''
  return validateAnalyticsFilter({
    ...range, provinceCode, cityCode,
    metric: VIEW_METRICS.some(({ value }) => value === query.metric) ? query.metric : defaults.metric,
    rankOrder: ['asc', 'desc'].includes(query.rankOrder) ? query.rankOrder : defaults.rankOrder,
    conversionSort: CONVERSION_SORTS.some(({ value }) => value === query.conversionSort)
      ? query.conversionSort : defaults.conversionSort,
  })
}

export function buildFilterQuery(input) {
  const filter = validateAnalyticsFilter(input)
  const { startDate, endDate, metric, rankOrder, conversionSort } = filter
  return { startDate, endDate, metric, rankOrder, conversionSort,
    ...(filter.provinceCode ? { provinceCode: filter.provinceCode } : {}),
    ...(filter.cityCode ? { cityCode: filter.cityCode } : {}) }
}

export function buildFilterApiParams(input) {
  const { startDate, endDate, provinceCode, cityCode } = validateAnalyticsFilter(input)
  return buildAnalyticsParams({ startDate, endDate, provinceCode, cityCode })
}

export function sameFilterQuery(first, second) {
  const firstKeys = Object.keys(first)
  return firstKeys.length === Object.keys(second).length && firstKeys.every((key) => first[key] === second[key])
}
