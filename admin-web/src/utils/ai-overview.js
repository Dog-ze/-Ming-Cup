import { duration } from './ai-log.js'

export const DEFAULT_OVERVIEW_DAYS = 7
export const MAX_OVERVIEW_DAYS = 90
export const OVERVIEW_DATE_OPTIONS = [
  { label: '今日', value: 1 },
  { label: '近7天', value: 7 },
  { label: '近30天', value: 30 },
  { label: '自定义', value: 'custom' },
]

// 按自然日计算间隔，不让浏览器时区或夏令时改变日期。
function parseDate(value) {
  if (typeof value !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    throw new Error('日期格式不正确')
  }
  const [year, month, day] = value.split('-').map(Number)
  if (year < 1000) throw new Error('日期超出允许范围')
  const time = Date.UTC(year, month - 1, day)
  if (new Date(time).toISOString().slice(0, 10) !== value) throw new Error('日期不存在')
  return time
}

export function validateDateRange(range) {
  if (!Array.isArray(range) || range.length !== 2 || !range[0] || !range[1]) {
    throw new Error('请选择完整的日期范围')
  }
  const [startDate, endDate] = range
  const days = (parseDate(endDate) - parseDate(startDate)) / 86400000 + 1
  if (days < 1) throw new Error('开始日期不能晚于结束日期')
  if (days > MAX_OVERVIEW_DAYS) throw new Error('自定义查询范围不能超过90天')
  return { startDate, endDate }
}

export function buildOverviewParams(days, range) {
  if (days === 'custom') return validateDateRange(range)
  if (![1, 7, 30].includes(days)) throw new Error('查询天数仅支持1天、7天或30天')
  return { days }
}

const isCount = value => Number.isSafeInteger(value) && value >= 0
const isRate = value => Number.isFinite(value) && value >= 0 && value <= 100
const counts = ['totalCount', 'finishedCount', 'normalCount', 'failureCount', 'processingCount', 'retryTotal']
const lists = ['trend', 'intentDistribution', 'teaRanking', 'missingTeaRanking']

export function checkOverviewData(data) {
  if (!data || typeof data !== 'object' || Array.isArray(data)) throw new Error('数据概览返回格式异常')
  validateDateRange([data.startDate, data.endDate])
  if (!counts.every(key => isCount(data[key]))) throw new Error('数据概览统计字段异常')
  if (data.finishedCount + data.processingCount !== data.totalCount) {
    throw new Error('问答总次数与处理状态统计不一致')
  }
  if (data.normalCount + data.failureCount !== data.finishedCount) {
    throw new Error('正常完成次数与异常次数统计不一致')
  }
  if (data.finishedCount === 0 ? data.successRate !== null : !isRate(data.successRate)) {
    throw new Error('处理成功率数据异常')
  }
  const ms = data.averageDurationMs
  if (ms !== null && (!Number.isFinite(ms) || ms < 0 || !data.finishedCount)) {
    throw new Error('平均响应时间数据异常')
  }
  if (!lists.every(key => Array.isArray(data[key]))) throw new Error('数据概览图表数据异常')
  return data
}

const formatter = new Intl.NumberFormat('zh-CN')
export const formatCount = value => isCount(value) ? formatter.format(value) : '—'
export const formatSuccessRate = value => isRate(value) ? value.toFixed(2) + '%' : '—'
export const formatAverageDuration = value => duration(value)

export function formatOverviewDate(data) {
  if (!data?.startDate || !data?.endDate) return '—'
  return data.startDate === data.endDate ? data.startDate : data.startDate + ' 至 ' + data.endDate
}
