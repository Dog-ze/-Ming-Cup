import { intents, label } from './ai-log.js'

const green = '#246047'
const red = '#cc5149'
const intentColors = {
  BREW_GUIDE: green, TEA_INFO: '#5486c5', RECOMMEND: '#d99a48',
  TEAWARE: '#9276c3', GENERAL: '#91a79a',
}

const validCount = n => Number.isSafeInteger(n) && n >= 0

// 后端按北京时间补齐了自然日。用 UTC 按日递增，避免浏览器时区影响日期校验。
export function validateTrendTotals({ trend, startDate, endDate, totalCount, failureCount }) {
  const rows = [...trend].sort((a, b) => String(a?.date).localeCompare(String(b?.date)))
  const start = Date.parse(startDate)
  const day = 86400000
  if (rows.length !== (Date.parse(endDate) - start) / day + 1) {
    throw new Error('问答趋势日期范围不完整')
  }
  let total = 0
  let failed = 0
  for (const [index, row] of rows.entries()) {
    const expected = new Date(start + index * day).toISOString().slice(0, 10)
    if (row?.date !== expected) throw new Error('问答趋势日期重复或缺失')
    if (!validCount(row.totalCount) || !validCount(row.failureCount) || row.failureCount > row.totalCount) {
      throw new Error('问答趋势统计数据异常')
    }
    total += row.totalCount
    failed += row.failureCount
  }
  if (total !== totalCount || failed !== failureCount) throw new Error('趋势图与统计卡片数据不一致')
  return rows
}

export function normalizeIntent(rows) {
  const seen = new Set()
  return rows.map(row => {
    const intent = typeof row?.intent === 'string' ? row.intent.trim() : ''
    if (!intent || !validCount(row.count)) throw new Error('问题类型统计数据异常')
    if (seen.has(intent)) throw new Error('问题类型统计存在重复分类')
    seen.add(intent)
    return {
      intent, name: label(intents, intent), value: row.count,
      itemStyle: { color: Object.hasOwn(intentColors, intent) ? intentColors[intent] : '#91a79a' },
    }
  }).filter(item => item.value > 0).sort((a, b) => b.value - a.value)
}

export function normalizeTeaRanking(rows) {
  return rows.map(row => {
    if (typeof row?.teaName !== 'string' || !validCount(row.count)) {
      throw new Error('茶叶排行榜统计数据异常')
    }
    return { teaName: row.teaName.trim(), count: row.count }
  }).filter(row => row.teaName && row.count > 0)
    // 稳定排序，次数相同保留数据库的茶名顺序。
    .sort((a, b) => b.count - a.count).slice(0, 10)
}

export function prepareCharts(data) {
  return {
    ...data,
    trend: validateTrendTotals(data),
    intentDistribution: normalizeIntent(data.intentDistribution),
    teaRanking: normalizeTeaRanking(data.teaRanking),
    missingTeaRanking: normalizeTeaRanking(data.missingTeaRanking),
  }
}

const tooltip = { confine: true, renderMode: 'richText' }
const splitLine = { lineStyle: { color: '#e8efea', type: 'dashed' } }
const textStyle = { color: '#53695c', fontSize: 12 }

export function createTrendOption(rows) {
  const single = rows.length === 1
  const line = (name, field, size) => ({
    id: field === 'totalCount' ? 'total' : 'failure',
    name, type: 'line', symbol: 'circle', symbolSize: size, cursor: 'pointer',
    showSymbol: true, showAllSymbol: true, data: rows.map(row => row[field]),
    emphasis: { focus: 'series' },
  })
  return {
    animationDuration: 350, color: [green, red],
    tooltip: { ...tooltip, trigger: 'axis', axisPointer: { type: 'line' } },
    legend: { top: 0, right: 0, itemWidth: 18, textStyle },
    grid: { top: 48, left: 10, right: 20, bottom: 10, outerBoundsMode: 'same' },
    xAxis: {
      type: 'category', data: rows.map(row => row.date), boundaryGap: single,
      axisTick: { show: false }, axisLine: { lineStyle: { color: '#dce7df' } },
      axisLabel: {
        ...textStyle, hideOverlap: true, formatter: date => date.slice(5),
        interval: rows.length <= 7 ? 'auto' : Math.ceil(rows.length / 8) - 1,
      },
    },
    yAxis: { type: 'value', min: 0, minInterval: 1, splitLine, axisLabel: textStyle },
    series: [
      { ...line('问答次数', 'totalCount', single ? 14 : rows.length <= 30 ? 7 : 4),
        lineStyle: { width: 3 }, areaStyle: { color: 'rgba(36,96,71,0.10)' } },
      line('异常次数', 'failureCount', single ? 9 : rows.length <= 30 ? 6 : 3),
    ],
  }
}

export function createIntentOption(items) {
  return {
    animationDuration: 350,
    tooltip: { ...tooltip, trigger: 'item', formatter: '{b}\n{c} 次（{d}%）' },
    series: [{
      id: 'intent', cursor: 'pointer',
      name: '问题类型', type: 'pie', radius: ['54%', '80%'], stillShowZeroSum: false,
      label: { show: false }, labelLine: { show: false },
      itemStyle: { borderColor: '#fff', borderWidth: 3, borderRadius: 5 },
      emphasis: { scaleSize: 5 }, data: items,
    }],
  }
}

export function shortTeaName(name) {
  const chars = [...name]
  return chars.length > 8 ? chars.slice(0, 8).join('') + '…' : name
}

export function createTeaRankingOption(rows) {
  return {
    animationDuration: 350,
    tooltip: { ...tooltip, trigger: 'axis', axisPointer: { type: 'shadow' } },
    grid: { top: 8, left: 4, right: 56, bottom: 8, outerBoundsMode: 'same' },
    xAxis: { type: 'value', min: 0, minInterval: 1, splitLine, axisLabel: { ...textStyle, hideOverlap: true } },
    yAxis: {
      type: 'category', inverse: true, data: rows.map(row => row.teaName),
      axisTick: { show: false }, axisLine: { show: false },
      axisLabel: { ...textStyle, interval: 0, formatter: shortTeaName },
    },
    series: [{
      id: 'tea-ranking', cursor: 'pointer', name: '提问次数', type: 'bar', barMaxWidth: 20,
      label: { ...textStyle, show: true, position: 'right', formatter: '{c}' },
      data: rows.map((row, index) => ({
        value: row.count, teaName: row.teaName,
        itemStyle: { color: index < 3 ? green : '#75a98a', borderRadius: [0, 5, 5, 0] },
      })),
    }],
  }
}
