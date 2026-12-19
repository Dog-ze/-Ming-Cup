import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { effectScope } from 'vue'
import { parse, compileScript } from 'vue/compiler-sfc'
import {
  DEFAULT_OVERVIEW_DAYS, buildOverviewParams, validateDateRange, checkOverviewData,
  formatCount, formatSuccessRate, formatAverageDuration, formatOverviewDate,
} from '../src/utils/ai-overview.js'
import { useLatestRequest } from '../src/views/ai/useAiLogs.js'

const day = '2026-12-14'
const sample = {
  startDate: day, endDate: day, totalCount: 8, finishedCount: 7, normalCount: 5,
  failureCount: 2, processingCount: 1, successRate: 71.43, averageDurationMs: 400, retryTotal: 3,
  trend: [{ date: day, totalCount: 8, failureCount: 2 }],
  intentDistribution: [], teaRanking: [], missingTeaRanking: [],
}

test('概览组件的脚本和模板可编译', async () => {
  const filename = 'AiOverview.vue'
  const source = await readFile(new URL('../src/views/ai/' + filename, import.meta.url), 'utf8')
  const { descriptor, errors } = parse(source, { filename })
  assert.deepEqual(errors, [])
  assert.ok(compileScript(descriptor, { id: filename, inlineTemplate: true }).content)
})

test('默认近7天，快捷查询忽略未提交的日期', () => {
  assert.equal(DEFAULT_OVERVIEW_DAYS, 7)
  for (const days of [1, 7, 30]) assert.deepEqual(buildOverviewParams(days, [day, day]), { days })
})

for (const days of [-1, 0, 2, 8, 31, 100, '7']) {
  test('拒绝非法天数 ' + JSON.stringify(days), () =>
    assert.throws(() => buildOverviewParams(days), /查询天数/))
}

test('自定义查询只携带起止日期，可选同一天、闰日和恰好90天', () => {
  for (const [startDate, endDate] of [[day, day], ['2028-02-29', '2028-03-01'], ['2026-01-01', '2026-03-31']]) {
    assert.deepEqual(buildOverviewParams('custom', [startDate, endDate]), { startDate, endDate })
  }
})

for (const [range, message] of [
  [null, /完整/], [[], /完整/], [[day], /完整/], [[day, '2026-12-01'], /开始日期/],
  [['2026-01-01', '2026-04-01'], /90天/], [['2026-02-29', day], /不存在/],
  [['2026/12/01', day], /格式/], [['0999-12-31', day], /允许范围/],
]) {
  test('拦截错误日期 ' + JSON.stringify(range), () => assert.throws(() => validateDateRange(range), message))
}

test('卡片格式化，百分数不重复乘100，毫秒转换为秒', () => {
  assert.equal(formatCount(1286), '1,286')
  assert.equal(formatCount(0), '0')
  assert.equal(formatCount(-1), '—')
  assert.equal(formatSuccessRate(71.43), '71.43%')
  assert.equal(formatSuccessRate(98.2), '98.20%')
  assert.equal(formatSuccessRate(100), '100.00%')
  assert.equal(formatSuccessRate(0), '0.00%')
  assert.equal(formatSuccessRate(null), '—')
  assert.equal(formatAverageDuration(2350), '2.35 秒')
  assert.equal(formatAverageDuration(400), '0.40 秒')
  assert.equal(formatAverageDuration(0), '0.00 秒')
  assert.equal(formatAverageDuration(5), '< 0.01 秒')
  assert.equal(formatAverageDuration(null), '—')
})

test('按接口实际返回日期展示统计周期', () => {
  assert.equal(formatOverviewDate(sample), day)
  assert.equal(formatOverviewDate({ ...sample, startDate: '2026-12-01' }), '2026-12-01 至 ' + day)
})

test('兼容4.1统计样例、全部失败及缺少耗时的情况', () => {
  assert.equal(checkOverviewData(sample), sample)
  const failed = { ...sample, normalCount: 0, failureCount: 7, averageDurationMs: null, successRate: 0 }
  assert.equal(checkOverviewData(failed).successRate, 0)
})

for (const totalCount of [0, 5]) {
  test('无已结束请求，总数 ' + totalCount, () => {
    const data = { ...sample, totalCount, processingCount: totalCount, normalCount: 0, failureCount: 0,
      finishedCount: 0, retryTotal: 0, successRate: null, averageDurationMs: null,
      trend: [{ date: day, totalCount, failureCount: 0 }] }
    assert.equal(checkOverviewData(data), data)
    assert.throws(() => checkOverviewData({ ...data, successRate: 0 }), /成功率/)
    assert.throws(() => checkOverviewData({ ...data, averageDurationMs: 0 }), /响应时间/)
  })
}

test('拒绝空响应', () => assert.throws(() => checkOverviewData(null), /格式异常/))

for (const [key, value] of Object.entries({
  totalCount: 9, normalCount: 4, failureCount: 6, processingCount: 5, retryTotal: -1,
  successRate: 101, averageDurationMs: -100, trend: null, intentDistribution: {}, teaRanking: 0,
  missingTeaRanking: undefined,
})) {
  test('拒绝异常字段 ' + key, () => assert.throws(() => checkOverviewData({ ...sample, [key]: value })))
}

function overviewState(t, fetchData) {
  const scope = effectScope()
  t.after(() => scope.stop())
  return scope.run(() => useLatestRequest(async (params, signal) =>
    checkOverviewData(await fetchData(params, signal))))
}

test('快速切换日期时迟到响应不会覆盖新卡片', async t => {
  let resolveOld, oldSignal
  const state = overviewState(t, (params, signal) => {
    if (params.days === 1) return sample
    oldSignal = signal
    return new Promise(resolve => { resolveOld = resolve })
  })
  const first = state.load({ days: 7 })
  await state.load({ days: 1 })
  assert.equal(oldSignal.aborted, true)
  resolveOld({ ...sample, startDate: '2026-12-08' })
  await first
  assert.equal(state.data.value.startDate, day)
  assert.equal(state.loading.value, false)
})

test('请求失败可重新加载', async t => {
  let attempts = 0
  const state = overviewState(t, () => {
    if (!attempts++) throw new Error('加载失败')
    return sample
  })
  await state.load({ days: 1 })
  assert.equal(state.error.value, '加载失败')
  assert.equal(state.data.value, null)
  await state.load({ days: 1 })
  assert.equal(state.error.value, '')
  assert.equal(state.data.value.totalCount, 8)
})
