import test from 'node:test'
import assert from 'node:assert/strict'
import { useBrewTimer, formatBrewTime, calculateRemaining, isValidBrewTime } from '../src/pages/ai-chat/useBrewTimer.js'

function setup(t, confirmSwitch = async () => true) {
  let now = 100000
  let notifications = 0
  let confirmations = 0
  const timer = useBrewTimer({
    now: () => now,
    notify: () => notifications++,
    confirmSwitch: name => { confirmations++; return confirmSwitch(name) }
  })
  t.after(() => timer.destroy())
  return {
    timer,
    advance(ms) { now += ms; timer.sync() },
    notifications: () => notifications,
    confirmations: () => confirmations
  }
}

test('倒计时格式、时间计算与有效性校验', () => {
  assert.equal(formatBrewTime(90), '01:30')
  assert.equal(formatBrewTime(5), '00:05')
  assert.equal(formatBrewTime(-1), '00:00')
  assert.equal(calculateRemaining(190000, 160001), 30)
  assert.equal(calculateRemaining(190000, 200000), 0)
  for (const time of [null, undefined, 0, -5, 1.5, '90', NaN, Infinity, 86401]) {
    assert.equal(isValidBrewTime(time), false)
  }
  assert.equal(isValidBrewTime(86400), true)
})

test('正常启动，按实际时间倒计时', async t => {
  const { timer, advance } = setup(t)
  assert.equal(await timer.start(1, '西湖龙井', 90), true)
  assert.equal(timer.state.remaining, 90)
  assert.equal(timer.state.status, 'running')
  advance(30000)
  assert.equal(timer.state.remaining, 60)
})

test('暂停和继续保留毫秒精度，不重复增加时间', async t => {
  const { timer, advance } = setup(t)
  await timer.start(1, '西湖龙井', 90)
  advance(30500)
  timer.pause(1)
  advance(20000)
  assert.equal(timer.state.status, 'paused')
  assert.equal(timer.state.remaining, 60)
  timer.resume(1)
  advance(59499)
  assert.equal(timer.state.remaining, 1)
  advance(1)
  assert.equal(timer.state.status, 'finished')
})

test('重置后清除计时任务，再次开始使用默认时间', async t => {
  const { timer, advance } = setup(t)
  await timer.start(1, '龙井', 90, 110)
  advance(30000)
  timer.reset(1)
  assert.equal(timer.state.status, 'idle')
  assert.equal(timer.state.messageId, null)
  assert.equal(timer.state.remaining, 0)
  await timer.start(1, '龙井', 90)
  assert.equal(timer.state.remaining, 90)
})

test('调整时间时限制范围，不改动默认值', async t => {
  const { timer } = setup(t)
  assert.equal(timer.adjust(90, 1), 100)
  assert.equal(timer.adjust(90, -1), 80)
  assert.equal(timer.adjust(5, -1), 1)
  assert.equal(timer.adjust(86400, 1), 86400)
  await timer.start(1, '龙井', 90, 120)
  assert.equal(timer.state.defaultSeconds, 90)
  assert.equal(timer.state.totalSeconds, 120)
  assert.equal(timer.state.remaining, 120)
})

test('完成时只提醒一次，支持重新计时', async t => {
  const { timer, advance, notifications } = setup(t)
  await timer.start(1, '龙井', 90)
  advance(90000)
  assert.equal(timer.state.status, 'finished')
  assert.equal(timer.state.remaining, 0)
  advance(10000)
  timer.show()
  assert.equal(notifications(), 1)
  await timer.start(1, '龙井', 90)
  advance(90000)
  assert.equal(notifications(), 2)
})

test('取消切换保留原任务', async t => {
  const { timer, confirmations } = setup(t, async () => false)
  await timer.start(1, '龙井', 90)
  assert.equal(await timer.start(2, '铁观音', 120), false)
  assert.equal(confirmations(), 1)
  assert.equal(timer.state.messageId, 1)
})

