export const DEFAULT_RANGE_DAYS = 7
export const MAX_RANGE_DAYS = 90
export const ANALYTICS_PAGE_SIZE = 10
const MAX_PAGE_SIZE = 100
const BUSINESS_TIME_ZONE = 'Asia/Shanghai'

// 与后端一致，按 Asia/Shanghai 的业务日期计算，避免浏览器时区和夏令时影响。
const shanghaiDateFormatter = new Intl.DateTimeFormat('en-US', {
  timeZone: BUSINESS_TIME_ZONE,
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
})

const sortFields = new Map([
  ['recommendusers', 'recommendUsers'],
  ['favoriteusers', 'favoriteUsers'],
  ['conversionrate', 'conversionRate'],
  ['convertedusers', 'convertedUsers'],
])

const DATE_RE = /^\d{4}-\d{2}-\d{2}$/

function parseDate(value) {
  if (typeof value !== 'string' || !DATE_RE.test(value)) {
    throw new Error('日期格式不正确')
  }
  const [year, month, day] = value.split('-').map(Number)
  if (year < 1000) throw new Error('日期超出允许范围')
  const time = Date.UTC(year, month - 1, day)
  if (new Date(time).toISOString().slice(0, 10) !== value) throw new Error('日期不存在')
  return time
}

export function shanghaiToday(now = new Date()) {
  const parts = Object.fromEntries(
    shanghaiDateFormatter.formatToParts(now).map((part) => [part.type, part.value]),
  )
  return `${parts.year}-${parts.month}-${parts.day}`
}

export function defaultDateRange(now = new Date(), days = DEFAULT_RANGE_DAYS) {
  if (!Number.isSafeInteger(days) || days < 1 || days > MAX_RANGE_DAYS) {
    throw new Error('查询天数不正确')
  }
  const endDate = shanghaiToday(now)
  const startDate = new Date(parseDate(endDate) - (days - 1) * 86400000).toISOString().slice(0, 10)
  return [startDate, endDate]
}

export function validateDateRange(range) {
  if (!Array.isArray(range) || range.length !== 2 || !range[0] || !range[1]) {
    throw new Error('请选择完整的日期范围')
  }
  const startDate = String(range[0]).trim()
  const endDate = String(range[1]).trim()
  const days = (parseDate(endDate) - parseDate(startDate)) / 86400000 + 1
  if (days < 1) throw new Error('开始日期不能晚于结束日期')
  if (days > MAX_RANGE_DAYS) throw new Error('查询范围不能超过90天')
  return { startDate, endDate }
}

export function buildAnalyticsParams(input = {}) {
  const params = {}
  const { startDate, endDate, provinceCode, cityCode, level, page, pageSize, sortBy, sortOrder } = input

  if ((startDate == null) !== (endDate == null)) {
    throw new Error('开始日期和结束日期必须同时填写')
  }
  if (startDate != null) {
    const range = validateDateRange([startDate, endDate])
    params.startDate = range.startDate
    params.endDate = range.endDate
  }

  const province = typeof provinceCode === 'string' ? provinceCode.trim().toUpperCase() : ''
  const city = typeof cityCode === 'string' ? cityCode.trim().toUpperCase() : ''
  if (province) params.provinceCode = province
  if (city) params.cityCode = city

  if (level != null && level !== '') {
    const normalizedLevel = String(level).trim().toLowerCase()
    if (!['city', 'province'].includes(normalizedLevel)) throw new Error('地区层级不正确')
    params.level = normalizedLevel
  }

  if (page != null) {
    if (!Number.isSafeInteger(page) || page < 1) throw new Error('页码必须大于或等于1')
    params.page = page
  }
  if (pageSize != null) {
    if (!Number.isSafeInteger(pageSize) || pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
      throw new Error('每页数量必须在1到100之间')
    }
    params.pageSize = pageSize
  }
  if (sortBy != null && sortBy !== '') {
    const normalizedSort = sortFields.get(String(sortBy).trim().toLowerCase())
    if (!normalizedSort) throw new Error('排序字段不正确')
    params.sortBy = normalizedSort
  }
  if (sortOrder != null && sortOrder !== '') {
    const normalizedOrder = String(sortOrder).trim().toLowerCase()
    if (!['asc', 'desc'].includes(normalizedOrder)) throw new Error('排序方向不正确')
    params.sortOrder = normalizedOrder
  }
  return params
}

