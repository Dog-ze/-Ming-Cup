import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import { init } from 'echarts'
import { checkOverviewData } from '../src/utils/ai-overview.js'
import {
  validateTrendTotals, normalizeIntent, normalizeTeaRanking, prepareCharts, shortTeaName,
  createTrendOption, createIntentOption, createTeaRankingOption,
} from '../src/utils/ai-chart.js'

const trend = [
  { date: '2026-12-12', totalCount: 35, failureCount: 2 },
  { date: '2026-12-13', totalCount: 56, failureCount: 3 },
  { date: '2026-12-14', totalCount: 48, failureCount: 1 },
]
const sample = {
  startDate: trend[0].date, endDate: trend[2].date, totalCount: 139, failureCount: 6,
  processingCount: 0, finishedCount: 139, normalCount: 133, averageDurationMs: 400,
  successRate: 95.68, retryTotal: 3, trend,
  intentDistribution: [{ intent: 'BREW_GUIDE', count: 40 }, { intent: 'TEA_INFO', count: 25 }],
  teaRanking: [{ teaName: '西湖龙井', count: 28 }, { teaName: '碧螺春', count: 20 }],
  missingTeaRanking: [{ teaName: '碧螺春', count: 20 }],
}

test('同一份概览响应生成卡片和图表，不改变原始数据', () => {
  const copy = structuredClone(sample)
  const data = prepareCharts(checkOverviewData(copy))
  assert.deepEqual(copy, sample)
  assert.deepEqual(data.trend, trend)
  assert.equal(data.totalCount, 139)
  assert.equal(data.intentDistribution.reduce((n, item) => n + item.value, 0), 65)
  assert.deepEqual(data.missingTeaRanking, sample.missingTeaRanking)
})

test('日期排序跨月、补零日和跨年', () => {
  const points = ['2027-01-01', '2026-12-31'].map(date => ({ date, totalCount: 0, failureCount: 0 }))
  const data = prepareCharts({ ...sample, startDate: '2026-12-31', endDate: '2027-01-01', trend: points,
    failureCount: 0, totalCount: 0, intentDistribution: [], teaRanking: [], missingTeaRanking: [] })
  assert.deepEqual(data.trend.map(r => r.date), ['2026-12-31', '2027-01-01'])
  assert.deepEqual(data.teaRanking, [])
  assert.deepEqual(data.intentDistribution, [])
})

for (const [label, change] of [
  ['问答总数不一致', { totalCount: 140 }],
  ['异常次数不一致', { failureCount: 7 }],
  ['缺少一天', { trend: trend.slice(1) }],
  ['重复日期', { trend: [trend[0], trend[0], trend[2]] }],
  ['非法日期', { trend: [...trend.slice(0, 2), { ...trend[2], date: '2026-12-32' }] }],
  ['负数', { trend: [trend[0], trend[1], { ...trend[2], failureCount: -1 }] }],
  ['异常超过总数', { trend: [trend[0], trend[1], { ...trend[2], failureCount: 49 }] }],
]) {
  test('拒绝趋势数据异常 ' + label, () => assert.throws(() => validateTrendTotals({ ...sample, ...change })))
}

test('五类意图复用中文标签和独立配色', () => {
  const rows = ['BREW_GUIDE', 'TEA_INFO', 'RECOMMEND', 'TEAWARE', 'GENERAL']
    .map((intent, i) => ({ intent, count: 5 - i }))
  const items = normalizeIntent(rows)
  assert.deepEqual(items.map(r => r.name), ['冲泡方法', '茶叶知识', '茶叶推荐', '茶具使用', '其他茶相关问题'])
  assert.equal(new Set(items.map(r => r.itemStyle.color)).size, 5)
  assert.equal(normalizeIntent([{ intent: 'NEW', count: 1 }])[0].name, 'NEW')
  assert.deepEqual(normalizeIntent([{ intent: 'GENERAL', count: 0 }]), [])
})

test('拒绝重复和无效分类', () => {
  const row = sample.intentDistribution[0]
  assert.throws(() => normalizeIntent([row, row]), /重复/)
  for (const bad of [null, { ...row, count: -1 }, { ...row, intent: ' ' }]) {
    assert.throws(() => normalizeIntent([bad]))
  }
})

