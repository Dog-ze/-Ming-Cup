import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { onScopeDispose, ref, reactive, watch, computed, nextTick, effectScope } from 'vue'
import { useRecommendBatch, preferencesChanged } from '../src/composables/useRecommendBatch.js'

const page = await readFile(new URL('../src/pages/home/home.vue', import.meta.url), 'utf8')
const script = page.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
const favoriteScript = (await readFile(new URL('../src/composables/useTeaFavorite.js', import.meta.url), 'utf8'))
  .replace(/^import .*$/gm, '').replace('export function', 'function')
const cards = (...ids) => ({ weather: { city: '泉州' }, hasMore: ids.length === 3,
  recommendations: ids.map(teaId => ({ teaId, recommendLogId: String(100 + teaId) })) })

async function mount(t, ...responses) {
  const scope = effectScope()
  t.after(() => scope.stop())
  const location = reactive({ city: '泉州', locationSource: 'MANUAL', restore() {} })
  const session = ref(1)
  const authToken = ref('test')
  const weatherCalls = []
  const calls = [], messages = [], favorites = [], hooks = {}
  const user = reactive({ isLoggedIn: true })
  let batch
  const writes = []
  const statusQueries = []
  const favoriteApi = {
    fetchFavoriteStatus: async ids => { statusQueries.push([...ids]); return [] },
    setFavorite: async (id, active, context) => {
      writes.push([id, active, context.recommendLogId])
      favorites.push(context.recommendLogId)
      return active
    }
  }
  const useTeaFavorite = runInNewContext(favoriteScript + '\n;useTeaFavorite', {
    ref, watch, onScopeDispose, authToken, authSessionVersion: session,
    uni: { showToast() {} },
    fetchFavoriteStatus: ids => favoriteApi.fetchFavoriteStatus(ids),
    setFavorite: (...args) => favoriteApi.setFavorite(...args)
  })
  const state = scope.run(() => runInNewContext(script + '\n;({ changeBatch, handleFavorite, handleAnalyticsChange })', {
    ref, reactive, watch, computed, authSessionVersion: session,
    useRecommendBatch(...args) { return batch = useRecommendBatch(...args) },
    useLocationStore: () => location, useUserStore: () => user,
    onLoad(fn) { hooks.init = fn }, onShow(fn) { hooks.show = fn },
    onHide(fn) { hooks.hide = fn }, onPullDownRefresh(fn) { hooks.refresh = fn },
    setActiveTabPath() {}, updateAnalyticsPreference: async enabled => ({ enabled }), getAnalyticsPreference: async () => ({ enabled: false }),
    uni: { showToast({ title }) { messages.push(title) }, stopPullDownRefresh() {} },
    useTeaFavorite,
    getWeather(data) { weatherCalls.push(data.city); return { city: data.city } },
    getRecommend(data) { calls.push(data.excludeTeaIds); return responses.shift() }
  }))
  await hooks.init()
  return { authToken, weatherCalls, writes, statusQueries, favoriteApi, ...state, ...batch, ...hooks, location, user, session, calls, messages, favorites }
}

test('连续三批、末批、冲泡返回、收藏和重新推荐', async t => {
  const app = await mount(t, cards(1,2,3), cards(4,5,6), cards(7), cards(1,2,3), cards(1))
  await app.changeBatch()
  await app.handleFavorite(4)
  app.hide()
  await app.show()
  assert.deepEqual(app.favorites, ['104'])
  assert.equal(app.currentBatch.value, 2)
  await app.changeBatch()
  assert.equal(app.hasMore.value, false)
  assert.deepEqual([...app.seenTeaIds.value], [1,2,3,4,5,6,7])
  await app.changeBatch()
  assert.equal(app.currentBatch.value, 1)
  await app.refresh()
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3,4,5,6', undefined, undefined])
  assert.deepEqual([...app.seenTeaIds.value], [1])
  assert.deepEqual(app.weatherCalls, [])
})

