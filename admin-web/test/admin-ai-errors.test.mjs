import test from 'node:test'
import assert from 'node:assert/strict'
import { effectScope } from 'vue'
import { buildErrorFilters, buildSummaryParams, checkErrorSummary, emptyErrorFilters } from '../src/utils/ai-log.js'
import { useAiLogs } from '../src/views/ai/useAiLogs.js'

test('默认显示全部异常', () => assert.deepEqual(buildErrorFilters(emptyErrorFilters()), {}))

test('按用户、请求、异常阶段、错误码和日期筛选，保留请求大小写', () => {
  const params = buildErrorFilters({ userId: '9223372036854775807', requestId: ' Ab-C ', errorType: 'failed',
    errorStage: 'answer', errorCode: ' read_timeout ', dateRange: ['2026-12-13', '2026-12-14'] })
  assert.deepEqual(params, { userId: '9223372036854775807', requestId: 'Ab-C', errorType: 'FAILED',
    errorStage: 'ANSWER', errorCode: 'READ_TIMEOUT', startDate: '2026-12-13', endDate: '2026-12-14' })
  const { errorType, ...common } = params
  assert.deepEqual(buildSummaryParams({ ...params, page: 1, pageSize: 10 }), common)
})

for (const [key, value] of Object.entries({ userId: '0', errorType: 'PROCESSING', errorStage: 'unknown',
  requestId: '%', errorCode: 'X'.repeat(65), dateRange: ['2026-12-14','2026-12-13'] })) {
  test('拦截异常筛选值 ' + key, () => assert.throws(() => buildErrorFilters({ [key]: value })))
}

const counts = { totalCount: 6, failedCount: 1, refundFailedCount: 2, timeoutPendingCount: 3 }
test('三类统计合计等于全部异常', () => assert.deepEqual(checkErrorSummary(counts), counts))
for (const totalCount of [null, '6', -1, 7]) {
  test('无效统计值 ' + JSON.stringify(totalCount), () => {
    assert.throws(() => checkErrorSummary({ ...counts, totalCount }))
  })
}

test('切换卡片回到首页，保留已提交的条件，重置后清空', async t => {
  const scope = effectScope()
  t.after(() => scope.stop())
  let last
  const state = scope.run(() => useAiLogs(async params => {
    last = params
    return { total: 35, list: [] }
  }, { createFilters: emptyErrorFilters, serializeFilters: buildErrorFilters }))
  state.form.userId = '12'
  await state.search()
  await state.changePage(2)
  state.form.userId = '34'
  await state.patchApplied({ errorType: 'TIMEOUT_PENDING' })
  assert.deepEqual(last, { userId: '12', errorType: 'TIMEOUT_PENDING', page: 1, pageSize: 10 })
  await state.patchApplied({ errorType: '' })
  assert.deepEqual(last, { userId: '12', page: 1, pageSize: 10 })
  await state.reset()
  assert.deepEqual(last, { page: 1, pageSize: 10 })
})
