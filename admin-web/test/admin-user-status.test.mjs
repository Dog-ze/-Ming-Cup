import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import { parse } from 'vue/compiler-sfc'
import { reactive, ref } from 'vue'
import axios from 'axios'
import { updateUserStatus } from '../src/api/admin-users.js'
import { adminSessionStorage } from '../src/stores/admin-session-storage.js'
import { adminViewSessionKey, useAdminStore } from '../src/stores/admin.js'
import { pinia } from '../src/stores/index.js'
import request, { isCanceledAdminRequest } from '../src/utils/request.js'

const read = file => readFile(new URL('../src/' + file, import.meta.url), 'utf8')
const source = await read('views/users/UserListView.vue')
const script = parse(source).descriptor.scriptSetup.content.replace(/^import .*$/gm, '')

// 在 Node 中执行页面实际的 setup 逻辑，注入可控的请求及弹框，避免访问真实后台。
function setup(overrides = {}) {
  const messages = []
  const ctx = {
    ref, reactive, isCanceledAdminRequest, adminViewSessionKey, inject: () => null, onMounted() {},
    getUsers: async () => ({ list: [], total: 0 }),
    ElMessageBox: { confirm: async () => {} },
    ElMessage: {
      success: msg => messages.push(['success', msg]),
      warning: msg => messages.push(['warning', msg]),
      error: msg => messages.push(['error', msg]),
    },
    ...overrides,
  }
  const view = runInNewContext(script + '\n;({ table, page, detail, showDetail, pendingStatus, changeStatus, loadUsers, consumptionRecords, consumptionTotal, consumptionLoading, showConsumptions, grantPoints })', ctx)
  view.table.value = [{ id: 8, username: 'A', status: 1, city: '广州' }]
  return { ...view, messages, row: view.table.value[0] }
}

test('业务错误码由请求拦截器传递到页面', async (t) => {
  t.mock.method(adminSessionStorage, 'transact', async () => ({
    session: { token: '', profile: null, sessionVersion: 0 },
  }))

  const adapter = async (config) => ({ config, data: { code: 409, msg: '请刷新' } })
  await assert.rejects(request.get('/admin/users', { adapter }), { businessCode: 409, message: '请刷新' })
})

test('已更换会话的失败请求不显示用户管理错误', async () => {
  const view = setup({
    updateUserStatus: async () => { throw new axios.CanceledError('管理员会话已变化') },
  })
  await view.changeStatus(view.row)
  assert.deepEqual(view.messages, [])
  assert.equal(view.pendingStatus.size, 0)
})

test('A 页面待确认的停用操作在切换到 B 后不能发送', async (t) => {
  const a = { token: 'A', sessionVersion: 1 }
  const b = { token: 'B', sessionVersion: 2 }
  const store = useAdminStore(pinia)
  store.$patch(a)
  t.mock.method(adminSessionStorage, 'transact', async () => ({ session: { ...b, profile: null } }))
  const previousAdapter = request.defaults.adapter
  const adapter = t.mock.fn()
  request.defaults.adapter = adapter
  t.after(() => { request.defaults.adapter = previousAdapter })

  let confirm
  const view = setup({
    inject: () => a,
    updateUserStatus,
    ElMessageBox: { confirm: () => new Promise((resolve) => { confirm = resolve }) },
  })
  const pending = view.changeStatus(view.row)
  confirm()
  await pending
  assert.equal(adapter.mock.callCount(), 0)
  assert.equal(store.token, 'B')
  assert.deepEqual(view.messages, [])
})

test('同一用户只提交一次，并更新详情及筛选后的分页', async () => {
  let submissions = 0
  const latest = { id: 8, username: 'A', status: 0, city: '深圳' }
  const view = setup({
    updateUserStatus: async (id, status) => {
      submissions++
      assert.equal(id, 8)
      assert.equal(status, 0)
      return latest
    },
    getUsers: async () => ({ list: [], total: 0 }),
  })
  view.page.value = 2
  view.detail.value = { ...view.row }
  await Promise.all([view.changeStatus(view.row), view.changeStatus(view.row)])
  assert.equal(submissions, 1)
  assert.equal(view.row.city, '深圳')
  assert.equal(view.detail.value.status, 0)
  assert.equal(view.page.value, 1)
  assert.equal(view.table.value.length, 0)
  assert.deepEqual(view.messages, [['success', '用户已停用']])
  assert.equal(view.pendingStatus.size, 0)
})

