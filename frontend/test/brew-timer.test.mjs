import test from 'node:test'
import assert from 'node:assert/strict'
import { createPinia, setActivePinia } from 'pinia'
import { readFileSync } from 'node:fs'
import { KEY, TTL, formatBrewTime, calculateRemaining, isValidBrewTime, recordDraft, suggested } from '../src/utils/brew-timer.mjs'
import { useBrewTimer, openBrew } from '../src/store/brewTimer.js'
import { setAuthToken, clearAuthToken, matchesStoredSession } from '../src/utils/auth-session.js'

function fixture(ctx) {
  const data = new Map()
  let now = 1000000
  ctx.mock.method(Date, 'now', () => now)
  const f = { alerts: 0, writes: 0, advance(ms) { now += ms }, pages: [], confirm: false }
  globalThis.getCurrentPages = () => f.pages
  globalThis.uni = {
    getStorageSync: k => structuredClone(data.get(k)),
    setStorageSync(k,v) { f.writes++; data.set(k, structuredClone(v)) },
    removeStorageSync: k => data.delete(k),
    showToast() { f.alerts++ },
    showModal: o => o.success({ confirm: f.confirm }),
    navigateTo: o => { f.url = o.url },
    navigateBack: o => { f.delta = o.delta }
  }
  f.boot = () => {
    setActivePinia(createPinia())
    const timer = useBrewTimer()
    timer.init()
    timer.show()
    ctx.after(() => timer.hide())
    return timer
  }
  f.timer = f.boot()
  return f
}
const tea = { teaId: 5, name: '西湖龙井', category: '绿茶', brewTemp: 85, brewTime: 30 }

test('格式、边界与递增', () => {
  assert.equal(formatBrewTime(90), '01:30')
  assert.equal(formatBrewTime(-1), '00:00')
  assert.equal(calculateRemaining(1001, 1), 1)
  for (const n of [0, -1, 86401, 1.5, NaN, '10']) assert.equal(isValidBrewTime(n), false)
  assert.ok(isValidBrewTime(86400))
  for (const n of [0, 5, 10, 15, 17]) assert.equal(suggested({ baseSeconds: 30, incrementSeconds: n }, 3), 30 + 2*n)
})

test('暂停保留毫秒，运行和暂停时均能调时，普通刷新不写缓存', async ctx => {
  const f = fixture(ctx), t = f.timer
  await t.startBrewTask(tea, true)
  const writes = f.writes
  f.advance(1234)
  t.sync()
  assert.equal(t.task.remainingSeconds, 29)
  assert.equal(f.writes, writes)
  t.adjust(10)
  t.pause()
  assert.equal(t.task.pausedMs, 38766)
  t.adjust(-10)
  t.hide()
  f.advance(90000)
  const restored = f.boot()
  assert.equal(restored.status, 'PAUSED')
  restored.resume()
  assert.equal(restored.task.endTime - Date.now(), 28766)
  restored.reset()
  assert.equal(restored.status, 'IDLE')
  await restored.startBrewTask(tea, true)
  assert.equal(restored.status, 'RUNNING')
})

test('完成仅一次，连点不跳泡，记录实际时长并预填茶记', async ctx => {
  const f = fixture(ctx), t = f.timer
  await t.startBrewTask(tea, true)
  for (const seconds of [30, 40, 50]) {
    assert.equal(t.task.totalSeconds, seconds)
    f.advance(seconds * 1000)
    t.sync()
    t.sync()
    if (seconds < 50) { t.next(); t.next() }
  }
  assert.equal(f.alerts, 3)
  assert.deepEqual(recordDraft(t.task), { teaName: '西湖龙井', category: '绿茶', brewTemp: '85',
    comment: '本次共冲泡3次\n第一泡30秒，第二泡40秒，第三泡50秒' })
  t.setIncrement(7)
  t.next()
  t.adjust(10)
  f.advance(61000)
  t.sync()
  assert.equal(t.task.rounds[3].seconds, 61)
  t.end()
  assert.equal(uni.getStorageSync(KEY), undefined)
})

