import { ref, computed, onScopeDispose } from 'vue'
import { defineStore } from 'pinia'
import { createOperationId } from '../utils/operation-id.mjs'
import { matchesStoredSession, hasAuthToken } from '../utils/auth-session.js'
import { KEY, seed, restore, sameTea, suggested, clamp, calculateRemaining,
  incrementOK, isValidBrewTime } from '../utils/brew-timer.mjs'

const OWNER_KEY = 'brew_session_v1'
const route = 'pages/brew/brew'

export function openBrew() {
  const pages = getCurrentPages()
  const i = pages.map(p => p.route).lastIndexOf(route)
  if (i < 0) uni.navigateTo({ url: '/' + route })
  else if (i < pages.length - 1) uni.navigateBack({ delta: pages.length - 1 - i })
}

function confirmSwitch(name) {
  return new Promise(resolve => uni.showModal({
    title: '切换冲泡计时',
    content: '切换将结束「' + name + '」并清除本次冲泡记录，是否继续？',
    confirmText: '确认切换',
    success: res => resolve(res.confirm),
    fail: () => resolve(false)
  }))
}

// H5 同源标签页的读、校验、写回必须在同一把锁内完成。
// 不支持 Web Locks 的浏览器使用 IndexedDB 同一对象仓库的读写事务串行执行。
function exclusive(job) {
  if (window.navigator?.locks?.request) return window.navigator.locks.request(KEY, job)
  return new Promise((resolve, reject) => {
    const request = window.indexedDB.open(KEY, 1)
    request.onupgradeneeded = () => request.result.createObjectStore('mutex')
    request.onerror = () => reject(request.error)
    request.onsuccess = () => {
      const db = request.result
      const tx = db.transaction('mutex', 'readwrite')
      let result
      tx.oncomplete = () => { db.close(); resolve(result) }
      tx.onabort = () => { db.close(); reject(tx.error) }
      tx.objectStore('mutex').get('lock').onsuccess = () => {
        try { result = job() } catch (error) { tx.abort(); reject(error) }
      }
    }
  })
}

function notify() {
  try { uni.vibrateShort?.({ type: 'medium', fail() {} }) } catch {}
  uni.showToast({ title: '茶已泡好，可以出汤了', icon: 'none', duration: 2500 })
}