test('两种排行按次数降序取前十，同次数保留服务端顺序', () => {
  const rows = Array.from({ length: 12 }, (_, i) => ({ teaName: '茶' + i, count: i + 1 }))
  const ranked = normalizeTeaRanking(rows)
  assert.equal(ranked.length, 10)
  assert.equal(ranked[0].count, 12)
  assert.equal(ranked[9].count, 3)
  assert.equal(rows[0].count, 1)
  const ties = [{ teaName: '铁观音', count: 2 }, { teaName: '西湖龙井', count: 2 }]
  assert.deepEqual(normalizeTeaRanking(ties), ties)
})

test('排行剔除空白和零次，错误次数不能当成空数据', () => {
  assert.deepEqual(normalizeTeaRanking([{ teaName: '  ', count: 10 }, { teaName: '茶', count: 0 }]), [])
  assert.throws(() => normalizeTeaRanking([{ teaName: '茶', count: -1 }]))
})

test('长茶名仅截断轴标签，原名仍用于悬停提示', () => {
  const name = '杭州西湖明前特级龙井茶'
  const option = createTeaRankingOption([{ teaName: name, count: 20 }])
  assert.equal(shortTeaName('龙井'), '龙井')
  assert.equal(option.yAxis.axisLabel.formatter(name), '杭州西湖明前特级…')
  assert.equal(option.yAxis.data[0], name)
  assert.equal(option.yAxis.inverse, true)
  assert.equal(option.tooltip.renderMode, 'richText')
})

function render(t, option, width = 460, height = 310) {
  const chart = init(null, null, { renderer: 'svg', ssr: true, width, height })
  t.after(() => chart.dispose())
  chart.setOption({ ...option, animation: false }, { notMerge: true })
  const svg = chart.renderToSVGString()
  assert.match(svg, /<svg/)
  assert.doesNotMatch(svg, /NaN|Infinity/)
  return { chart, svg }
}

test('单日趋势渲染独立数据点，图例可切换', t => {
  const option = createTrendOption(trend.slice(0, 1))
  assert.equal(option.xAxis.boundaryGap, true)
  assert.ok(option.series.every(line => line.showSymbol))
  const { chart, svg } = render(t, option, 300)
  assert.match(svg, /12-12/)
  assert.match(svg, /问答次数/)
  assert.match(svg, /异常次数/)
  chart.dispatchAction({ type: 'legendToggleSelect', name: '异常次数' })
  assert.equal(chart.getOption().legend[0].selected['异常次数'], false)
})

test('90天趋势减少标签，切换日期后替换旧数据', t => {
  const rows = Array.from({ length: 90 }, (_, i) => ({
    date: new Date(Date.UTC(2026, 0, 1 + i)).toISOString().slice(0, 10), totalCount: 5, failureCount: 1,
  }))
  const option = createTrendOption(rows)
  assert.equal(option.xAxis.axisLabel.interval, 11)
  const { chart, svg } = render(t, option)
  assert.match(svg, /01-01/)
  chart.setOption({ ...createTrendOption(trend), animation: false }, { notMerge: true })
  chart.resize({ width: 320, height: 260 })
  assert.deepEqual(chart.getOption().series.map(s => s.data), [[35, 56, 48], [2, 3, 1]])
  assert.doesNotMatch(chart.renderToSVGString(), /01-01/)
})

test('环形图可渲染扇区', t => {
  const option = createIntentOption(normalizeIntent(sample.intentDistribution))
  assert.ok(option.tooltip.formatter.includes('\n'))
  const { svg } = render(t, option, 300, 210)
  for (const item of option.series[0].data) assert.ok(svg.includes(item.itemStyle.color))
})

test('横向排行渲染前三名和其他名次的不同颜色', t => {
  const rows = [...sample.teaRanking, { teaName: '铁观音', count: 15 }, { teaName: '白茶', count: 9 }]
  const { svg } = render(t, createTeaRankingOption(rows))
  assert.match(svg, /西湖龙井/)
  assert.match(svg, /#246047/)
  assert.match(svg, /#75a98a/)
})

for (const name of ['AiOverview', 'AiTrendChart', 'AiIntentChart', 'AiTeaRanking', 'AiMissingTeaRanking']) {
  test(name + ' 模板和脚本可编译，图表复用概览请求', async () => {
    const filename = name + '.vue'
    const source = await readFile(new URL('../src/views/ai/' + filename, import.meta.url), 'utf8')
    const { descriptor, errors } = parse(source, { filename })
    assert.deepEqual(errors, [])
    assert.ok(compileScript(descriptor, { id: filename, inlineTemplate: true }).content)
    if (name !== 'AiOverview') assert.doesNotMatch(source, /getAiOverview\(|axios\.get\(|fetch\(/)
  })
}
