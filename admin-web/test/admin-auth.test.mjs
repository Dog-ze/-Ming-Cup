import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test, { beforeEach } from 'node:test'
import { createPinia } from 'pinia'
import axios from 'axios'
import { ElMessage } from 'element-plus'
import { getCurrentAdmin, login, logout } from '../src/api/admin-auth.js'
import { createAdminSessionGuard } from '../src/router/admin-session-guard.js'
import { pinia } from '../src/stores/index.js'
import { adminViewSessionKey, useAdminStore } from '../src/stores/admin.js'
import { adminSessionStorage } from '../src/stores/admin-session-storage.js'
import request, { adminSessionExpiredEvent } from '../src/utils/request.js'

const originalAdapter = request.defaults.adapter
const store = useAdminStore
const current = () => store(pinia)
const profile = (username) => ({ id: username === 'A' ? 1 : 2, username, expiresAt: '2099-01-01T00:00:00' })
const adminRoute = (path = '/dashboard') => ({ path, fullPath: path, query: {}, meta: { requiresAuth: true } })
const success = (data) => ({ code: 0, data })

function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

function pendingRequest() {
  const pending = deferred()
  const sent = deferred()
  request.defaults.adapter = (config) => {
    sent.resolve(config)
    return pending.promise.then((data) => ({ config, data, status: 200, headers: {} }))
  }
  return { ...pending, sent: sent.promise }
}

async function setupComponent(file, bindings, handler) {
  const source = await readFile(new URL(`../src/${file}`, import.meta.url), 'utf8')
  const script = source.match(/<script setup>\s*([\s\S]*?)<\/script>/)[1]
    .replace(/^import .+$/gm, '')
  const build = new Function(...Object.keys(bindings), script + '\nreturn ' + handler)
  return build(...Object.values(bindings))
}

beforeEach(async (t) => {
  let persisted = { token: '', profile: null, sessionVersion: 0 }
  let tail = Promise.resolve()
  t.mock.method(adminSessionStorage, 'transact', (change) => {
    const work = tail.then(() => {
      const next = change?.(structuredClone(persisted))
      if (next) persisted = next
      return { session: structuredClone(persisted), applied: Boolean(next) }
    })
    tail = work.catch(() => {})
    return work
  })
  globalThis.window = new EventTarget()
  await current().restore()
  request.defaults.adapter = originalAdapter
})

async function logIn(tab, token, details) {
  await tab.setSession(token, details, await tab.captureSession())
}

test('M08-01 登录接口匿名发起并写入最小资料', async () => {
  const pending = pendingRequest()
  const snapshot = await current().captureSession()
  const response = login({ username: 'A', password: 'example' }, snapshot)
  const config = await pending.sent
  assert.equal(config.url, '/admin/auth/login')
  assert.equal(config.headers.has('Authorization'), false)

  pending.resolve(success({ ...profile('A'), token: 'A', password: 'discard' }))
  const result = await response
  assert.equal(await current().setSession(result.token, result, snapshot), true)
  assert.equal(current().token, 'A')
  assert.equal('password' in current().profile, false)
})

test('M08-02 刷新恢复持久会话并用 /me 校验', async () => {
  await logIn(current(), 'A', profile('A'))
  const tab = current()
  const pending = pendingRequest()
  const result = createAdminSessionGuard(tab)(adminRoute())
  const config = await pending.sent
  assert.equal(config.url, '/admin/auth/me')
  assert.equal(config.headers.get('Authorization'), 'Bearer A')
  pending.resolve(success({ ...profile('A'), displayName: '管理员 A' }))
  assert.equal(await result, true)
  assert.equal(tab.profile.displayName, '管理员 A')
  const reloaded = store(createPinia())
  await reloaded.restore()
  assert.equal(reloaded.profile.displayName, '管理员 A')
})

test('M08-03 同会话导航合并校验并保持版本', async () => {
  const tab = current()
  await logIn(tab, 'A', profile('A'))
  const snapshot = await tab.captureSession()
  const pending = deferred()
  let calls = 0
  const guard = createAdminSessionGuard(tab, () => { calls++; return pending.promise })
  const first = guard(adminRoute())
  const second = guard(adminRoute('/users'))
  pending.resolve(profile('A'))
  assert.deepEqual(await Promise.all([first, second]), [true, true])
  assert.equal(calls, 1)
  assert.deepEqual(await tab.captureSession(), snapshot)
})

test('M08-04 切换到 B 后，A 无权更新或清理会话', async () => {
  const tab = current()
  await logIn(tab, 'A', profile('A'))
  const a = await tab.captureSession()
  assert.equal(await tab.clearSession(a), true)
  await logIn(tab, 'B', profile('B'))
  assert.equal(await tab.updateProfile(profile('A'), a), false)
  assert.equal(await tab.clearSession(a), false)
  assert.equal(tab.profile.username, 'B')
})