export const useBrewTimer = defineStore('brewTimer', () => {
  const task = ref(null)
  const draft = ref(seed())
  const status = computed(() => task.value?.status || 'IDLE')
  let ticker = null
  let owner = ''
  let visible = false
  let shared = false
  let revision = ''
  let stale = false
  let warned = false
  // #ifdef H5
  shared = typeof window !== 'undefined' && typeof document !== 'undefined'
  // #endif
  let version = 0
  let switching = false

  function stop() {
    if (ticker !== null) clearInterval(ticker)
    ticker = null
  }

  function save(now = Date.now()) {
    try {
      revision = task.value ? createOperationId('rev') : ''
      if (task.value) uni.setStorageSync(KEY, JSON.parse(JSON.stringify({ owner, revision, savedAt: now, task: task.value })))
      else uni.removeStorageSync(KEY)
    } catch {
      try { uni.removeStorageSync(KEY) } catch {}
      uni.showToast({ title: '本地存储不可用，计时仅本次有效', icon: 'none' })
    }
  }

  function foreground() {
    return visible && (!shared || !document.hidden)
  }

  function sync(now = Date.now()) {
    const t = task.value
    if (!t) return
    if (t.status === 'RUNNING') {
      t.remainingSeconds = calculateRemaining(t.endTime, now)
      if (t.remainingSeconds) return
      stop()
      t.status = 'FINISHED'
      t.endTime = 0
      t.rounds.push({ round: t.currentRound, temperature: t.temperature, seconds: t.totalSeconds })
      t.pendingNotice = true
      version++
      save(now)
    }
    if (foreground() && t.status === 'FINISHED' && t.pendingNotice === true) {
      try {
        notify()
        t.pendingNotice = false
        save(now)
      } catch {
        // 交给下次前台同步重试。
      }
    }
  }

  function schedule() {
    if (!foreground() || status.value !== 'RUNNING') return stop()
    if (ticker === null) ticker = setInterval(() => {
      const t = task.value
      if (!foreground() || !t || t.status !== 'RUNNING') return stop()
      if (Date.now() >= t.endTime) transact(() => sync())
      else t.remainingSeconds = calculateRemaining(t.endTime)
    }, 250)
  }

  function reloadTask() {
    const cache = uni.getStorageSync(KEY)
    if (cache && revision && revision === cache.revision && cache.owner === owner) return
    if (!cache && !task.value) return
    version++
    task.value = restore(cache, owner)
    revision = task.value ? cache.revision || '' : ''
    if (cache && !task.value) save()
  }

  function detach() {
    stop()
    stale = true
    version++
    task.value = null
    draft.value = seed()
  }

  function transact(job, initial = false) {
    if (!shared) return job()
    return exclusive(() => {
      if (!matchesStoredSession() ||
          (!initial && (stale || owner !== uni.getStorageSync(OWNER_KEY)))) {
        detach()
        return false
      }
      if (!initial) reloadTask()
      const result = job()
      schedule()
      return result
    }).catch(() => {
      stop()
      if (!warned) uni.showToast({ title: '无法同步冲泡状态，请检查浏览器存储权限', icon: 'none' })
      warned = true
      return false
    })
  }

  function show() {
    visible = true
    return transact(() => { sync(); schedule() })
  }

  function hide() {
    visible = false
    version++
    stop()
    return transact(() => {
      if (!task.value || visible) return
      const now = Date.now()
      sync(now)
      save(now)
    })
  }

  function externalChange(event) {
    if (event.key === null || [KEY, OWNER_KEY, 'token'].includes(event.key)) {
      transact(() => sync())
    }
  }
  onScopeDispose(stop)
  if (shared) {
    window.addEventListener('storage', externalChange)
    onScopeDispose(() => window.removeEventListener('storage', externalChange))
  }

  function end() {
    version++
    stop()
    task.value = null
    draft.value = seed()
    save()
  }

  // 会话标记不包含用户凭证。登录、注销及会话失效均轮换。
  function init(changed = false) {
    if (changed) detach()
    // 同一轮登录事件先更新内存，再由 auth-session 写回本地凭证。
    return transact(() => initialize(changed), true)
  }

  function initialize(changed) {
    stale = false
    if (changed) end()
    const prefix = hasAuthToken() ? 'member_' : 'guest_'
    try {
      const old = uni.getStorageSync(OWNER_KEY)
      owner = !changed && typeof old === 'string' && old.startsWith(prefix) ? old : createOperationId(prefix)
      uni.setStorageSync(OWNER_KEY, owner)
      if (!changed) {
        const cache = uni.getStorageSync(KEY)
        task.value = restore(cache, owner)
        revision = task.value ? cache.revision || '' : ''
        if (cache && !task.value) save()
      }
    } catch {
      owner = createOperationId(prefix)
      task.value = null
      try { uni.removeStorageSync(KEY) } catch {}
    }
    stop()
    // 冷启动只恢复快照，等待 App.onShow 后再发出提醒。
  }

  function run(ms) {
    const t = task.value
    const now = Date.now()
    Object.assign(t, { status: 'RUNNING', endTime: now + ms, pausedMs: 0, remainingSeconds: Math.ceil(ms / 1000) })
    version++
    save(now)
    schedule()
  }

  // 推荐和收藏先打开可编辑表单。AI 卡片及手动表单直接启动。
  async function startBrewTask(tea = {}, direct = false) {
    if (!foreground() || switching) return false
    const input = seed(tea)
    if (direct && (!input.teaName || !isValidBrewTime(Number(tea.baseSeconds ?? tea.brewTime)) ||
        !incrementOK(input.incrementSeconds))) return false
    switching = true
    try {
      const result = await transact(() => {
        if (!foreground()) return false
        sync()
        const current = task.value
        if (!current) return begin(input, direct)
        if (!input.teaName || sameTea(current, input)) {
          if (direct && current.status === 'IDLE') run(current.totalSeconds * 1000)
          else openBrew()
          return true
        }
        return { name: current.teaName, before: version }
      })
      if (!result || result === true) return result
      // 等用户确认时释放跨标签页锁，确认后重新核对快照。
      if (!await confirmSwitch(result.name)) return false
      return await transact(() => {
        if (!foreground() || result.before !== version) return false
        end()
        return begin(input, direct)
      })
    } catch { return false }
    finally { switching = false }
  }

  function begin(input, direct) {
    if (!direct) {
      draft.value = input
      openBrew()
      return true
    }
    task.value = { ...input, taskId: createOperationId('brew'), currentRound: 1,
      rounds: [], totalSeconds: input.baseSeconds }
    run(input.baseSeconds * 1000)
    return true
  }

  function pause() {
    const now = Date.now()
    sync(now)
    if (!visible || status.value !== 'RUNNING') return
    const t = task.value
    stop()
    Object.assign(t, { status: 'PAUSED', pausedMs: t.endTime - now, endTime: 0 })
    version++
    save(now)
  }

  function resume() {
    if (visible && status.value === 'PAUSED') run(task.value.pausedMs)
  }

  function reset() {
    sync()
    const t = task.value
    if (!t || t.status === 'FINISHED') return
    stop()
    const seconds = suggested(t)
    Object.assign(t, { status: 'IDLE', totalSeconds: seconds, remainingSeconds: seconds, pausedMs: 0, endTime: 0 })
    version++
    save()
  }

  function next() {
    const t = task.value
    if (!visible || t?.status !== 'FINISHED') return
    t.currentRound++
    t.totalSeconds = suggested(t)
    run(t.totalSeconds * 1000)
  }

  function adjust(delta) {
    const now = Date.now()
    sync(now)
    const t = task.value
    if (!visible || !t || t.status === 'FINISHED' || ![10, -10].includes(delta)) return
    const change = clamp(t.totalSeconds + delta) - t.totalSeconds
    t.totalSeconds += change
    if (t.status === 'IDLE') t.remainingSeconds = t.totalSeconds
    else if (t.status === 'RUNNING') t.endTime += change * 1000
    else {
      t.pausedMs += change * 1000
      if (t.pausedMs <= 0) Object.assign(t, { status: 'RUNNING', endTime: now, pausedMs: 0 })
      else t.remainingSeconds = Math.ceil(t.pausedMs / 1000)
    }
    version++
    sync(now)
    if (status.value !== 'FINISHED') save(now)
  }

  function setIncrement(n) {
    const now = Date.now()
    sync(now)
    if (!incrementOK(n) || !task.value) return
    task.value.incrementSeconds = n
    version++
    save(now)
  }

  function action(fn) {
    return (...args) => {
      const id = task.value?.taskId
      const round = task.value?.currentRound
      return transact(() => {
        if (!foreground() || !id || task.value?.taskId !== id || task.value.currentRound !== round) return false
        return fn(...args)
      })
    }
  }

  return { task, draft, status, init, show, hide, startBrewTask,
    sync: () => transact(() => sync()), end: action(end), pause: action(pause), resume: action(resume),
    reset: action(reset), next: action(next), adjust: action(adjust), setIncrement: action(setIncrement) }
})

export function startBrewTask(tea, direct = false) {
  return useBrewTimer().startBrewTask(tea, direct)
}
