import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { computed, reactive, ref, watch } from 'vue'

const read = file => readFile(new URL('../src/' + file, import.meta.url), 'utf8')
const moduleUrl = source => 'data:text/javascript;base64,' + Buffer.from(source).toString('base64')

// 与现有 auth-session.test.mjs 一样替换 Vite 路径，加载真实请求和会话代码。
const authSource = (await read('utils/auth-session.js'))
  .replace("'vue'", JSON.stringify(import.meta.resolve('vue')))
  .replace("'./operation-id.mjs'", JSON.stringify(new URL('../src/utils/operation-id.mjs', import.meta.url).href))
  .replace("'./brew-record-draft.mjs'", JSON.stringify(new URL('../src/utils/brew-record-draft.mjs', import.meta.url).href))
const authUrl = moduleUrl(authSource)
const apiErrorUrl = moduleUrl(await read('utils/api-error.js'))
const recordSessionUrl = moduleUrl(await read('utils/record-session.js'))
const aiChatSessionUrl = moduleUrl(await read('utils/ai-chat-session.js'))
const requestSource = (await read('utils/request.js'))
  .replace("'@/config/env.js'", JSON.stringify(moduleUrl("export const BASE_URL = 'https://example.test'")))
  .replace("'@/utils/api-error.js'", JSON.stringify(apiErrorUrl))
  .replace("'@/utils/auth-session.js'", JSON.stringify(authUrl))
  .replace("'@/utils/record-session.js'", JSON.stringify(recordSessionUrl))
  .replace("'@/utils/ai-chat-session.js'", JSON.stringify(aiChatSessionUrl))
const { request } = await import(moduleUrl(requestSource))
const auth = await import(authUrl)
const { readRecordSession, writeRecordSession } = await import(recordSessionUrl)
const { readAiChatSession, writeAiChatSession } = await import(aiChatSessionUrl)
const { isAuthExpiredError } = await import(apiErrorUrl)
const call = () => request({ url: '/api/recommend' })
const success = (data, statusCode = 200) => ({ statusCode, data })

const draftKeys = ['record_draft_session_v1', 'brew_record_draft_v1']
let calls, removed, toasts, storage
test.beforeEach(() => {
  calls = []
  removed = []
  toasts = []
  storage = new Map([['user', 'A'], ['record_list_cache', 'A'], ['ai_chat_session', 'A']])
  globalThis.uni = {
    request(options) { calls.push(options) },
    showToast({ title }) { toasts.push(title) },
    getStorageSync(key) { return storage.get(key) },
    setStorageSync(key, value) { storage.set(key, value) },
    removeStorageSync(key) { removed.push(key); storage.delete(key) }
  }
  auth.setAuthToken('token-a')
  removed.length = 0
})
test.afterEach(() => { delete globalThis.uni })

// 从独立回调触发响应。任何悬空请求都会触发测试失败。
async function respond(response) {
  const promise = call()
  const current = calls.at(-1)
  queueMicrotask(() => current.success(response))
  return promise
}

async function within(promise) {
  let timer
  try {
    return await Promise.race([promise, new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('100ms 内请求未结束')), 100)
    })])
  } finally {
    clearTimeout(timer)
  }
}

for (const [name, response] of [
  ['null', success(null)], ['undefined', success(undefined)], ['空字符串', success('')],
  ['全空白', success('  ')], ['回调参数缺失', undefined], ['回调参数为 null', null],
  ['HTTP 204', success(null, 204)], ['204 即使有成功体也拒绝', success({ code: 0, data: 1 }, 204)],
  ['HTML', success('<html>gateway</html>')], ['错误数组', success([])],
  ['缺少 code', success({ data: 1 })], ['缺少成功 data', success({ code: 0 })],
  ['错误 HTTP 状态码', success({ code: 0, data: 1 }, '200x')],
  ['HTTP 状态码为 null', success({ code: 0, data: 1 }, null)]
]) {
  test(name + ' 会结束加载，保留登录状态', async () => {
    let loading = true
    await assert.rejects(within(respond(response).finally(() => { loading = false })),
      { code: 'INVALID_RESPONSE', isResponseError: true })
    assert.equal(loading, false)
    assert.equal(toasts.length, 1)
    assert.match(toasts[0], /空响应|格式异常/)
    assert.deepEqual(removed, [])
    assert.equal(auth.authToken.value, 'token-a')
  })
}

