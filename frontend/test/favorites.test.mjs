import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { ref, watch } from 'vue'

const read = path => readFile(new URL('../src/' + path, import.meta.url), 'utf8')
const strip = code => code.replace(/^import .*$/gm, '').replace(/^export /gm, '')
const hook = strip(await read('composables/useTeaFavorite.js'))
const page = strip((await read('pages/favorites/favorites.vue')).split('<script setup>')[1].split('</script>')[0])

function context() {
  const ctx = { ref, watch, authSessionVersion: ref(1), authToken: ref('token'),
    onScopeDispose: callback => { ctx.dispose = callback },
    uni: { showToast() {}, showModal: modal => { ctx.modal = modal } },
    fetchFavoriteStatus: async () => [], setFavorite: async (_, active) => active }
  for (const key of ['onShow','onUnload','onPullDownRefresh','onReachBottom','onBackPress']) {
    ctx[key] = handler => { ctx[key] = handler }
  }
  return ctx
}
const home = ctx => runInNewContext(hook + '\nuseTeaFavorite(() => rows)', ctx)
const list = ctx => runInNewContext(page + '\n;({items, load, confirmRemove, failed, removing})', ctx)

test('home forwards only the selected recommendation ID on ADD', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 1, recommendLogId: '9007199254740993' }, { teaId: 2, recommendLogId: '9' }]
  const writes = []
  ctx.setFavorite = async (id, active, data) => { writes.push([id, active, data]); return active }
  const state = home(ctx)
  await state.loadFavoriteStatus()
  await state.toggleFavorite(1)
  await state.toggleFavorite(1)
  assert.equal(writes[0][2].operationSource, 'HOME')
  assert.equal(writes[0][2].recommendLogId, '9007199254740993')
  assert.equal(writes[1][2].recommendLogId, null)
})

test('AI 卡片收藏使用独立来源，不归因到首页推荐', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 7, recommendLogId: '123' }, { teaId: 7 }]
  const queries = []
  const writes = []
  ctx.fetchFavoriteStatus = async ids => { queries.push(ids); return [] }
  ctx.setFavorite = async (id, active, data) => { writes.push([id, active, data]); return active }
  const state = runInNewContext(hook + '\nuseTeaFavorite(() => rows, { operationSource: "UNKNOWN" })', ctx)
  await state.loadFavoriteStatus()
  assert.deepEqual(Array.from(queries[0]), [7])
  await state.toggleFavorite(7)
  assert.deepEqual(writes[0].slice(0, 2), [7, true])
  assert.equal(writes[0][2].operationSource, 'UNKNOWN')
  assert.equal(writes[0][2].recommendLogId, null)
  await state.toggleFavorite(7)
  assert.deepEqual(writes[1].slice(0, 2), [7, false])
  assert.equal(writes[1][2].recommendLogId, null)
})

test('favorite API forwards region and source, excluding coordinates for manual and unknown locations', async () => {
  const api = strip(await read('api/favorite.js'))
  const location = { locationSource: 'MANUAL', province: '江苏省', city: '苏州市', longitude: 120, latitude: 31 }
  const ctx = { useLocationStore: () => location, request: data => data }
  const set = runInNewContext(api + '\nsetFavorite', ctx)
  const add = set(1, true, { operationSource: 'HOME', recommendLogId: '123' })
  assert.equal(add.method, 'PUT')
  assert.equal(add.data.recommendLogId, '123')
  assert.equal(add.data.city, '苏州市')
  assert.equal(add.data.longitude, undefined)
  location.locationSource = 'GPS'
  location.coordinateSystem = 'wgs84'
  const remove = set(1, false, { operationSource: 'FAVORITES', recommendLogId: '123' })
  assert.equal(remove.method, 'DELETE')
  assert.equal(remove.data.operationSource, 'FAVORITES')
  assert.equal(remove.data.recommendLogId, undefined)
  assert.equal(remove.data.longitude, 120)
  assert.equal(remove.data.coordinateSystem, 'wgs84')
  location.locationSource = 'UNKNOWN'
  assert.equal(set(1, true).data.longitude, undefined)
  location.locationSource = 'CONFIRMED_PROFILE'
  location.province = '福建省'
  location.city = '泉州市'
  const confirmed = set(1, true, { operationSource: 'HOME' })
  assert.equal(confirmed.data.city, '泉州市')
  assert.equal(confirmed.data.province, '福建省')
  assert.equal(confirmed.data.longitude, undefined)
})