export const isCount = (value) => Number.isSafeInteger(value) && value >= 0
export const isRate = (value) => Number.isFinite(value) && value >= 0 && value <= 100

const countFormatter = new Intl.NumberFormat('zh-CN')
export const formatCount = (value) => (isCount(value) ? countFormatter.format(value) : '—')
export const formatAnalyticsRate = (value) => (isRate(value) ? `${Number(value).toFixed(2)}%` : '—')

export function displaySampleCount(value, insufficientSample = false) {
  if (insufficientSample) return '样本不足'
  return formatCount(value)
}

export function displayRate(value, { insufficientSample = false, recommendUsers } = {}) {
  if (recommendUsers === 0) return '暂无数据'
  if (insufficientSample) return '样本不足'
  return formatAnalyticsRate(value)
}

export function displayTopTea(value, insufficientSample = false) {
  if (typeof value === 'string' && value.trim()) return value.trim()
  return insufficientSample ? '样本不足' : '—'
}

export function formatPeriod(startDate, endDate) {
  if (typeof startDate !== 'string' || typeof endDate !== 'string' || !startDate || !endDate) return '—'
  return startDate === endDate ? startDate : `${startDate} 至 ${endDate}`
}

export function validateOverview(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('概览数据返回格式异常')
  validateDateRange([data.startDate, data.endDate])
  for (const key of [
    'recommendUsers', 'recommendCount', 'favoriteUsers', 'validFavoriteCount', 'cancelFavoriteCount',
  ]) {
    if (data[key] !== null && !isCount(data[key])) throw new Error('概览统计字段异常')
  }
  if (data.convertedUsers !== null && data.convertedUsers !== undefined && !isCount(data.convertedUsers)) {
    throw new Error('概览转化数据异常')
  }
  if (data.conversionRate !== null && data.conversionRate !== undefined && !isRate(data.conversionRate)) {
    throw new Error('概览转化率数据异常')
  }
  return data
}

export function validatePage(data, label = '分析数据') {
  if (!data || typeof data !== 'object' || Array.isArray(data)
    || !Array.isArray(data.list)
    || !isCount(data.total)
    || !Number.isSafeInteger(data.page) || data.page < 1
    || !Number.isSafeInteger(data.pageSize) || data.pageSize < 1 || data.pageSize > MAX_PAGE_SIZE) {
    throw new Error(`${label}返回格式异常`)
  }
  return data
}

export function validateTrend(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data) || !Array.isArray(data.points)) {
    throw new Error('趋势数据返回格式异常')
  }
  const start = parseDate(data.startDate)
  const end = parseDate(data.endDate)
  if (end < start) throw new Error('趋势日期范围异常')
  const expectedDays = (end - start) / 86400000 + 1
  if (data.points.length !== expectedDays) throw new Error('趋势日期范围不完整')
  for (const [index, point] of data.points.entries()) {
    const expected = new Date(start + index * 86400000).toISOString().slice(0, 10)
    if (point?.date !== expected) throw new Error('趋势日期重复或缺失')
    for (const key of [
      'recommendUsers', 'recommendCount', 'favoriteUsers', 'validFavoriteCount', 'cancelFavoriteCount',
    ]) {
      if (point[key] !== null && !isCount(point[key])) throw new Error('趋势统计数据异常')
    }
    if (point.convertedUsers !== null && point.convertedUsers !== undefined && !isCount(point.convertedUsers)) {
      throw new Error('趋势转化数据异常')
    }
    if (point.conversionRate !== null && point.conversionRate !== undefined && !isRate(point.conversionRate)) {
      throw new Error('趋势转化率数据异常')
    }
  }
  return data
}