test('快速点击、收藏互斥、断网重试保留原批次', async t => {
  const wait = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), wait.promise, cards(4))
  const old = app.recommendData.value
  const pending = app.changeBatch()
  await app.changeBatch()
  app.handleFavorite(1)
  assert.equal(app.recommendData.value, old)
  wait.reject(Error('offline'))
  await pending
  assert.equal(app.currentBatch.value, 1)
  assert.equal(app.recommendData.value, old)
  assert.deepEqual(app.favorites, [])
  assert.deepEqual(app.messages, ['暂时无法获取新的推荐，请稍后重试'])
  await app.changeBatch()
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3'])
})

for (const action of ['城市', '退出登录', '问卷或反馈']) {
  test('换批中改变' + action + '丢弃旧响应', async t => {
    const wait = Promise.withResolvers()
    const app = await mount(t, cards(1,2,3), wait.promise, cards(9))
    const pending = app.changeBatch()
    if (action === '城市') app.location.city = '厦门'
    else if (action === '退出登录') { app.user.isLoggedIn = false; app.authToken.value = ''; app.session.value++ }
    else preferencesChanged()
    await nextTick()
    wait.resolve(cards(4))
    await pending
    assert.deepEqual(app.calls, [undefined, '1,2,3', undefined])
    assert.deepEqual([...app.seenTeaIds.value], [9])
    assert.equal(app.currentBatch.value, 1)
  })
}

test('空茶库和超过排除上限时均可重新推荐', async t => {
  const app = await mount(t, cards(), cards(1))
  assert.equal(app.hasMore.value, false)
  for (let i = 1; i <= 100; i += 3) app.commitBatch(cards(i,i+1,i+2), true)
  assert.equal(app.hasMore.value, false)
  await app.changeBatch()
  assert.deepEqual(app.calls, [undefined, undefined])
})

test('离开首页后修改问卷与反馈，返回时只刷新一次', async t => {
  const app = await mount(t, cards(1,2,3), cards(5))
  app.hide()
  preferencesChanged()
  await nextTick()
  preferencesChanged()
  await nextTick()
  assert.equal(app.recommendData.value, null)
  assert.equal(app.calls.length, 1)
  await app.show()
  assert.deepEqual(app.calls, [undefined, undefined])
  assert.deepEqual([...app.seenTeaIds.value], [5])
})

test('城市修改与收藏处于同一事件循环时，不能把上一城市的记录发给新城市', async t => {
  const app = await mount(t, cards(1,2,3), cards(4))
  app.location.city = '厦门'
  app.handleFavorite(1)
  await nextTick()
  assert.deepEqual(app.writes, [])
})

test('换批期间排斥收藏写入，写入期间排斥换批，取消收藏不传推荐 ID', async t => {
  const wait = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), cards(4,5,6), cards(7))
  await app.changeBatch()
  assert.deepEqual(app.statusQueries, [[1,2,3], [4,5,6]])
  const write = app.favoriteApi.setFavorite
  app.favoriteApi.setFavorite = async (...args) => { await wait.promise; return write(...args) }
  const saving = app.handleFavorite(5)
  await app.changeBatch()
  assert.equal(app.calls.length, 2)
  wait.resolve()
  await saving
  await app.handleFavorite(5)
  assert.deepEqual(app.writes, [[5,true,'105'], [5,false,null]])
  await app.changeBatch()
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3,4,5,6'])
})

test('旧城市请求失败与切换城市同一轮发生，不弹出过期提示', async t => {
  const wait = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), wait.promise, cards(4))
  const pending = app.changeBatch()
  wait.reject(Error('offline'))
  app.location.city = '厦门'
  await pending
  assert.deepEqual(app.messages, [])
})

test('重新推荐失败与后端误返已展示茶都保留原批次', async t => {
  const app = await mount(t, cards(1,2,3), cards(3,4,5), cards(6), null)
  await app.changeBatch()
  assert.deepEqual([...app.seenTeaIds.value], [1,2,3])
  await app.changeBatch()
  await app.changeBatch()
  assert.equal(app.currentBatch.value, 2)
  assert.deepEqual([...app.seenTeaIds.value], [1,2,3,6])
  assert.equal(app.messages.length, 2)
})

