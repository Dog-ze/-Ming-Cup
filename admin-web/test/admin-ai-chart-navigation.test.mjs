import test from 'node:test'
import assert from 'node:assert/strict'
import { effectScope } from 'vue'
import { buildErrorFilters, buildFilters, intents } from '../src/utils/ai-log.js'
import { prepareCharts, createTrendOption, createIntentOption, createTeaRankingOption } from '../src/utils/ai-chart.js'
import {
  buildTrendNavigation, buildIntentNavigation, buildTeaNavigation, buildMissingTeaNavigation, navigationToForm,
} from '../src/utils/ai-navigation.js'
import { useAiLogs } from '../src/views/ai/useAiLogs.js'

const startDate = '2026-12-14'
const endDate = '2026-12-15'
const range = { startDate, endDate }
const teaName = '西湖龙井狮峰明前特级'
const overview = prepareCharts({
  ...range, totalCount: 10, failureCount: 2,
  trend: [
    { date: startDate, totalCount: 0, failureCount: 0 },
    { date: endDate, totalCount: 10, failureCount: 2 },
  ],
  intentDistribution: Object.keys(intents).map(intent => ({ intent, count: 1 })),
  teaRanking: [{ teaName, count: 5 }, { teaName: '龙井', count: 1 }],
  missingTeaRanking: [{ teaName, count: 2 }],
})

for (const type of ['total', 'failure']) {
  test(type + ' 趋势只查询当天，异常排除超时待核对', () => {
    const nav = buildTrendNavigation(overview, endDate, type)
    const failed = type === 'failure'
    assert.equal(nav.target, failed ? 'errors' : 'logs')
    const serialize = failed ? buildErrorFilters : buildFilters
    assert.deepEqual(serialize(navigationToForm(nav)), {
      startDate: endDate, endDate, ...(failed ? { failedOnly: true } : {}),
    })
  })
  test(type + ' 不接受零值、无效日期、越界和缺失的数据点', () => {
    for (const date of [startDate, '2026-02-30', '2026-12-16', null]) {
      assert.throws(() => buildTrendNavigation(overview, date, type))
    }
    assert.throws(() => buildTrendNavigation({ ...overview, trend: [] }, endDate, type))
  })
}

for (const intent of Object.keys(intents)) {
  test(intent + ' 保留服务范围、分类与原统计周期', () => {
    const nav = buildIntentNavigation(overview, intent)
    assert.equal(nav.target, 'logs')
    assert.deepEqual(buildFilters(navigationToForm(nav)), { ...range, scope: 'IN_SCOPE', intent })
  })
}

test('未知系列、未知分类及已消失的分类不会打开全部记录', () => {
  assert.throws(() => buildTrendNavigation(overview, endDate, 'success'))
  for (const key of ['constructor', 'OTHER', null]) assert.throws(() => buildIntentNavigation(overview, key))
  assert.throws(() => buildIntentNavigation({ ...overview, intentDistribution: [] }, 'GENERAL'))
})

for (const [build, filter] of [[buildTeaNavigation, { scope: 'IN_SCOPE' }], [buildMissingTeaNavigation, { status: 'TEA_NOT_FOUND' }]]) {
  test(build.name + ' 使用完整茶名精确查询，追加条件和翻页保留来源', async t => {
    const nav = build(overview, ' ' + teaName + ' ')
    assert.equal(nav.target, 'logs')
    const scope = effectScope()
    t.after(() => scope.stop())
    const calls = []
    const list = scope.run(() => useAiLogs(async params => {
      calls.push(params)
      return { total: 12, list: [] }
    }, { initialFilters: navigationToForm(nav) }))
    await list.refresh()
    list.form.userId = '123'
    await list.search()
    await list.changePage(2)
    const first = { ...range, ...filter, teaName, exactTeaName: true, page: 1, pageSize: 10 }
    assert.deepEqual(calls, [first, { ...first, userId: '123' }, { ...first, userId: '123', page: 2 }])
  })
}

test('禁止跨榜误跳和非法茶名，普通查询仍为模糊匹配', () => {
  assert.throws(() => buildMissingTeaNavigation(overview, '龙井'))
  for (const name of ['', null, '不存在', '茶'.repeat(101)]) {
    assert.throws(() => buildTeaNavigation(overview, name))
  }
  assert.deepEqual(buildFilters({ teaName: '龙井' }), { teaName: '龙井' })
})

test('90 天保留所有数据点及系列标识，截断的坐标标签不影响原始茶名', () => {
  const trend = createTrendOption(Array(90).fill(overview.trend[1]))
  assert.deepEqual(trend.series.map(i => i.id), ['total', 'failure'])
  assert.ok(trend.series.every(i => i.showSymbol && i.showAllSymbol))
  assert.equal(createIntentOption(overview.intentDistribution).series[0].id, 'intent')
  const option = createTeaRankingOption(overview.teaRanking)
  assert.equal(option.series[0].id, 'tea-ranking')
  assert.notEqual(option.yAxis.axisLabel.formatter(teaName), teaName)
  assert.equal(option.series[0].data[0].teaName, teaName)
})
