import { reactive } from 'vue'

export const BREW_TIMER_KEY = 'ai-brew-timer'
const MAX_SECONDS = 86400
const STEP_SECONDS = 10

export function isValidBrewTime(seconds) {
  return Number.isSafeInteger(seconds) && seconds > 0 && seconds <= MAX_SECONDS
}

export function formatBrewTime(seconds) {
  const value = Number.isFinite(seconds) ? Math.max(0, Math.ceil(seconds)) : 0
  return String(Math.floor(value / 60)).padStart(2, '0') + ':' +
    String(value % 60).padStart(2, '0')
}

export function calculateRemaining(endTime, now = Date.now()) {
  return Math.max(0, Math.ceil((endTime - now) / 1000))
}

function notifyFinished() {
  try {
    uni.vibrateShort?.({ type: 'medium', fail() {} })
  } catch {
    // 部分设备不支持振动。
  }
  try {
    uni.showToast({ title: '茶已泡好，可以出汤了', icon: 'none', duration: 2500 })
  } catch {
    // 卡片仍会显示完成状态。
  }
}

function askSwitch(teaName) {
  return new Promise(resolve => {
    uni.showModal({
      title: '切换冲泡计时',
      content: '当前正在为' + teaName + '计时，是否结束当前计时并切换？',
      confirmText: '确认切换',
      cancelText: '取消',
      success: result => resolve(Boolean(result.confirm)),
      fail: () => resolve(false)
    })
  })
}

/** 每个问茶页面只有一个实例，以实际结束时间为准。 */
export function useBrewTimer(options = {}) {
  const now = options.now || (() => Date.now())
  const notify = options.notify || notifyFinished
  const confirmSwitch = options.confirmSwitch || askSwitch
  const state = reactive({
    messageId: null, teaName: '', defaultSeconds: 0, totalSeconds: 0,
    remaining: 0, endTime: 0, status: 'idle'
  })
  let intervalId = null
  let visible = true
  let destroyed = false
  let switching = false
  let version = 0
  let pausedMilliseconds = 0

  function clearTicker() {
    if (intervalId !== null) {
      clearInterval(intervalId)
      intervalId = null
    }
  }

  function finish() {
    if (state.status !== 'running') return
    clearTicker()
    state.remaining = 0
    state.endTime = 0
    state.status = 'finished'
    pausedMilliseconds = 0
    if (visible && !destroyed) notify()
  }

  function sync() {
    if (destroyed || !visible || state.status !== 'running') return
    state.remaining = calculateRemaining(state.endTime, now())
    if (state.remaining <= 0) finish()
  }

  function startTicker() {
    clearTicker()
    if (destroyed || !visible || state.status !== 'running') return
    sync()
    if (state.status === 'running') intervalId = setInterval(sync, 250)
  }

  async function start(messageId, teaName, defaultSeconds, selectedSeconds = defaultSeconds) {
    if (destroyed || !visible || switching || messageId == null ||
        typeof teaName !== 'string' || !teaName.trim() ||
        !isValidBrewTime(defaultSeconds) || !isValidBrewTime(selectedSeconds)) return false

    sync()
    const active = state.status === 'running' || state.status === 'paused'
    if (active && state.messageId === messageId) return false
    if (active) {
      switching = true
      const currentVersion = version
      let confirmed = false
      try {
        confirmed = await confirmSwitch(state.teaName)
      } catch {
        // 弹窗失败时保留当前任务。
      } finally {
        switching = false
      }
      if (!confirmed || destroyed || !visible || currentVersion !== version) return false
    }

    clearTicker()
    version++
    Object.assign(state, {
      messageId, teaName: teaName.trim(), defaultSeconds,
      totalSeconds: selectedSeconds, remaining: selectedSeconds,
      endTime: now() + selectedSeconds * 1000, status: 'running'
    })
    pausedMilliseconds = 0
    startTicker()
    return true
  }

  function pause(messageId) {
    if (destroyed || !visible || state.messageId !== messageId || state.status !== 'running') return
    sync()
    if (state.status !== 'running') return
    pausedMilliseconds = Math.max(0, state.endTime - now())
    if (pausedMilliseconds <= 0) {
      finish()
      return
    }
    clearTicker()
    state.remaining = Math.ceil(pausedMilliseconds / 1000)
    state.endTime = 0
    state.status = 'paused'
    version++
  }

  function resume(messageId) {
    if (destroyed || !visible || state.messageId !== messageId ||
        state.status !== 'paused' || pausedMilliseconds <= 0) return
    state.endTime = now() + pausedMilliseconds
    state.status = 'running'
    version++
    startTicker()
  }

  function clear() {
    clearTicker()
    version++
    pausedMilliseconds = 0
    Object.assign(state, {
      messageId: null, teaName: '', defaultSeconds: 0, totalSeconds: 0,
      remaining: 0, endTime: 0, status: 'idle'
    })
  }

  function reset(messageId) {
    if (state.messageId === messageId) clear()
  }

  function adjust(seconds, direction) {
    if (!isValidBrewTime(seconds)) return seconds
    if (direction === 1) return Math.min(MAX_SECONDS, seconds + STEP_SECONDS)
    if (direction === -1) return Math.max(1, seconds - STEP_SECONDS)
    return seconds
  }

  function hide() {
    visible = false
    version++
    clearTicker()
  }

  function show() {
    if (destroyed) return
    visible = true
    startTicker()
  }

  function destroy() {
    destroyed = true
    visible = false
    clear()
  }

  return { state, start, pause, resume, clear, reset, adjust, sync, hide, show, destroy }
}