test('第二批开启统计后仍是第二批，收藏使用本次返回的日志 ID', async t => {
  const updated = cards(4,5,6)
  updated.recommendations[0].recommendLogId = '9007199254740993'
  const unlinked = { ...cards(4,5,6), recommendations: [4,5,6].map(teaId => ({ teaId })) }
  const app = await mount(t, cards(1,2,3), unlinked, updated, cards(7))
  await app.changeBatch()
  await app.handleAnalyticsChange({ detail: { value: true } })
  assert.equal(app.currentBatch.value, 2)
  await app.handleFavorite(4)
  assert.deepEqual(app.favorites, ['9007199254740993'])
  await app.handleAnalyticsChange({ detail: { value: false } })
  await app.changeBatch()
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3', '1,2,3,4,5,6'])
})

test('开启统计的响应不能中断进行中的换批', async t => {
  const wait = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), wait.promise)
  const pending = app.changeBatch()
  await app.handleAnalyticsChange({ detail: { value: true } })
  wait.resolve(cards(4))
  await pending
  assert.deepEqual(app.calls, [undefined, '1,2,3'])
  assert.equal(app.currentRecommendations.value[0].teaId, 4)
})

test('换批复用天气，只有缺少天气时才发起兜底请求', async t => {
  const app = await mount(t, cards(1,2,3), cards(4,5,6), { ...cards(7), weather: null })
  await app.changeBatch()
  assert.deepEqual(app.weatherCalls, [])
  await app.changeBatch()
  assert.deepEqual(app.weatherCalls, ['泉州'])
})

test('真实问卷和反馈 API 仅在写入成功后使批次失效', async t => {
  const readApi = async name => (await readFile(new URL('../src/api/' + name + '.js', import.meta.url), 'utf8'))
    .replace(/^import .*$/gm, '').replace(/^export /gm, '')
  const app = await mount(t, cards(1,2,3), cards(4), cards(5), cards(6))
  let fail = true
  const api = runInNewContext(await readApi('questionnaire') + '\n' + await readApi('recommend-feedback')
    + '\n;({ submitQuestionnaire, saveFeedback, removeFeedback, fetchFeedbackStatus })', {
    preferencesChanged, request: async () => { if (fail) throw Error('offline'); return 1 }
  })
  await assert.rejects(api.submitQuestionnaire({}))
  fail = false
  await api.fetchFeedbackStatus([1])
  assert.equal(app.calls.length, 1)
  await api.submitQuestionnaire({ insomnia: 0 })
  await api.saveFeedback(4, -1)
  await api.removeFeedback(4)
  await nextTick()
  assert.deepEqual(app.calls, [undefined, undefined, undefined, undefined])
  assert.deepEqual([...app.seenTeaIds.value], [6])
})

test('关闭统计时发出的换批迟到，开启后只补齐当前批次一次并关联收藏', async t => {
  const late = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), late.promise, cards(4,5,6), cards(7))
  const pending = app.changeBatch()
  await app.handleAnalyticsChange({ detail: { value: true } })
  assert.equal(app.calls.length, 2)
  late.resolve({ ...cards(4,5,6), recommendations: [4,5,6].map(teaId => ({ teaId })) })
  await pending
  await new Promise(resolve => setImmediate(resolve))
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3'])
  assert.equal(app.currentBatch.value, 2)
  await app.handleFavorite(5)
  assert.deepEqual(app.writes, [[5,true,'105']])
  await app.changeBatch()
  assert.deepEqual(app.calls, [undefined, '1,2,3', '1,2,3', '1,2,3,4,5,6'])
})

test('换批结束前再次关闭统计，取消待补的日志关联', async t => {
  const late = Promise.withResolvers()
  const app = await mount(t, cards(1,2,3), late.promise)
  const pending = app.changeBatch()
  await app.handleAnalyticsChange({ detail: { value: true } })
  await app.handleAnalyticsChange({ detail: { value: false } })
  late.resolve({ ...cards(4), recommendations: [{ teaId: 4 }] })
  await pending
  await nextTick()
  assert.deepEqual(app.calls, [undefined, '1,2,3'])
})