test('跨页返回、同茶复用、切换确认及并发保护', async ctx => {
  const f = fixture(ctx), t = f.timer
  await t.startBrewTask(tea)
  assert.equal(f.url, '/pages/brew/brew')
  assert.equal(t.draft.temperature, 85)
  await t.startBrewTask(tea, true)
  const id = t.task.taskId
  await t.startBrewTask({ teaName: tea.name })
  assert.equal(t.task.taskId, id)
  f.pages = [{ route:'pages/brew/brew' }, { route:'pages/ai-chat/chat' }]
  openBrew()
  assert.equal(f.delta, 1)
  const other = { ...tea, teaId: 7, name: '白牡丹' }
  assert.equal(await t.startBrewTask(other, true), false)
  f.confirm = true
  assert.deepEqual(await Promise.all([t.startBrewTask(other, true), t.startBrewTask(other, true)]), [true, false])
  assert.equal(t.task.teaName, '白牡丹')
})

test('后台恢复、意外重启、超时补提醒且不会重复', async ctx => {
  const f = fixture(ctx), t = f.timer
  await t.startBrewTask(tea, true)
  t.hide()
  f.advance(5300)
  t.show()
  assert.equal(t.task.remainingSeconds, 25)
  t.hide()
  f.advance(30000)
  assert.equal(f.alerts, 0)
  const next = f.boot()
  next.show()
  assert.equal(next.status, 'FINISHED')
  assert.equal(f.boot().task.rounds.length, 1)
  assert.equal(f.alerts, 1)
})

test('损坏、过期、登录退出和切换账号', async ctx => {
  const f = fixture(ctx)
  await f.timer.startBrewTask(tea, true)
  f.timer.hide()
  const cache = uni.getStorageSync(KEY)
  for (const bad of ['broken', { ...cache, owner: 'unknown' }, { ...cache, savedAt: Date.now()-TTL-1 },
    { ...cache, task: { ...cache.task, endTime: '0' } }, { ...cache, task: { ...cache.task, rounds: [null] } }]) {
    uni.setStorageSync(KEY, bad)
    assert.equal(f.boot().task, null)
  }
  const t = f.boot()
  for (const token of ['a','b','']) {
    await t.startBrewTask(tea, true)
    token ? setAuthToken(token) : clearAuthToken()
    t.init(true)
    assert.equal(t.task, null)
    assert.equal(uni.getStorageSync(KEY), undefined)
  }
})

test('五页悬浮入口、仅新增预填及游客登录返回', () => {
  const page = p => readFileSync(new URL('../src/pages/' + p + '.vue', import.meta.url), 'utf8')
  for (const p of ['home/home','ai-chat/chat','record/list','favorites/favorites','profile/profile'])
    assert.match(page(p), /<BrewTimerFloat/)
  assert.match(page('record/edit'), /!options.id && options.source === 'brew'/)
  assert.match(page('login/login'), /pages\/record\/edit/)
})

