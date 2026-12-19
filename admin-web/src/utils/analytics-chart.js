import { formatAnalyticsRate, formatCount, isCount } from './analytics.js'

const green = '#246047'
const blue = '#5486c5'
const categoryColors = ['#246047', '#5486c5', '#d99a48', '#9276c3', '#91a79a', '#c97a7a', '#5c9c87', '#b48a52']

const tooltip = { confine: true, renderMode: 'richText' }
const splitLine = { lineStyle: { color: '#e8efea', type: 'dashed' } }
const textStyle = { color: '#53695c', fontSize: 12 }

export function shortTeaName(name) {
  const chars = [...String(name ?? '')]
  return chars.length > 8 ? chars.slice(0, 8).join('') + '…' : chars.join('')
}

export function normalizeCategoryItems(rows = [], metric = 'recommend') {
  const favorite = metric === 'favorite'
  const field = favorite ? 'favoriteUsers' : 'recommendUsers'
  const flag = favorite ? 'favoriteInsufficientSample' : 'recommendInsufficientSample'
  const validRows = Array.isArray(rows) ? rows : []
  const hiddenCount = validRows.filter((row) => row?.[flag]).length
  const items = validRows
    .filter((row) => typeof row?.category === 'string' && row.category.trim())
    .filter((row) => isCount(row[field]) && row[field] > 0)
    .map((row) => ({ name: row.category.trim(), value: row[field] }))
    .sort((a, b) => b.value - a.value)
    .map((item, index) => ({ ...item, color: categoryColors[index % categoryColors.length] }))
  return { items, hiddenCount }
}

export function normalizeTeaRankingItems(rows = [], metric = 'recommend') {
  const favorite = metric === 'favorite'
  const field = favorite ? 'favoriteUsers' : 'recommendUsers'
  const flag = favorite ? 'favoriteInsufficientSample' : 'recommendInsufficientSample'
  const validRows = Array.isArray(rows) ? rows : []
  const hiddenCount = validRows.filter((row) => row?.[flag]).length
  const items = validRows
    .filter((row) => typeof row?.teaName === 'string' && row.teaName.trim())
    .filter((row) => isCount(row[field]) && row[field] > 0)
    .map((row) => ({ teaId: row.teaId, name: row.teaName.trim(), value: row[field] }))
    .sort((a, b) => b.value - a.value)
    .slice(0, 10)
  return { items, hiddenCount }
}

export function createCategoryOption(items) {
  return {
    animationDuration: 350,
    tooltip: { ...tooltip, trigger: 'item', formatter: '{b}\n{c} 人（{d}%）' },
    series: [{
      id: 'category',
      name: '茶类偏好',
      type: 'pie',
      radius: ['54%', '80%'],
      stillShowZeroSum: false,
      label: { show: false },
      labelLine: { show: false },
      itemStyle: { borderColor: '#fff', borderWidth: 3, borderRadius: 5 },
      emphasis: { scaleSize: 5 },
      data: items.map((item, index) => ({
        name: item.name,
        value: item.value,
        itemStyle: { color: item.color ?? categoryColors[index % categoryColors.length] },
      })),
    }],
  }
}

export function createTeaRankingOption(items, seriesName = '推荐人数') {
  return {
    animationDuration: 350,
    tooltip: {
      ...tooltip,
      trigger: 'axis',
      axisPointer: { type: 'shadow' },
      formatter: (params) => {
        const entry = Array.isArray(params) ? params[0] : params
        if (!entry) return ''
        return `${entry.name}\n${seriesName}：${entry.value} 人`
      },
    },
    grid: { top: 8, left: 4, right: 56, bottom: 8, outerBoundsMode: 'same' },
    xAxis: {
      type: 'value',
      min: 0,
      minInterval: 1,
      splitLine,
      axisLabel: { ...textStyle, hideOverlap: true },
    },
    yAxis: {
      type: 'category',
      inverse: true,
      data: items.map((item) => item.name),
      axisTick: { show: false },
      axisLine: { show: false },
      axisLabel: { ...textStyle, interval: 0, formatter: shortTeaName },
    },
    series: [{
      id: 'tea-ranking',
      name: seriesName,
      type: 'bar',
      barMaxWidth: 20,
      label: { ...textStyle, show: true, position: 'right', formatter: '{c}' },
      data: items.map((item, index) => ({
        value: item.value,
        itemStyle: { color: index < 3 ? green : '#75a98a', borderRadius: [0, 5, 5, 0] },
      })),
    }],
  }
}

export function createAnalyticsTrendOption(points) {
  const single = points.length === 1
  const line = (name, field, color) => ({
    id: field,
    name,
    type: 'line',
    symbol: 'circle',
    symbolSize: single ? 14 : points.length <= 30 ? 7 : 4,
    cursor: 'default',
    showSymbol: true,
    showAllSymbol: true,
    data: points.map((point) => point[field]),
    lineStyle: { width: 3, color },
    itemStyle: { color },
    emphasis: { focus: 'series' },
  })
  return {
    animationDuration: 350,
    color: [green, blue],
    tooltip: {
      ...tooltip,
      trigger: 'axis',
      axisPointer: { type: 'line' },
      formatter: (params) => {
        const entry = Array.isArray(params) ? params[0] : params
        const point = points[entry?.dataIndex]
        if (!point) return ''
        const rateText = point.recommendUsers === 0
          ? '暂无数据'
          : point.conversionInsufficientSample
            ? '样本不足'
            : formatAnalyticsRate(point.conversionRate)
        return [
          point.date,
          `推荐用户：${formatCount(point.recommendUsers)} 人`,
          `推荐量：${formatCount(point.recommendCount)} 次`,
          `收藏用户：${formatCount(point.favoriteUsers)} 人`,
          `有效收藏：${formatCount(point.validFavoriteCount)} 次`,
          `取消收藏：${formatCount(point.cancelFavoriteCount)} 次`,
          `推荐收藏转化率：${rateText}`,
        ].join('\n')
      },
    },
    legend: { top: 0, right: 0, itemWidth: 18, textStyle },
    grid: { top: 48, left: 10, right: 20, bottom: 10, outerBoundsMode: 'same' },
    xAxis: {
      type: 'category',
      data: points.map((point) => point.date),
      boundaryGap: single,
      axisTick: { show: false },
      axisLine: { lineStyle: { color: '#dce7df' } },
      axisLabel: {
        ...textStyle,
        hideOverlap: true,
        formatter: (date) => date.slice(5),
        interval: points.length <= 7 ? 'auto' : Math.ceil(points.length / 8) - 1,
      },
    },
    yAxis: { type: 'value', min: 0, minInterval: 1, splitLine, axisLabel: textStyle },
    series: [
      { ...line('推荐用户', 'recommendUsers', green), areaStyle: { color: 'rgba(36,96,71,0.10)' } },
      line('收藏用户', 'favoriteUsers', blue),
    ],
  }
}
