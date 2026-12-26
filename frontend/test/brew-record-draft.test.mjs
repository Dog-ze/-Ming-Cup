import assert from 'node:assert/strict'
import test from 'node:test'
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { computed, effectScope, reactive, ref, watch } from 'vue'
import { createPinia } from 'pinia'
import { useBrewTimer } from '../src/store/brewTimer.js'
import * as auth from '../src/utils/auth-session.js'
import * as snapshots from '../src/utils/brew-record-draft.mjs'
import { recordDraft, KEY as TIMER_KEY } from '../src/utils/brew-timer.mjs'
import { parseOptionalPrice } from '../src/utils/price.mjs'
import { createOperationId } from '../src/utils/operation-id.mjs'

const script = readFileSync(new URL('../src/pages/record/edit.vue', import.meta.url), 'utf8')
  .split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
const draftKey = 'brew_record_draft_v1'
let boots = 0

async function arrange(ctx) {
  const storage = new Map()
  globalThis.uni = {
    getStorageSync: key => structuredClone(storage.get(key)),
    setStorageSync: (key, value) => storage.set(key, structuredClone(value)),
    removeStorageSync: key => storage.delete(key),
    showToast() {}
  }
  auth.clearAuthToken()
  const timer = useBrewTimer(createPinia())
  timer.init()
  timer.show()
  const stopWatch = watch(auth.authSessionVersion, () => timer.init(true), { flush: 'sync' })
  ctx.after(() => { stopWatch(); timer.$dispose(); auth.clearAuthToken() })
  await timer.startBrewTask({ name: '验收龙井', category: '绿茶', brewTemp: 85, brewTime: 30 }, true)
  const endTime = timer.task.endTime
  ctx.mock.method(Date, 'now', () => endTime)
  timer.sync()
  assert.equal(timer.status, 'FINISHED')
  const route = { source: 'brew', taskId: timer.task.taskId }
  async function mount({ session = auth, task = timer, params = route, createRecord = async () => {} } = {}) {
    const scope = effectScope()
    let load, unload
    const page = scope.run(() => runInNewContext(script + '\n;({ form, expired, fromBrew, operationId, submit, submitted })', {
      ref, reactive, computed, watch, uni, ...session, ...snapshots, recordDraft, parseOptionalPrice, createOperationId,
      useUserStore: () => ({ get isLoggedIn() { return session.hasAuthToken() } }),
      useBrewTimer: () => task, onLoad(cb) { load = cb }, onUnmounted(cb) { unload = cb },
      createRecord, toStoredImageUrl: url => url,
      getRecord: async () => ({ teaName: '历史茶记', images: [] })
    }))
    page.close = () => { unload(); scope.stop() }
    ctx.after(page.close)
    await load(params)
    return page
  }
  const coldStart = () => import('../src/utils/auth-session.js?draft-reload=' + ++boots)
  return { route, mount, storage, coldStart }
}

test('游客首次登录后，重开原地址能恢复已编辑的草稿及防重提交标识', async ctx => {
  const { mount, storage, coldStart, route } = await arrange(ctx)
  const original = await mount()
  original.form.comment += '\n登录前先记下茶香'
  assert.equal(storage.has(draftKey), false)
  auth.setAuthToken('account-a')
  assert.equal(storage.has(TIMER_KEY), false)
  assert.equal(original.form.teaName, '验收龙井')
  original.form.rating = 4
  original.form.images.push('/uploads/fixture.png')
  original.operationId.value = 'record_same_operation'
  original.close()

  const session = await coldStart()
  const restored = await mount({ session, task: { task: null } })
  assert.equal(restored.fromBrew.value, true)
  assert.equal(restored.form.brewTemp, '85')
  assert.equal(restored.form.category, '绿茶')
  assert.equal(restored.form.comment, '本次共冲泡1次\n第一泡30秒\n登录前先记下茶香')
  assert.equal(restored.form.rating, 4)
  assert.equal(restored.form.images[0], '/uploads/fixture.png')
  assert.equal(restored.operationId.value, 'record_same_operation')
  assert.equal(JSON.stringify(storage.get(draftKey)).includes('account-a'), false)
  const other = await mount({ session, params: { ...route, taskId: 'another-task' } })
  assert.match(other.expired.value, /草稿已失效/)
  const history = await mount({ session, params: { ...route, id: '5' } })
  assert.equal(history.form.teaName, '历史茶记')
})

test('退出、直接换号及同凭证重登均无法恢复旧草稿', async ctx => {
  const { mount, storage, coldStart } = await arrange(ctx)
  const original = await mount()
  auth.setAuthToken('account-a')
  const initialDraft = structuredClone(storage.get(draftKey))
  assert.ok(initialDraft)
  auth.clearAuthToken()
  assert.match(original.expired.value, /登录状态已变化/)
  assert.equal(original.form.teaName, '')
  assert.equal(storage.has(draftKey), false)
  storage.set(draftKey, initialDraft)
  assert.match((await mount()).expired.value, /草稿已失效/)
  for (const token of ['account-b', 'account-a', 'account-a']) {
    auth.setAuthToken(token)
    assert.equal(storage.has(draftKey), false)
    storage.set(draftKey, initialDraft)
    const page = await mount({ session: await coldStart() })
    assert.match(page.expired.value, /草稿已失效/)
    assert.equal(page.form.comment, '')
  }
})

test('保存失败保留草稿，保存成功后原地址不能再次提交相同草稿', async ctx => {
  const { mount, storage, coldStart } = await arrange(ctx)
  const original = await mount({ createRecord: async () => { throw Error('连接中断') } })
  auth.setAuthToken('account-a')
  original.form.rating = 5
  original.form.acquisitionMethod = '其他'
  await original.submit()
  const operationId = original.operationId.value
  assert.ok(operationId)
  assert.equal(storage.get(draftKey).operationId, operationId)
  original.close()
  const session = await coldStart()
  let calls = 0
  const restored = await mount({ session, createRecord: async payload => {
    assert.equal(payload.operationId, operationId)
    calls++
  } })
  await restored.submit()
  await restored.submit()
  assert.equal(calls, 1)
  assert.equal(restored.submitted.value, true)
  assert.equal(storage.has(draftKey), false)
  assert.match((await mount({ session })).expired.value, /草稿已失效/)
})

test('登录中的旧标签页遇到其他标签页换号时立即拒绝旧草稿提交', async ctx => {
  const { mount, storage, coldStart } = await arrange(ctx)
  let submitted = 0
  const original = await mount({ createRecord: async () => { submitted++ } })
  auth.setAuthToken('account-a')
  original.form.rating = 4
  original.form.acquisitionMethod = '其他'
  const oldDraft = structuredClone(storage.get(draftKey))
  const otherTab = await coldStart()
  otherTab.setAuthToken('account-b')
  assert.equal(storage.has(draftKey), false)
  // 模拟 storage 事件尚未送达，旧页直接尝试保存。
  await original.submit()
  assert.match(original.expired.value, /登录状态已变化/)
  assert.equal(original.form.teaName, '')
  assert.equal(submitted, 0)
  storage.set(draftKey, oldDraft)
  assert.match((await mount({ session: otherTab })).expired.value, /草稿已失效/)
})