test('运行茶记编辑页，校验游客草稿、登录引导、历史优先及过期任务', async ctx => {
  const { runInNewContext } = await import('node:vm')
  const { ref, reactive, computed } = await import('vue')
  const f = fixture(ctx)
  await f.timer.startBrewTask(tea, true)
  f.advance(30000)
  f.timer.sync()
  const script = readFileSync(new URL('../src/pages/record/edit.vue', import.meta.url), 'utf8')
    .split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  const options = { source: 'brew', taskId: f.timer.task.taskId }
  let saves = 0
  async function load(params, isLoggedIn) {
    let init
    const page = runInNewContext(script + '\n;({ form, submit })', {
      onLoad(cb) { init = cb }, useUserStore: () => ({ isLoggedIn }), uni,
      authSessionVersion: ref(0), watch: () => () => {}, onUnmounted() {},
      currentDraftSession: () => '', readBrewRecordDraft: () => null,
      ref, reactive, computed, useBrewTimer: () => f.timer, recordDraft,
      toStoredImageUrl: url => url, getRecord: async () => ({ teaName: '旧茶记', images: ['old.jpg'] }),
      createRecord: async () => { saves++ }
    })
    await init(params)
    return page
  }
  const guest = await load(options, false)
  assert.equal(guest.form.teaName, tea.name)
  assert.equal(guest.form.rating, 0)
  assert.equal(guest.form.comment, '本次共冲泡1次\n第一泡30秒')
  assert.equal(f.url, undefined)
  await guest.submit()
  assert.equal(decodeURIComponent(f.url), '/pages/login/login?redirect=/pages/record/edit')
  const history = await load({ ...options, id: '15' }, true)
  assert.equal(history.form.teaName, '旧茶记')
  assert.equal(history.form.images[0], 'old.jpg')
  assert.equal((await load({ ...options, taskId: 'expired' }, true)).form.teaName, '')
  assert.equal(saves, 0)
})

test('F01 仅游客首次登录可保留草稿，换号后拦截迟到的照片和提交', async ctx => {
  const { runInNewContext } = await import('node:vm')
  const { ref, reactive, computed, watch } = await import('vue')
  const f = fixture(ctx)
  await f.timer.startBrewTask(tea, true)
  f.advance(30000)
  f.timer.sync()
  const script = readFileSync(new URL('../src/pages/record/edit.vue', import.meta.url), 'utf8')
    .split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  for (const guest of [true, false]) {
    let init, cleanup, complete, started, saved = 0
    const uploading = new Promise(resolve => { started = resolve })
    const session = ref(0)
    const user = { isLoggedIn: !guest }
    const page = runInNewContext(script + '\n;({ form, submit, chooseImages, expired, operationId })', {
      ref, reactive, computed, watch, authSessionVersion: session,
      currentDraftSession: () => '', readBrewRecordDraft: () => null,
      useUserStore: () => user, useBrewTimer: () => f.timer, recordDraft,
      onLoad(cb) { init = cb }, onUnmounted(cb) { cleanup = cb },
      uni: { ...uni, chooseImage: o => o.success({ tempFilePaths: ['first', 'second'] }) },
      uploadRecordImage() { started(); return new Promise(resolve => { complete = resolve }) },
      createRecord() { saved++ }
    })
    await init({ source: 'brew', taskId: f.timer.task.taskId })
    if (guest) {
      user.isLoggedIn = true
      session.value++
      assert.equal(page.form.teaName, tea.name)
      assert.equal(page.expired.value, '')
    }
    page.operationId.value = 'old-id'
    page.form.comment = '个人备注'
    page.form.images.push('old-photo')
    const pending = page.chooseImages()
    await uploading
    user.isLoggedIn = false
    session.value++
    user.isLoggedIn = true
    session.value++
    complete('late-photo')
    await pending
    assert.match(page.expired.value, /登录状态已变化/)
    assert.equal(page.form.comment, '')
    assert.equal(page.form.images.length, 0)
    assert.equal(page.operationId.value, null)
    await page.submit()
    assert.equal(saved, 0)
    cleanup()
  }
})

test('F02 隐藏瞬间到期，冷启动先恢复，前台只补提醒一次', async ctx => {
  const f = fixture(ctx)
  await f.timer.startBrewTask(tea, true)
  f.advance(30000)
  f.timer.hide()
  assert.equal(f.alerts, 0)
  assert.equal(uni.getStorageSync(KEY).task.pendingNotice, true)
  setActivePinia(createPinia())
  const restarted = useBrewTimer()
  restarted.init()
  assert.equal(f.alerts, 0)
  restarted.show()
  restarted.show()
  assert.equal(f.alerts, 1)
  assert.equal(uni.getStorageSync(KEY).task.pendingNotice, false)
  assert.equal(f.boot().task.rounds.length, 1)
  assert.equal(f.alerts, 1)
})