test('非法业务码不能被宽松转换成成功或登录失效', async () => {
  for (const code of [null, undefined, true, false, '', ' ', '00', '0.0', '0x0', '4.01e2',
    '401 ', [], [401], {}, -1, 1.2, NaN, Infinity, 2147483648]) {
    assert.equal(isAuthExpiredError({ code }), false)
    await assert.rejects(within(respond(success({ code, data: 'x' }))), { code: 'INVALID_RESPONSE' })
  }
  assert.deepEqual(removed, [])
})

test('合法成功响应保留 null、false、0、空字符串、对象及数组', async () => {
  for (const data of [null, false, 0, '', { tea: '龙井' }, []]) {
    assert.deepEqual(await within(respond(success({ code: 0, data }))), data)
  }
  assert.equal(await respond({ data: { code: '0', data: 8 } }), 8)
  assert.deepEqual(toasts, [])
  assert.deepEqual(removed, [])
})

test('HTTP 502 优先于 HTML、伪成功和伪登录失效，不清理账号', async () => {
  for (const body of ['<html>Bad Gateway</html>', { code: 0, data: 5 }, { code: 40101 }]) {
    await assert.rejects(respond(success(body, 502)), {
      code: 'SERVER_ERROR', statusCode: 502, isServerError: true
    })
  }
  assert.deepEqual(removed, [])
  assert.equal(toasts.length, 3)
  assert.match(toasts[0], /服务器/)
})

test('其他非 2xx 不能误报成功', async () => {
  for (const status of [301, 403, 404, 429]) {
    await assert.rejects(respond(success({ code: 0, data: 'wrong' }, status)),
      { code: 'HTTP_ERROR', isHttpError: true, statusCode: status })
  }
  assert.deepEqual(removed, [])
})

test('保留业务错误码、错误信息、附加数据和来源标记', async () => {
  const body = { code: '40102', msg: '账号或密码错误', data: { retry: true } }
  await assert.rejects(respond(success(body)), { ...body, code: 40102, isApiError: true })
  assert.deepEqual(toasts, ['账号或密码错误'])
  assert.deepEqual(removed, [])
})

for (const [name, response, code] of [
  ['无响应体的 HTTP 401', { statusCode: 401 }, 401],
  ['HTTP 401 返回 HTML', success('<html/>', 401), 401],
  ['业务码 40101', success({ code: '40101' }), 40101],
  ['业务码 40103', success({ code: 40103 }), 40103],
  ['HTTP 401 保留停用原因', success({ code: '40103' }, 401), 40103]
]) {
  test(name + ' 清理当前账号与会话缓存', async () => {
    await assert.rejects(within(respond(response)), { code, isApiError: true })
    assert.equal(auth.authToken.value, '')
    assert.deepEqual(removed, [...draftKeys, 'token', 'user', 'record_list_cache', 'ai_chat_session'])
    assert.deepEqual(toasts, [code === 40103 ? '账号已停用，请联系管理员' : '登录已失效，请重新登录'])
  })
}

test('游客不携带 JWT，收到 401 不清空缓存', async () => {
  auth.setAuthToken('')
  assert.deepEqual(removed.splice(0), draftKeys)
  await assert.rejects(respond(success(null, 401)), { code: 401 })
  assert.equal(calls[0].header.Authorization, undefined)
  assert.deepEqual(removed, [])
  assert.deepEqual(toasts, ['请先登录'])
})

test('网络异常后可重试，保留调用参数', async () => {
  const payload = { city: '深圳' }
  const first = request({ url: '/api/user/profile', method: 'PUT', data: payload })
  assert.equal(calls[0].header.Authorization, 'Bearer token-a')
  assert.equal(calls[0].method, 'PUT')
  assert.equal(calls[0].data, payload)
  calls[0].fail({ errMsg: 'request:fail offline' })
  await assert.rejects(within(first), { code: 'NETWORK_ERROR', isNetworkError: true })
  assert.match(toasts[0], /网络/)
  assert.equal(await respond(success({ code: 0, data: 'ok' })), 'ok')
  assert.deepEqual(removed, [])
})

test('发起请求同步报错也会拒绝', async () => {
  uni.request = () => { throw new Error('offline') }
  await assert.rejects(within(call()), { code: 'NETWORK_ERROR' })
})