test('M08-05 旧请求返回 HTTP 401 或普通错误均安静取消', async () => {
  for (const status of [401, 500]) {
    await logIn(current(), 'A', profile('A'))
    const pending = pendingRequest()
    const call = request.get('/admin/dashboard')
    const canceled = assert.rejects(call, axios.isCancel)
    const config = await pending.sent
    let redirects = 0
    window.addEventListener(adminSessionExpiredEvent, () => { redirects++ }, { once: true })
    await logIn(current(), 'B', profile('B'))
    pending.reject(new axios.AxiosError('old failure', undefined, config, null, { status }))
    await canceled
    assert.equal(current().token, 'B')
    assert.equal(redirects, 0)
  }
})

test('M08-06 延迟的 /me 成功响应被丢弃，旧校验结束也不会清理 B 的校验', async () => {
  await logIn(current(), 'A', profile('A'))
  const pending = pendingRequest()
  const call = getCurrentAdmin(await current().captureSession())
  const canceled = assert.rejects(call, axios.isCancel)
  await pending.sent

  const a = deferred()
  const b = deferred()
  let bCalls = 0
  const guard = createAdminSessionGuard(current(), ({ token }) => {
    if (token === 'A') return a.promise
    bCalls++
    return b.promise
  })
  const oldGuard = guard(adminRoute())
  await logIn(current(), 'B', profile('B'))
  const newGuard = guard(adminRoute('/users'))
  pending.resolve(success(profile('A')))
  a.resolve(profile('A'))
  await canceled
  assert.equal(await oldGuard, false)
  assert.equal(current().profile.username, 'B')

  const secondB = guard(adminRoute('/stores'))
  await new Promise(setImmediate)
  b.resolve(profile('B'))
  assert.deepEqual(await Promise.all([newGuard, secondB]), [true, true])
  assert.equal(bCalls, 1)
})

test('M08-07 退出请求只清理发起会话，当前会话可在断网时本地退出', async () => {
  const tab = current()
  const navigations = []
  const layout = () => setupComponent('layouts/AdminLayout.vue', {
    ref: (value) => ({ value }),
    ElMessage,
    useRouter: () => ({ replace: async (path) => { navigations.push(path) } }),
    useAdminStore: current,
    useRoute: () => ({ meta: { adminSession: current().sessionSnapshot() } }),
    adminViewSessionKey,
    provide: () => {},
    logoutRequest: logout,
  }, 'logout')
  await logIn(tab, 'A', profile('A'))
  const exitA = await layout()
  const pending = pendingRequest()
  const leaving = exitA()
  const config = await pending.sent
  assert.equal(config.url, '/admin/auth/logout')
  assert.equal(config.headers.get('Authorization'), 'Bearer A')
  await logIn(tab, 'B', profile('B'))
  pending.resolve(success(true))
  await leaving
  assert.equal(tab.token, 'B')
  assert.deepEqual(navigations, [])

  const exitB = await layout()
  const offline = pendingRequest()
  const leavingB = exitB()
  offline.reject(new axios.AxiosError('offline', 'ERR_NETWORK', await offline.sent))
  await leavingB
  assert.equal(tab.hasSession, false)
  assert.deepEqual(navigations, ['/login'])
})

test('M08-08 当前会话收到 HTTP 401 或业务 40101 时失效', async () => {
  let redirects = 0
  window.addEventListener(adminSessionExpiredEvent, () => { redirects++ })
  for (const http of [true, false]) {
    await logIn(current(), 'A', profile('A'))
    const pending = pendingRequest()
    const call = request.get('/admin/dashboard')
    const canceled = assert.rejects(call, axios.isCancel)
    const config = await pending.sent
    if (http) pending.reject(new axios.AxiosError('expired', undefined, config, null, { status: 401 }))
    else pending.resolve({ code: 40101, msg: '登录已失效，请重新登录' })
    await canceled
    assert.equal(current().hasSession, false)
  }
  assert.equal(redirects, 2)
})

test('M08-09 /me 返回 40103 时显示停用提示并跳转登录', async (t) => {
  const notice = t.mock.method(ElMessage, 'warning', () => {})
  await logIn(current(), 'A', profile('A'))
  const pending = pendingRequest()
  const guard = createAdminSessionGuard(current())
  const result = guard(adminRoute('/users'))
  await pending.sent
  pending.resolve({ code: 40103, msg: '管理员账号已停用' })
  assert.deepEqual(await result, { path: '/login', query: { redirect: '/users' } })
  assert.equal(current().hasSession, false)
  assert.deepEqual(notice.mock.calls.map(({ arguments: args }) => args), [['管理员账号已停用']])
})