test('确认切换后只有新卡片的任务运行，暂停任务也需确认', async t => {
  const { timer, advance, confirmations } = setup(t)
  await timer.start(1, '龙井', 90)
  timer.pause(1)
  assert.equal(await timer.start(2, '铁观音', 120), true)
  advance(20000)
  assert.equal(confirmations(), 1)
  assert.equal(timer.state.messageId, 2)
  assert.equal(timer.state.remaining, 100)
})

test('隐藏页面返回后正确恢复时间', async t => {
  const { timer, advance } = setup(t)
  await timer.start(1, '龙井', 90)
  advance(20000)
  timer.hide()
  advance(40000)
  assert.equal(timer.state.remaining, 70)
  timer.show()
  assert.equal(timer.state.remaining, 30)
})

test('后台计时结束在返回时补充提醒一次', async t => {
  const { timer, advance, notifications } = setup(t)
  await timer.start(1, '龙井', 90)
  timer.hide()
  advance(100000)
  assert.equal(notifications(), 0)
  timer.show()
  assert.equal(timer.state.status, 'finished')
  timer.show()
  assert.equal(notifications(), 1)
})

test('暂停后切换页面不会自动继续', async t => {
  const { timer, advance } = setup(t)
  await timer.start(1, '龙井', 90)
  timer.pause(1)
  timer.hide()
  advance(100000)
  timer.show()
  assert.equal(timer.state.status, 'paused')
  assert.equal(timer.state.remaining, 90)
})

test('拒绝重复启动及其他卡片操作', async t => {
  const { timer, advance } = setup(t)
  await timer.start(1, '龙井', 90)
  advance(20000)
  assert.equal(await timer.start(1, '龙井', 90), false)
  timer.pause(2)
  timer.reset(2)
  assert.equal(timer.state.status, 'running')
  assert.equal(timer.state.remaining, 70)
})

test('无效茶名、时间或消息编号不能启动', async t => {
  const { timer } = setup(t)
  for (const args of [[1, '', 90], [1, '龙井', 0], [1, '龙井', 90, NaN], [null, '龙井', 90], [1, 3, 90]]) {
    assert.equal(await timer.start(...args), false)
  }
  assert.equal(timer.state.status, 'idle')
})

test('切换弹窗失败时保留原任务', async t => {
  const { timer } = setup(t, async () => { throw new Error('modal failed') })
  await timer.start(1, '龙井', 90)
  assert.equal(await timer.start(2, '铁观音', 90), false)
  assert.equal(timer.state.messageId, 1)
})

test('等待确认期间不能重复发起切换，午夜清空后旧确认不能启动任务', async t => {
  let confirm
  const { timer } = setup(t, () => new Promise(resolve => { confirm = resolve }))
  await timer.start(1, '龙井', 90)
  const pending = timer.start(2, '铁观音', 120)
  assert.equal(await timer.start(3, '白茶', 60), false)
  timer.clear()
  confirm(true)
  assert.equal(await pending, false)
  assert.equal(timer.state.status, 'idle')
})

test('页面隐藏使尚未确认的切换失效', async t => {
  let confirm
  const { timer } = setup(t, () => new Promise(resolve => { confirm = resolve }))
  await timer.start(1, '龙井', 90)
  const pending = timer.start(2, '铁观音', 120)
  timer.hide()
  timer.show()
  confirm(true)
  assert.equal(await pending, false)
  assert.equal(timer.state.messageId, 1)
})

test('页面销毁清除任务和未完成确认，不产生提醒', async t => {
  let confirm
  const { timer, advance, notifications } = setup(t, () => new Promise(resolve => { confirm = resolve }))
  await timer.start(1, '龙井', 90)
  const pending = timer.start(2, '铁观音', 120)
  timer.destroy()
  confirm(true)
  assert.equal(await pending, false)
  advance(100000)
  assert.equal(notifications(), 0)
  assert.equal(timer.state.status, 'idle')
  assert.equal(await timer.start(2, '铁观音', 120), false)
})