test('平台回调识别结构化超时和中文超时，多义错误码与取消保持通用网络错误', async () => {
  for (const [error, isTimeout] of [
    [{ code: 'ETIMEDOUT' }, true],
    [{ errCode: 'ERR_TIMED_OUT' }, true],
    [{ name: 'TimeoutError' }, true],
    [{ timeout: true }, true],
    [{ errCode: 5, errMsg: 'request:fail 连接超时' }, true],
    [{ errMsg: 'request:fail', message: 'request timed out' }, true],
    [{ errCode: 5, errMsg: 'request:fail' }, false],
    [{ errCode: 600003, errMsg: 'request:fail abort' }, false]
  ]) {
    const pending = call()
    calls.at(-1).fail(error)
    await assert.rejects(within(pending), { code: 'NETWORK_ERROR', isTimeout })
    assert.equal(toasts.at(-1), isTimeout ? '请求超时，请重试' : '网络连接失败，请检查网络或后端服务')
  }
  assert.deepEqual(removed, [])
})

test('平台不回调时超时并中止，晚到的 401 无副作用', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  let aborts = 0
  uni.request = options => {
    calls.push(options)
    return { abort() { aborts++; options.fail({ errMsg: 'abort' }) } }
  }
  const pending = call()
  assert.equal(calls[0].timeout, 60000)
  t.mock.timers.tick(60000)
  await assert.rejects(pending, { code: 'NETWORK_ERROR', isTimeout: true })
  calls[0].success(success(null, 401))
  assert.equal(aborts, 1)
  assert.deepEqual(removed, [])
  assert.deepEqual(toasts, ['请求超时，请重试'])
})

test('同一个请求只处理第一次回调', async () => {
  const pending = call()
  calls[0].success(success({ code: 0, data: 'first' }))
  calls[0].success(success(null, 401))
  calls[0].fail({})
  assert.equal(await pending, 'first')
  assert.deepEqual(removed, [])
  assert.deepEqual(toasts, [])
})

test('提示和缓存接口抛错也能完成拒绝，后续清理不受影响', async () => {
  uni.showToast = () => { throw new Error('toast failed') }
  const remove = uni.removeStorageSync
  uni.removeStorageSync = key => {
    if (key === 'user') throw new Error('storage failed')
    remove(key)
  }
  await assert.rejects(within(respond(success(null, 401))), { code: 401 })
  assert.deepEqual(removed, [...draftKeys, 'token', 'record_list_cache', 'ai_chat_session'])
})

test('删除失败时逐键覆盖账号相关存储，保留 401 并保护无关数据', async () => {
  const keys = [...draftKeys, 'token', 'user', 'record_list_cache', 'ai_chat_session']
  storage.set('theme', 'dark')
  uni.removeStorageSync = key => {
    removed.push(key)
    throw new Error('storage remove failed')
  }
  await assert.rejects(within(respond(success(null, 401))), { code: 401 })
  assert.deepEqual(removed, keys)
  for (const key of keys) assert.equal(storage.get(key), '')
  assert.equal(storage.get('theme'), 'dark')
  assert.equal(auth.authToken.value, '')
})

test('存储不可写时 401 仍重置位置会话，同 Token 重登不恢复旧资料或缓存', async () => {
  const userSource = (await read('store/user.js')).replace(/^import .*$/gm, '').replace(/^export /gm, '')
  const locationResets = []
  const user = runInNewContext(userSource + '\nuseUserStore()', {
    defineStore: (_, options) => () => Object.defineProperty(
      Object.assign(options.state(), options.actions), 'isLoggedIn', { get: auth.hasAuthToken }
    ),
    useLocationStore: () => ({ setOwner() {}, resetSession: loggedIn => locationResets.push(loggedIn) }),
    uni
  })
  const now = new Date(2026, 0, 1)
  user.setProfile({ id: 1 })
  writeRecordSession({ records: ['old'] })
  writeAiChatSession({ messages: ['old'], now })

  const remove = uni.removeStorageSync
  const write = uni.setStorageSync
  uni.removeStorageSync = () => { throw new Error('storage remove failed') }
  uni.setStorageSync = () => { throw new Error('storage write failed') }
  const stop = watch(auth.authSessionVersion, () => user.resetProfileForSession(), { flush: 'sync' })
  try {
    await assert.rejects(within(respond(success(null, 401))), { code: 401 })
    assert.deepEqual(locationResets, [false])
    assert.equal(user.profile, null)
    assert.equal(storage.get('token'), 'token-a')
    auth.setAuthToken('token-a')
    user.restoreProfile()
    assert.equal(user.profile, null)
    assert.deepEqual(readRecordSession().records, [])
    assert.deepEqual(readAiChatSession({ now }), [])

    uni.setStorageSync = write
    user.setProfile({ id: 2 })
    user.restoreProfile()
    assert.equal(user.profile.id, 2)
    writeRecordSession({ records: ['new'] })
    writeAiChatSession({ messages: ['new'], now })
    assert.deepEqual(readRecordSession().records, ['new'])
    assert.deepEqual(readAiChatSession({ now }), ['new'])
  } finally {
    stop()
    uni.removeStorageSync = remove
    uni.setStorageSync = write
  }
})