test('收藏入口、路由、首页去除独立泡法', async () => {
  assert.match(await read('pages/profile/profile.vue'), /pages\/favorites\/favorites/)
  assert.match(await read('pages.json'), /pages\/favorites\/favorites/)
  const source = await read('pages/home/home.vue')
  assert.match(source, /handleFavorite\(recommendation.teaId\)/)
  assert.doesNotMatch(source, /AI 泡法|generateBrewGuide/)
})

test('连续点击只提交一次，切换城市后按最新推荐刷新', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 1 }]
  let finish, writes = 0
  ctx.setFavorite = () => new Promise(resolve => { writes++; finish = resolve })
  const state = home(ctx)
  await state.loadFavoriteStatus()
  const writing = state.toggleFavorite(1)
  await state.toggleFavorite(1)
  assert.equal(writes, 1)
  ctx.rows = [{ teaId: 2 }]
  ctx.fetchFavoriteStatus = async ids => ids
  await state.loadFavoriteStatus()
  finish(true)
  await writing
  assert.equal(state.isFavorite(1), false)
  assert.equal(state.isFavorite(2), true)
})

test('旧账号的收藏响应不能写入新账号', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 3 }]
  let finish
  ctx.setFavorite = () => new Promise(resolve => { finish = resolve })
  const state = home(ctx)
  await state.loadFavoriteStatus()
  const pending = state.toggleFavorite(3)
  ctx.authSessionVersion.value++
  await state.loadFavoriteStatus()
  finish(true)
  await pending
  assert.equal(state.isFavorite(3), false)
  assert.equal(state.pendingId.value, null)
})

test('读取异常时点击仅重试，写入超时后重新查询', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 4 }]
  let writes = 0
  ctx.fetchFavoriteStatus = async () => { throw Error() }
  ctx.setFavorite = async () => { writes++; throw Error() }
  const state = home(ctx)
  await state.loadFavoriteStatus()
  ctx.fetchFavoriteStatus = async () => [4]
  await state.toggleFavorite(4)
  assert.equal(writes, 0)
  ctx.fetchFavoriteStatus = async () => []
  await state.toggleFavorite(4)
  assert.equal(writes, 1)
  assert.equal(state.isFavorite(4), false)
})

test('分页、保留与取消、旧账号弹窗隔离', async () => {
  const ctx = context()
  const rows = [{ teaId: 5 }, { teaId: 6 }]
  ctx.fetchFavorites = async page => ({ page, records: rows.slice(page-1, page), total: rows.length, hasMore: page < rows.length })
  ctx.setFavorite = async (id, active, context) => {
    assert.equal(id, 5)
    assert.equal(active, false)
    assert.equal(context.operationSource, 'FAVORITES')
    rows.shift()
    return false
  }
  const state = list(ctx)
  await state.load(true)
  await ctx.onReachBottom()
  assert.equal(state.items.value.length, 2)
  state.confirmRemove(rows[0])
  await ctx.modal.success({ confirm: false })
  assert.equal(rows.length, 2)
  state.confirmRemove(rows[0])
  await ctx.modal.success({ confirm: true })
  assert.equal(state.items.value[0].teaId, 6)
  state.confirmRemove(rows[0])
  ctx.authSessionVersion.value++
  await ctx.modal.success({ confirm: true })
  assert.equal(rows.length, 1)
  assert.equal(state.items.value.length, 0)
})

