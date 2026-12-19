import assert from 'node:assert/strict'
import test from 'node:test'
import { effectScope } from 'vue'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import { buildCardNavigation, canOpenCard, navigationToForm } from '../src/utils/ai-navigation.js'
import { buildErrorFilters, buildFilters, buildSummaryParams, emptyErrorFilters } from '../src/utils/ai-log.js'
import { formatOverviewDate } from '../src/utils/ai-overview.js'
import { useAiLogs } from '../src/views/ai/useAiLogs.js'

const range = { startDate: '2026-12-01', endDate: '2026-12-14' }
const overview = { ...range, totalCount: 100, normalCount: 90, failureCount: 5, averageDurationMs: 2350 }
const routes = [
  ['total', 'logs', {}],
  ['success', 'logs', { statusGroup: 'NORMAL' }],
  ['duration', 'logs', { statusGroup: 'FINISHED', hasDuration: true }],
  ['failure', 'errors', { failedOnly: true }],
]

function createList(t, key) {
  const scope = effectScope()
  t.after(() => scope.stop())
  const calls = []
  const navigation = buildCardNavigation(key, overview)
  const options = navigation.target === 'errors'
    ? { createFilters: emptyErrorFilters, serializeFilters: buildErrorFilters } : {}
  const state = scope.run(() => useAiLogs(async params => {
    calls.push(params)
    return { total: 70, list: [] }
  }, { ...options, initialFilters: navigationToForm(navigation) }))
  return { state, calls }
}

for (const [key, target, conditions] of routes) {
  test(key + ' 关联接口及来源日期正确', () => {
    const navigation = buildCardNavigation(key, overview)
    assert.equal(navigation.target, target)
    assert.deepEqual(navigation.filters, { ...conditions, ...range })
    assert.equal(formatOverviewDate(navigation.filters), '2026-12-01 至 2026-12-14')
    assert.equal(canOpenCard(key, overview), true)
  })

  test(key + ' 首次只查一次，翻页、刷新、二次查询和清除筛选', async t => {
    const { state, calls } = createList(t, key)
    const first = { ...range, ...conditions, page: 1, pageSize: 10 }
    await state.refresh()
    assert.deepEqual(calls, [first])
    state.form.userId = '1001'
    await state.changePage(2)
    assert.deepEqual(calls.at(-1), { ...first, page: 2 })
    await state.refresh()
    assert.deepEqual(calls.at(-1), { ...first, page: 2 })
    await state.search()
    assert.deepEqual(calls.at(-1), { ...first, userId: '1001' })
    await state.changeSize(20)
    assert.deepEqual(calls.at(-1), { ...first, userId: '1001', pageSize: 20 })
    await state.reset()
    assert.deepEqual(calls.at(-1), { page: 1, pageSize: 20 })
  })

  test(key + ' 无数据不可点击', () => {
    assert.equal(canOpenCard(key, null), false)
    assert.equal(canOpenCard(key, {
      totalCount: 0, normalCount: 0, failureCount: 0, averageDurationMs: null,
    }), false)
  })
}

test('零毫秒是有效耗时', () => {
  assert.equal(canOpenCard('duration', { averageDurationMs: 0 }), true)
})

test('未知来源和非法日期不能跳转', () => {
  for (const key of ['unknown', 'constructor', '__proto__']) {
    assert.throws(() => buildCardNavigation(key, overview), /不支持/)
  }
  assert.throws(() => buildCardNavigation('total', null), /尚未加载/)
  assert.throws(() => buildCardNavigation('total', { ...overview, endDate: '2026-11-30' }), /开始日期/)
})

test('单日跳转及非关联模式', () => {
  assert.deepEqual(navigationToForm(null), {})
  const nav = buildCardNavigation('total', { ...overview, startDate: range.endDate })
  assert.equal(formatOverviewDate(nav.filters), range.endDate)
  assert.deepEqual(navigationToForm(nav), { dateRange: [range.endDate, range.endDate] })
})

test('拒绝单状态与组合状态并用、未知状态组合', () => {
  assert.throws(() => buildFilters({ status: 'SUCCESS', statusGroup: 'NORMAL' }), /同时/)
  assert.throws(() => buildFilters({ statusGroup: 'BAD' }), /组合/)
})

test('普通茶名查询保持模糊匹配，精确查询需要茶名', () => {
  assert.deepEqual(buildFilters({ teaName: '龙井', exactTeaName: false }), { teaName: '龙井' })
  assert.deepEqual(buildFilters({ teaName: ' 龙井 ', exactTeaName: true }), { teaName: '龙井', exactTeaName: true })
  assert.throws(() => buildFilters({ exactTeaName: true }), /茶叶名称/)
})

test('已失败筛选不允许超时待核对，普通查询仍允许', () => {
  assert.throws(() => buildErrorFilters({ failedOnly: true, errorType: 'timeout_pending' }), /同时/)
  assert.deepEqual(buildErrorFilters({ errorType: 'TIMEOUT_PENDING' }), { errorType: 'TIMEOUT_PENDING' })
})

test('异常类别切换保留来源和二次筛选，统计忽略单个类别', async t => {
  const { state, calls } = createList(t, 'failure')
  state.form.errorStage = 'ANSWER'
  await state.search()
  await state.patchApplied({ errorType: 'FAILED' })
  const expected = { ...range, failedOnly: true, errorStage: 'ANSWER' }
  assert.deepEqual(calls.at(-1), { ...expected, errorType: 'FAILED', page: 1, pageSize: 10 })
  assert.deepEqual(buildSummaryParams(calls.at(-1)), expected)
  await state.patchApplied({ errorType: '' })
  assert.deepEqual(state.appliedFilters.value, expected)
})

for (const name of ['AiManagementView', 'AiOverview', 'AiQuestionList', 'AiErrorList']) {
  test(name + ' 联动模板和脚本编译', async () => {
    const filename = name + '.vue'
    const source = await readFile(new URL('../src/views/ai/' + filename, import.meta.url), 'utf8')
    const { descriptor, errors } = parse(source, { filename })
    assert.deepEqual(errors, [])
    assert.ok(compileScript(descriptor, { id: filename, inlineTemplate: true }).content)
  })
}