for (const [name, reply] of [
  ['成功', o => o.success(success({ code: 0, data: 'A' }))],
  ['401', o => o.success({ statusCode: 401 })],
  ['停用', o => o.success(success({ code: 40103 }))],
  ['普通业务错误', o => o.success(success({ code: 409, msg: '旧账号' }))],
  ['空响应', o => o.success(success(null))],
  ['502', o => o.success(success(null, 502))],
  ['断网', o => o.fail({ errMsg: 'offline' })]
]) {
  test('切换账号后忽略旧请求的' + name, async () => {
    const old = call()
    auth.setAuthToken('token-b')
    assert.deepEqual(removed.splice(0), draftKeys)
    storage.set('user', 'B')
    reply(calls[0])
    await assert.rejects(within(old), { code: 'STALE_SESSION', isStaleSessionError: true })
    assert.equal(auth.authToken.value, 'token-b')
    assert.equal(storage.get('user'), 'B')
    assert.deepEqual(removed, [])
    assert.deepEqual(toasts, [])
  })
}

test('游客登录和同 Token 重新登录也会淘汰旧请求', async () => {
  for (const initial of ['', 'token-b']) {
    auth.setAuthToken(initial)
    const pending = call()
    auth.setAuthToken('token-b')
    calls.at(-1).success(success({ code: 0, data: 1 }))
    await assert.rejects(pending, { code: 'STALE_SESSION' })
  }
  assert.deepEqual(toasts, [])
})

test('换号后超时不会提示新账号', async t => {
  t.mock.timers.enable({ apis: ['setTimeout'] })
  const pending = call()
  auth.setAuthToken('token-b')
  assert.deepEqual(removed.splice(0), draftKeys)
  t.mock.timers.tick(60000)
  await assert.rejects(pending, { code: 'STALE_SESSION' })
  assert.deepEqual(removed, [])
  assert.deepEqual(toasts, [])
})

test('fail 回调携带明确 HTTP 状态时仍区分服务异常和登录失效', async () => {
  const gateway = call()
  calls[0].fail({ statusCode: 502, data: '<html>Bad Gateway</html>', code: 'ETIMEDOUT' })
  await assert.rejects(within(gateway), { code: 'SERVER_ERROR', statusCode: 502 })
  assert.deepEqual(removed, [])
  const unauthorized = call()
  calls[1].fail({ statusCode: 401 })
  await assert.rejects(within(unauthorized), { code: 401, isApiError: true })
  assert.equal(auth.authToken.value, '')
})

test('并发的两个 401 只清理一次，后到的请求按旧会话拒绝', async () => {
  const first = call()
  const second = call()
  calls[0].success({ statusCode: 401 })
  calls[1].success(success({ code: 40101 }))
  const [a, b] = await within(Promise.allSettled([first, second]))
  assert.equal(a.reason.code, 401)
  assert.equal(b.reason.code, 'STALE_SESSION')
  assert.deepEqual(removed, [...draftKeys, 'token', 'user', 'record_list_cache', 'ai_chat_session'])
  assert.deepEqual(toasts, ['登录已失效，请重新登录'])
})


// 直接执行项目页面的脚本，模拟外部依赖，检查各页面实际的 loading 和 finally。
async function pageScript(name) {
  const source = await read('pages/' + name + '/' + name + '.vue')
  const script = source.match(/<script setup[^>]*>([\s\S]*?)<\/script>/)[1]
  return script.replace(/^import .*$/gm, '')
}