test('M08-10 校验超时或 5xx 会保留会话，并可重新验证', async () => {
  await logIn(current(), 'A', profile('A'))
  const guard = createAdminSessionGuard(current())
  const before = await current().captureSession()
  for (const status of [undefined, 503]) {
    const pending = pendingRequest()
    const result = guard(adminRoute('/users'))
    const config = await pending.sent
    pending.reject(new axios.AxiosError('unavailable', 'ECONNABORTED', config, null,
      status ? { status } : undefined))
    assert.deepEqual(await result, { path: '/session-check', query: { redirect: '/users' }, replace: true })
    assert.deepEqual(await current().captureSession(), before)
  }

  const pending = pendingRequest()
  const next = guard(adminRoute('/users'))
  await pending.sent
  pending.resolve(success(profile('A')))
  assert.equal(await next, true)
})

test('M08-11 登录表单只提交一次，并正确处理 42902 和过期的登录响应', async (t) => {
  const messages = { error: t.mock.fn(), warning: t.mock.fn(), success: t.mock.fn() }
  const validation = deferred()
  const validationStarted = deferred()
  const { submit, loading, form, formRef } = await setupComponent('views/login/LoginView.vue', {
    ref: (value) => ({ value }),
    reactive: (value) => value,
    onScopeDispose: () => {},
    useRoute: () => ({ query: {} }),
    useRouter: () => ({ replace: async () => {} }),
    useAdminStore: current,
    ElMessage: messages,
    login,
    resolveAdminRedirect: () => '/dashboard',
    isCanceledAdminRequest: axios.isCancel,
  }, '{ submit, loading, form, formRef }')

  formRef.value = { validate: t.mock.fn(() => { validationStarted.resolve(); return validation.promise }) }
  form.username = 'A'
  form.password = 'example'
  const limited = pendingRequest()
  const first = submit()
  await submit()
  await validationStarted.promise
  assert.equal(formRef.value.validate.mock.callCount(), 1)
  assert.equal(loading.value, true)
  validation.resolve(true)
  await limited.sent
  limited.resolve({ code: 42902, msg: '登录失败次数过多，请 10 分钟后再试' })
  await first
  assert.equal(messages.warning.mock.calls[0].arguments[0], '登录失败次数过多，请 10 分钟后再试')
  assert.equal(form.password, '')
  assert.equal(loading.value, false)

  for (const response of [success({ ...profile('A'), token: 'A' }), { code: 40102, msg: '旧错误' }]) {
    await current().clearSession(await current().captureSession())
    form.password = 'new input'
    const pending = pendingRequest()
    const old = submit()
    await pending.sent
    await logIn(current(), 'B', profile('B'))
    pending.resolve(response)
    await old
    assert.equal(form.password, 'new input')
    assert.equal(loading.value, false)
    assert.equal(current().token, 'B')
  }
  assert.equal(messages.error.mock.callCount(), 0)
  assert.equal(messages.success.mock.callCount(), 0)
})

test('M08-12 B 的会话提交在前，A 的资料更新和退出不能写回旧会话', async () => {
  const first = current()
  await logIn(first, 'A', profile('A'))
  const second = store(createPinia())
  const a = await second.captureSession()
  const switched = first.setSession('B', profile('B'), a)
  const staleRefresh = second.updateProfile(profile('A'), a)
  const staleLogout = second.clearSession(a)
  assert.deepEqual(await Promise.all([switched, staleRefresh, staleLogout]), [true, false, false])
  assert.equal(await second.isCurrentSession(a), false)
  assert.equal(second.token, 'B')
  assert.equal(second.profile.username, 'B')

  const b = await second.captureSession()
  await second.updateProfile({ ...profile('B'), displayName: 'B新名字' }, b)
  assert.equal(await first.isCurrentSession(b), true)
  assert.equal(first.profile.displayName, 'B新名字')
})

test('M08-13 同账号用相同 Token 重登，旧响应仍被丢弃', async () => {
  await logIn(current(), 'A', profile('A'))
  const before = await current().captureSession()
  const pending = pendingRequest()
  const old = request.get('/admin/dashboard')
  const canceled = assert.rejects(old, axios.isCancel)
  await pending.sent

  await current().clearSession(before)
  await logIn(current(), 'A', profile('A'))
  assert.notEqual(current().sessionVersion, before.sessionVersion)
  pending.resolve(success('old data'))
  await canceled
  assert.equal(current().hasSession, true)
})
