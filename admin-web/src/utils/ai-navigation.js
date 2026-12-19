import { validateDateRange } from './ai-overview.js'
import { intents } from './ai-log.js'

const destinations = {
  total: { target: 'logs', title: '全部问答记录', filters: {} },
  success: { target: 'logs', title: '正常完成记录', filters: { statusGroup: 'NORMAL' } },
  duration: {
    target: 'logs', title: '有效响应耗时记录',
    filters: { statusGroup: 'FINISHED', hasDuration: true },
  },
  failure: { target: 'errors', title: '已失败记录', filters: { failedOnly: true } },
}

export function canOpenCard(key, overview) {
  if (!overview) return false
  switch (key) {
    case 'total': return overview.totalCount > 0
    case 'success': return overview.normalCount > 0
    case 'duration': return overview.averageDurationMs != null
    case 'failure': return overview.failureCount > 0
    default: return false
  }
}

function overviewRange(overview) {
  if (!overview) throw new Error('数据概览尚未加载完成')
  return validateDateRange([overview.startDate, overview.endDate])
}

export function buildCardNavigation(cardKey, overview) {
  if (!Object.hasOwn(destinations, cardKey)) throw new Error('不支持的统计卡片')
  const range = overviewRange(overview)
  const { target, title, filters } = destinations[cardKey]
  return { cardKey, target, title, filters: { ...filters, ...range } }
}

export function buildTrendNavigation(overview, date, type) {
  const range = overviewRange(overview)
  const day = validateDateRange([date, date])
  const row = overview.trend?.find(item => item.date === date)
  if (date < range.startDate || date > range.endDate || !row) throw new Error('日期不在当前趋势内')
  if (type !== 'total' && type !== 'failure') throw new Error('未知趋势类型')
  const count = type === 'total' ? row.totalCount : row.failureCount
  if (!(count > 0)) throw new Error('当天暂无对应记录')
  const { target, title, filters } = destinations[type]
  return { cardKey: 'trend-' + type + '-' + date, target, title: '当日' + title, filters: { ...day, ...filters } }
}

export function buildIntentNavigation(overview, intent) {
  const range = overviewRange(overview)
  if (!Object.hasOwn(intents, intent) || !overview.intentDistribution?.some(i => i.intent === intent && i.value > 0)) {
    throw new Error('当前问题类型暂无可查询记录')
  }
  return {
    cardKey: 'intent-' + intent, target: 'logs', title: intents[intent] + '相关记录',
    filters: { ...range, scope: 'IN_SCOPE', intent },
  }
}

function teaNavigation(overview, value, missing) {
  const range = overviewRange(overview)
  const teaName = typeof value === 'string' ? value.trim() : ''
  const rows = missing ? overview.missingTeaRanking : overview.teaRanking
  if (!teaName || [...teaName].length > 100 || !rows?.some(i => i.teaName === teaName && i.count > 0)) {
    throw new Error('当前排行中没有可查询的茶叶')
  }
  // 两个榜单的统计条件不同，未命中榜不额外限制 scope。
  const filters = missing ? { status: 'TEA_NOT_FOUND' } : { scope: 'IN_SCOPE' }
  return {
    cardKey: (missing ? 'missing-' : 'tea-') + teaName, target: 'logs',
    title: (missing ? '茶库未命中 · ' : '热门茶叶 · ') + teaName,
    filters: { ...range, ...filters, teaName, exactTeaName: true },
  }
}

export const buildTeaNavigation = (overview, value) => teaNavigation(overview, value, false)
export const buildMissingTeaNavigation = (overview, value) => teaNavigation(overview, value, true)

export function navigationToForm(navigation) {
  if (!navigation) return {}
  const { startDate, endDate, ...filters } = navigation.filters
  return { ...filters, dateRange: [startDate, endDate] }
}