const cards = count => Array.from({ length: count }, (_, i) => ({ teaId: i + 1 }))
function deferred() {
  let resolve, reject
  const promise = new Promise((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

for (const [count, sizes] of [
  [0, []], [30, [30]], [50, [50]], [51, [50, 1]], [100, [50, 50]], [101, [50, 50, 1]], [251, [50, 50, 50, 50, 50, 1]]
]) {
  test(count + ' 款茶叶按后端上限分批，完整合并收藏结果', async () => {
    const ctx = context()
    ctx.rows = cards(count)
    const batches = []
    ctx.fetchFavoriteStatus = async ids => {
      assert.ok(ids.length > 0 && ids.length <= 50, '后端约束')
      batches.push(Array.from(ids))
      return ids.filter(id => id % 2 === 1)
    }
    const state = home(ctx)
    await state.loadFavoriteStatus()
    assert.deepEqual(batches.map(ids => ids.length), sizes)
    assert.deepEqual(batches.flat(), ctx.rows.map(card => card.teaId))
    assert.equal(state.statusReady.value, true)
    assert.equal(state.statusLoading.value, false)
    for (const { teaId } of ctx.rows) assert.equal(state.isFavorite(teaId), teaId % 2 === 1)
  })
}

test('发送前过滤非法 ID，数字 ID 全局去重，重复收藏结果也去重', async () => {
  const ctx = context()
  ctx.rows = [...cards(101), ...cards(51), null, undefined, {},
    ...[0, -1, null, '1', '101', false, true, 1.5, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1, {}].map(teaId => ({ teaId }))]
  const batches = []
  ctx.fetchFavoriteStatus = async ids => {
    batches.push(Array.from(ids))
    return [...ids, ...ids]
  }
  const state = home(ctx)
  await state.loadFavoriteStatus()
  assert.deepEqual(batches.map(ids => ids.length), [50, 50, 1])
  assert.deepEqual(batches.flat(), cards(101).map(card => card.teaId))
  assert.equal(state.isFavorite(101), true)
  assert.equal(state.isFavorite('101'), false)
  await state.toggleFavorite(101)
  assert.equal(state.isFavorite(101), false)
})

test('前两批成功也不提前显示，完成第三批才提交', async () => {
  const ctx = context()
  ctx.rows = cards(101)
  const second = deferred(), third = deferred()
  let calls = 0
  ctx.fetchFavoriteStatus = ids => ++calls === 1 ? Promise.resolve(ids) :
    calls === 2 ? second.promise : third.promise
  const state = home(ctx)
  const loading = state.loadFavoriteStatus()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(calls, 2)
  assert.equal(state.statusReady.value, false)
  assert.equal(state.statusLoading.value, true)
  assert.equal(state.isFavorite(1), false)
  second.resolve([51])
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(calls, 3)
  assert.equal(state.isFavorite(51), false)
  third.resolve([101])
  await loading
  assert.equal(state.statusReady.value, true)
  assert.equal(state.statusLoading.value, false)
  assert.equal(state.isFavorite(1), true)
  assert.equal(state.isFavorite(51), true)
  assert.equal(state.isFavorite(101), true)
  assert.equal(state.isFavorite(52), false)
})

for (const [name, invalid] of [
  ['网络或业务失败', () => { throw new Error('offline') }],
  ['null', () => null], ['非数组', () => ({ data: [] })],
  ['越出当前批次', () => [1]], ['非法 ID', () => [0]], ['字符串 ID', () => ['51']]
]) {
  test('第二批' + name + '，不提交部分结果，点击仅重试', async () => {
    const ctx = context()
    ctx.rows = cards(101)
    let requests = 0, writes = 0
    ctx.fetchFavoriteStatus = async ids => ++requests === 2 ? invalid() : ids
    ctx.setFavorite = async () => { writes++; return false }
    const state = home(ctx)
    await state.loadFavoriteStatus()
    assert.equal(requests, 2)
    assert.equal(state.statusReady.value, false)
    assert.equal(state.statusLoading.value, false)
    assert.equal(state.isFavorite(1), false)
    await state.toggleFavorite(1)
    assert.equal(requests, 5)
    assert.equal(writes, 0)
    assert.equal(state.statusReady.value, true)
    assert.equal(state.isFavorite(101), true)
  })
}

for (const failure of [false, true]) {
  test('换号后停止旧批次，旧' + (failure ? '失败' : '成功') + '不覆盖新账号', async () => {
    const ctx = context()
    ctx.rows = cards(101)
    const previous = deferred()
    let oldCalls = 0
    ctx.fetchFavoriteStatus = async ids => { oldCalls++; return oldCalls === 1 ? ids : previous.promise }
    const state = home(ctx)
    const old = state.loadFavoriteStatus()
    await new Promise(resolve => setImmediate(resolve))
    await new Promise(resolve => setImmediate(resolve))
    assert.equal(oldCalls, 2)
    ctx.authToken.value = 'new-token'
    ctx.authSessionVersion.value++
    const next = deferred()
    ctx.rows = [{ teaId: 202 }]
    ctx.fetchFavoriteStatus = () => next.promise
    const fresh = state.loadFavoriteStatus()
    if (failure) previous.reject(Error('old'))
    else previous.resolve([51])
    await old
    assert.equal(oldCalls, 2)
    assert.equal(state.statusLoading.value, true)
    assert.equal(state.statusReady.value, false)
    next.resolve([202])
    await fresh
    assert.equal(state.statusReady.value, true)
    assert.equal(state.isFavorite(202), true)
    assert.equal(state.isFavorite(1), false)
  })
}

test('同账号推荐列表更新时，旧查询不能继续分批或覆盖最新结果', async () => {
  const ctx = context()
  ctx.rows = cards(101)
  const prev = deferred()
  let staleCalls = 0
  ctx.fetchFavoriteStatus = () => { staleCalls++; return prev.promise }
  const state = home(ctx)
  const old = state.loadFavoriteStatus()
  ctx.rows = [{ teaId: 300 }]
  ctx.fetchFavoriteStatus = async ids => ids
  await state.loadFavoriteStatus()
  prev.resolve([1])
  await old
  assert.equal(staleCalls, 1)
  assert.equal(state.statusLoading.value, false)
  assert.equal(state.isFavorite(1), false)
  assert.equal(state.isFavorite(300), true)
})

test('退出登录或组件卸载时停止后续批次', async () => {
  for (const exit of ['logout', 'dispose']) {
    const ctx = context()
    ctx.rows = cards(101)
    const prev = deferred()
    let requests = 0
    ctx.fetchFavoriteStatus = () => { requests++; return prev.promise }
    const state = home(ctx)
    const pending = state.loadFavoriteStatus()
    if (exit === 'logout') {
      ctx.authToken.value = ''
      ctx.authSessionVersion.value++
      await state.loadFavoriteStatus()
    } else ctx.dispose()
    prev.resolve([1])
    await pending
    assert.equal(requests, 1)
    assert.equal(state.statusReady.value, false)
    assert.equal(state.isFavorite(1), false)
    if (exit === 'logout') assert.equal(state.statusLoading.value, false)
  }
})

test('无登录态不查询，全部 ID 无效时按空集合完成', async () => {
  const ctx = context()
  ctx.rows = cards(51)
  let requests = 0
  ctx.fetchFavoriteStatus = async () => { requests++; return [] }
  ctx.authToken.value = ''
  const state = home(ctx)
  await state.loadFavoriteStatus()
  assert.equal(requests, 0)
  assert.equal(state.statusReady.value, false)
  ctx.authToken.value = 'new-token'
  ctx.authSessionVersion.value++
  ctx.rows = [null, {}, { teaId: -1 }]
  await state.loadFavoriteStatus()
  await state.toggleFavorite(-1)
  assert.equal(requests, 0)
  assert.equal(state.statusReady.value, true)
})

test('收藏写入结果格式异常时先刷新服务端状态，避免误报成功', async () => {
  const ctx = context()
  ctx.rows = [{ teaId: 1 }]
  const toasts = []
  ctx.uni.showToast = toast => toasts.push(toast)
  const state = home(ctx)
  await state.loadFavoriteStatus()
  ctx.setFavorite = async () => null
  ctx.fetchFavoriteStatus = async () => [1]
  await state.toggleFavorite(1)
  assert.equal(state.pendingId.value, null)
  assert.equal(state.statusReady.value, true)
  assert.equal(state.isFavorite(1), true)
  assert.deepEqual(toasts, [])
})
