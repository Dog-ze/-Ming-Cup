import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { effectScope } from 'vue'
import { parse, compileScript } from 'vue/compiler-sfc'
import {
  buildFilters, dateTime, display, duration, emptyFilters, errorReason, intents,
  label, scopes, stages, statuses, tagType,
} from '../src/utils/ai-log.js'
import { useAiLogs, useLatestRequest } from '../src/views/ai/useAiLogs.js'

const read = file => readFile(new URL('../src/' + file, import.meta.url), 'utf8')
const response = (id, total = 55) => ({ total, list: [{ id }] })

function setup(t, factory) {
  const scope = effectScope()
  t.after(() => scope.stop())
  return scope.run(factory)
}

test('菜单位于用户数据与操作日志之间，路由需要管理员登录', async () => {
  const layout = await read('layouts/AdminLayout.vue')
  assert.match(layout, /index="\/user-data"[\s\S]*index="\/ai-management"[\s\S]*index="\/operation-logs"/)
  const router = await read('router/index.js')
  assert.match(router, /path: '\/ai-management'[^}]+AiManagementView\.vue[^}]+requiresAuth: true/)
})

test('通过统一请求工具查询列表和详情，路径不重复包含 api', async () => {
  const source = await read('api/admin-ai.js')
  assert.match(source, /from '@\/utils\/request'/)
  assert.match(source, /request.get\('\/admin\/ai\/logs'/)
  assert.match(source, /request.get\('\/admin\/ai\/logs\/'/)
  assert.doesNotMatch(source, /request\.(post|put|delete|patch)\(/)
})

for (const file of ['AiManagementView.vue', 'AiQuestionList.vue', 'AiLogDetail.vue']) {
  test(file + ' 模板与脚本可编译', async () => {
    const source = await read('views/ai/' + file)
    const { descriptor, errors } = parse(source, { filename: file })
    assert.deepEqual(errors, [])
    assert.ok(compileScript(descriptor, { id: file, inlineTemplate: true }).content)
  })
}

test('相关性、意图和状态中文标签涵盖后端枚举', () => {
  assert.equal(Object.keys(scopes).length, 3)
  assert.equal(Object.keys(intents).length, 5)
  assert.equal(Object.keys(statuses).length, 7)
  assert.equal(label(intents, 'BREW_GUIDE'), '冲泡方法')
  assert.equal(label(scopes, 'UNCLEAR'), '问题不明确')
  assert.equal(label(statuses, 'TEA_NOT_FOUND'), '茶库未命中')
  assert.equal(label(stages, 'CLASSIFY'), 'AI 问题分类')
  assert.equal(tagType('REFUND_FAILED'), 'danger')
  assert.equal(tagType('FAILED'), 'danger')
  assert.equal(tagType('SUCCESS'), 'success')
})

test('空值、零值和未知枚举分开显示', () => {
  assert.equal(display(0), '0')
  assert.equal(display(' '), '—')
  assert.equal(label(intents, null), '—')
  assert.equal(label(statuses, 'NEW_STATUS'), 'NEW_STATUS')
  assert.equal(label(scopes, 'constructor'), 'constructor')
})

test('保留上海时间及毫秒精度', () => {
  assert.equal(dateTime('2026-12-14T00:00:01.500'), '2026-12-14 00:00:01')
  assert.equal(duration(2350), '2.35 秒')
  assert.equal(duration(2350, true), '2350 毫秒')
  assert.equal(duration(0), '0.00 秒')
  assert.equal(duration(1), '< 0.01 秒')
  for (const ms of [null, undefined, -1, NaN]) assert.equal(duration(ms), '—')
})

test('展示已知与未知异常原因', () => {
  assert.equal(errorReason('UPSTREAM_HTTP_503'), '上游服务不可用')
  assert.equal(errorReason('CONNECT_TIMEOUT'), 'AI 连接超时')
  assert.match(errorReason('OUTPUT_TOKEN_LIMIT'), /Token 上限/)
  assert.equal(errorReason('INVALID_RECOMMENDATION'), 'AI 推荐格式错误或茶叶超出候选范围')
  assert.match(errorReason('BIZ_400'), /400/)
  assert.match(errorReason('UPSTREAM_HTTP_501'), /501/)
  assert.match(errorReason('OTHER'), /OTHER/)
})

test('清空日期和筛选项后只提交有效字段', () => {
  assert.deepEqual(buildFilters(emptyFilters()), {})
  assert.deepEqual(buildFilters({ teaName: ' 龙井 ', scope: undefined, dateRange: null }), { teaName: '龙井' })
})

test('组合筛选保留长 ID 并分拆日期', () => {
  const fields = {
    userId: '9223372036854775807', requestId: 'chat-123', scope: 'IN_SCOPE',
    intent: 'BREW_GUIDE', status: 'SUCCESS', teaName: '铁观音',
  }
  assert.deepEqual(buildFilters({ ...fields, dateRange: ['2026-12-01', '2026-12-14'] }),
    { ...fields, startDate: '2026-12-01', endDate: '2026-12-14' })
})

for (const [name, fields] of [
  ['零用户 ID', { userId: '0' }], ['超长 ID', { userId: '9223372036854775808' }],
  ['非法请求号', { requestId: 'bad id' }], ['超长茶名', { teaName: '茶'.repeat(101) }],
  ['不完整日期', { dateRange: ['2026-12-10'] }], ['反向日期', { dateRange: ['2026-12-10', '2026-12-01'] }],
]) {
  test('拒绝' + name, () => assert.throws(() => buildFilters(fields)))
}

test('默认分页、已提交条件、修改每页数量、重置', async t => {
  const calls = []
  const state = setup(t, () => useAiLogs(async p => { calls.push(p); return response(1) }))
  await state.refresh()
  assert.deepEqual(calls[0], { page: 1, pageSize: 10 })
  state.form.teaName = '铁观音'
  await state.search()
  state.form.teaName = '西湖龙井'
  await state.changePage(3)
  await state.refresh()
  assert.deepEqual(calls.at(-1), { page: 3, pageSize: 10, teaName: '铁观音' })
  await state.changeSize(20)
  assert.deepEqual(calls.at(-1), { page: 1, pageSize: 20, teaName: '铁观音' })
  await state.reset()
  assert.deepEqual(calls.at(-1), { page: 1, pageSize: 20 })
  assert.deepEqual(state.form, emptyFilters())
})

test('数据减少后退回最后一个有效页', async t => {
  const state = setup(t, () => useAiLogs(async p => response(p.page, 11)))
  await state.changePage(4)
  assert.equal(state.page.value, 2)
  assert.equal(state.data.value.list[0].id, 2)
})

test('快速切换时过期响应不能覆盖新记录', async t => {
  let resolveOld
  let oldSignal
  const state = setup(t, () => useLatestRequest((id, signal) => {
    if (id === 2) return { id }
    oldSignal = signal
    return new Promise(resolve => { resolveOld = resolve })
  }))
  const old = state.load(1)
  await state.load(2)
  assert.equal(oldSignal.aborted, true)
  resolveOld({ id: 1 })
  await old
  assert.equal(state.data.value.id, 2)
  assert.equal(state.loading.value, false)
})

test('关闭详情后不展示迟到的错误', async t => {
  let rejectOld
  const state = setup(t, () => useLatestRequest(() => new Promise((_, reject) => { rejectOld = reject })))
  const old = state.load(1)
  state.clear()
  rejectOld(new Error('过期错误'))
  await old
  assert.equal(state.error.value, '')
  assert.equal(state.data.value, null)
  assert.equal(state.loading.value, false)
})

test('失败重试后区分无数据与错误', async t => {
  let count = 0
  const state = setup(t, () => useAiLogs(async () => {
    if (!count++) throw new Error('查询失败')
    return { list: [], total: 0 }
  }))
  await state.refresh()
  assert.equal(state.error.value, '查询失败')
  await state.refresh()
  assert.equal(state.error.value, '')
  assert.deepEqual(state.data.value.list, [])
})

test('非法列表响应不能被当成空列表', async t => {
  const state = setup(t, () => useAiLogs(async () => ({ list: null, total: 0 })))
  await state.refresh()
  assert.match(state.error.value, /格式异常/)
})