function emptyResponse() {
  uni.request = options => {
    calls.push(options)
    queueMicrotask(() => options.success(success(null)))
  }
}

test('登录页空响应释放提交按钮，允许再次点击', async () => {
  emptyResponse()
  auth.setAuthToken('')
  const script = await pageScript('login')
  const page = runInNewContext(script + '\n;({ form, submit, loading })', {
    ref, reactive, computed, onLoad() {}, useUserStore: () => ({}), login: call
  })
  page.form.account = '13800000000'
  page.form.password = 'test-only'
  for (let i = 0; i < 2; i++) {
    const pending = page.submit()
    assert.equal(page.loading.value, true)
    await assert.rejects(within(pending), { code: 'INVALID_RESPONSE' })
    assert.equal(page.loading.value, false)
  }
  assert.equal(calls.length, 2)
})

test('首页推荐空响应显示可重试的错误状态', async () => {
  emptyResponse()
  const script = await pageScript('home')
  const fn = script.match(/async function loadRecommend\(change = false\) \{[\s\S]*?\n\}/)[0]
  const state = {
    contextKey: { value: 'new' }, requestedContext: 'old', changingBatch: { value: false },
    resetBatch() { state.recommendData.value = null },
    weatherRequestVersion: { value: 0 }, weatherLoading: { value: false }, loadWeather: async () => {},
    profileLocationSyncCount: 0, recommendRequestVersion: ref(0), recommendLoading: ref(false),
    recommendError: ref(false), recommendData: ref(null), locationStore: { city: '广州' },
    getRecommend: call
  }
  const load = runInNewContext(fn + '\n;loadRecommend', state)
  const pending = load()
  assert.equal(state.recommendLoading.value, true)
  await within(pending)
  assert.equal(state.recommendLoading.value, false)
  assert.equal(state.recommendError.value, true)
  assert.equal(calls.length, 1)
})

test('积分页空响应解除领取中，未标记领取成功', async () => {
  emptyResponse()
  const script = await pageScript('points')
  const page = runInNewContext(script + '\n;({ claim, claiming, dailyClaimed })', {
    ref, onShow() {}, claimDailyPoints: call
  })
  const pending = page.claim()
  assert.equal(page.claiming.value, true)
  await within(pending)
  assert.equal(page.claiming.value, false)
  assert.equal(page.dailyClaimed.value, false)
  assert.equal(calls.length, 1)
})

test('收藏空响应清理待处理 ID 并重新查询收藏状态', async () => {
  emptyResponse()
  const source = (await read('composables/useTeaFavorite.js'))
    .replace(/^import .*$/gm, '').replace('export function useTeaFavorite', 'function useTeaFavorite')
  let refreshes = 0
  const useTeaFavorite = runInNewContext(source + '\n;useTeaFavorite', {
    ref, watch, onScopeDispose() {}, ...auth, setFavorite: call,
    fetchFavoriteStatus: async () => { refreshes++; return [] }
  })
  const view = useTeaFavorite(() => [{ teaId: 8 }])
  await view.loadFavoriteStatus()
  const pending = view.toggleFavorite(8)
  assert.equal(view.pendingId.value, 8)
  await within(pending)
  assert.equal(view.pendingId.value, null)
  assert.equal(view.isFavorite(8), false)
  assert.equal(refreshes, 2)
})

test('资料保存空响应释放保存按钮，不覆盖用户资料', async () => {
  emptyResponse()
  const script = await pageScript('profile')
  const fn = script.match(/async function saveProfile\(\) \{[\s\S]*?\n\}/)[0]
  let writes = 0
  const state = {
    ...auth, saving: ref(false), uploadingAvatar: ref(false), editForm: { city: '深圳' },
    toStoredImageUrl: () => null, optionalNumber: () => null, updateProfile: call,
    userStore: { setProfile() { writes++ } }
  }
  const save = runInNewContext(fn + '\n;saveProfile', state)
  const pending = save()
  assert.equal(state.saving.value, true)
  await assert.rejects(within(pending), { code: 'INVALID_RESPONSE' })
  assert.equal(state.saving.value, false)
  assert.equal(writes, 0)
})