test('F03、F05 无 ID 乌龙茶卡片可控制青茶任务，第二泡重置后可收起、调时、重开', async ctx => {
  const { runInNewContext } = await import('node:vm')
  const { ref, computed, watch } = await import('vue')
  const { sameTea, clamp } = await import('../src/utils/brew-timer.mjs')
  const f = fixture(ctx), timer = f.timer
  const card = { teaName: '铁观音', category: '乌龙茶', brewTime: 10 }
  const source = readFileSync(new URL('../src/components/brew/BrewTimer.vue', import.meta.url), 'utf8')
  const script = source.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  const vm = runInNewContext(script + '\n;({ startTimer, pauseTimer, resumeTimer, resetTimer, openTimer, expanded, status, adjustTime, displaySeconds })', {
    ref, computed, watch, sameTea, clamp, isValidBrewTime, formatBrewTime,
    useBrewTimer: () => timer, defineProps: () => ({ card, ...card }),
    startBrewTask: (...args) => timer.startBrewTask(...args)
  })
  await vm.startTimer()
  assert.equal(timer.task.category, '青茶')
  assert.equal(vm.status.value, 'running')
  vm.pauseTimer()
  assert.equal(vm.status.value, 'paused')
  vm.resumeTimer()
  f.advance(10000)
  timer.sync()
  timer.next()
  vm.resetTimer()
  assert.equal(vm.status.value, 'idle')
  vm.expanded.value = false
  assert.match(source, /v-if="!expanded && status === 'idle'"/)
  vm.openTimer()
  vm.adjustTime(1)
  assert.equal(vm.displaySeconds.value, 30)
  await vm.startTimer()
  assert.equal(timer.task.currentRound, 2)
  assert.equal(timer.task.totalSeconds, 30)
  assert.equal(vm.status.value, 'running')
})

test('F04 两个 H5 标签页共享快照，并发完成只提醒一次，旧页隐藏不能复活任务', async ctx => {
  const f = fixture(ctx)
  let queue = Promise.resolve()
  const listeners = new Set()
  globalThis.document = { hidden: false }
  globalThis.window = {
    navigator: { locks: { request(key, callback) {
      assert.equal(key, KEY)
      queue = queue.then(callback)
      return queue
    } } },
    addEventListener(name, cb) { listeners.add(cb) },
    removeEventListener(name, cb) { listeners.delete(cb) }
  }
  const a = useBrewTimer(createPinia()), b = useBrewTimer(createPinia())
  try {
    await Promise.all([a.init(), b.init()])
    await Promise.all([a.show(), b.show()])
    await Promise.all([a.startBrewTask(tea, true), b.startBrewTask(tea, true)])
    assert.equal(a.task.taskId, b.task.taskId)
    await b.pause()
    for (const cb of listeners) cb({ key: KEY })
    await queue
    assert.equal(a.status, 'PAUSED')
    await a.resume()
    f.advance(30000)
    await Promise.all([a.sync(), b.sync()])
    assert.equal(f.alerts, 1)
    assert.equal(b.task.rounds.length, 1)
    await a.end()
    await b.hide()
    assert.equal(b.task, null)
    assert.equal(uni.getStorageSync(KEY), undefined)
  } finally {
    await Promise.all([a.hide(), b.hide()])
    a.$dispose()
    b.$dispose()
    delete globalThis.window
    delete globalThis.document
  }
})

test('H5 会话校验能在 storage 事件到达前识别其他标签页换号', ctx => {
  fixture(ctx)
  setAuthToken('session-a')
  try {
    assert.equal(matchesStoredSession(), true)
    uni.setStorageSync('token', 'session-b')
    assert.equal(matchesStoredSession(), false)
    uni.removeStorageSync('token')
    assert.equal(matchesStoredSession(), false)
  } finally {
    clearAuthToken()
  }
})