test('冲突只提示刷新，其他失败只显示错误', async () => {
  for (const code of [409, 404, 500]) {
    const view = setup({ updateUserStatus: async () => {
      throw Object.assign(new Error('修改失败'), { businessCode: code })
    } })
    await view.changeStatus(view.row)
    assert.equal(view.row.status, 1)
    assert.equal(view.pendingStatus.size, 0)
    assert.equal(view.messages.length, 1)
    assert.equal(view.messages[0][0], code === 409 ? 'warning' : 'error')
    if (code === 409) assert.match(view.messages[0][1], /刷新/)
  }
})

test('取消操作不发送请求，不显示提示', async () => {
  let called = false
  const view = setup({
    ElMessageBox: { confirm: () => Promise.reject('cancel') },
    updateUserStatus: async () => { called = true },
  })
  await view.changeStatus(view.row)
  assert.equal(called, false)
  assert.equal(view.pendingStatus.size, 0)
  assert.deepEqual(view.messages, [])
})

test('旧列表响应晚到不能覆盖修改后的新资料', async () => {
  let resolveOld
  let queries = 0
  const latest = { id: 8, status: 0, city: '深圳' }
  const view = setup({
    getUsers: () => ++queries === 1 ? new Promise(resolve => { resolveOld = resolve }) :
      Promise.resolve({ list: [latest], total: 1 }),
    updateUserStatus: async () => latest,
  })
  const waiting = view.loadUsers()
  await view.changeStatus(view.row)
  resolveOld({ list: [{ id: 8, status: 1, city: '广州' }], total: 1 })
  await waiting
  assert.equal(view.table.value[0].status, 0)
  assert.equal(view.table.value[0].city, '深圳')
})

test('响应状态不符合目标时不报成功', async () => {
  const view = setup({ updateUserStatus: async () => ({ id: 8, status: 1 }) })
  await view.changeStatus(view.row)
  assert.equal(view.row.status, 1)
  assert.equal(view.messages[0][0], 'warning')
})

test('状态修改后晚到的详情保留专有字段且不覆盖最新状态和城市', async () => {
  let resolveOld
  const view = setup({
    getUserDetail: () => new Promise(resolve => { resolveOld = resolve }),
    updateUserStatus: async () => ({ id: 8, status: 0, city: '深圳' }),
  })
  const waiting = view.showDetail(8)
  await view.changeStatus(view.row)
  resolveOld({ id: 8, status: 1, city: '广州', recordCount: 3 })
  await waiting
  assert.equal(view.detail.value.status, 0)
  assert.equal(view.detail.value.city, '深圳')
  assert.equal(view.detail.value.recordCount, 3)
})

test('切换消费明细用户立即清空旧数据，忽略晚到的旧响应', async () => {
  let resolveOld
  let rejectCurrent
  let requests = 0
  const view = setup({
    getUserPointConsumptions: id => {
      if (id === 9) return new Promise((resolve, reject) => { rejectCurrent = reject })
      if (++requests === 1) return Promise.resolve({ records: [{ id: 81 }], total: 1 })
      return new Promise(resolve => { resolveOld = resolve })
    },
  })
  await view.showConsumptions(view.row)
  assert.equal(view.consumptionRecords.value[0].id, 81)

  const oldRequest = view.showConsumptions(view.row)
  const currentRequest = view.showConsumptions({ id: 9, username: 'B' })
  assert.equal(view.consumptionRecords.value.length, 0)
  assert.equal(view.consumptionTotal.value, 0)

  resolveOld({ records: [{ id: 82 }], total: 1 })
  await oldRequest
  assert.equal(view.consumptionRecords.value.length, 0)
  assert.equal(view.consumptionTotal.value, 0)
  assert.equal(view.consumptionLoading.value, true)

  rejectCurrent(new Error('消费明细加载失败'))
  await currentRequest
  assert.equal(view.consumptionRecords.value.length, 0)
  assert.equal(view.consumptionTotal.value, 0)
  assert.equal(view.consumptionLoading.value, false)
  assert.deepEqual(view.messages, [['error', '消费明细加载失败']])
})

test('发放积分接受 10000 并保持范围校验', async () => {
  const view = setup({
    ElMessageBox: { prompt: async (_message, title, options) => {
      if (title === '发放原因') return { value: '活动奖励' }
      for (const amount of ['1', '9999', '10000']) assert.equal(options.inputPattern.test(amount), true)
      for (const amount of ['0', '10001', '1.5']) assert.equal(options.inputPattern.test(amount), false)
      return { value: '10000' }
    } },
    grantUserPoints: async (id, { amount, reason }) => {
      assert.equal(id, 8)
      assert.equal(amount, 10000)
      assert.equal(reason, '活动奖励')
      return 10000
    },
  })
  await view.grantPoints(view.row)
  assert.equal(view.row.pointsBalance, 10000)
  assert.deepEqual(view.messages, [['success', '积分已发放']])
})
