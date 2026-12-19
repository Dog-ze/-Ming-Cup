import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { ref, watch } from 'vue'

const code = (await readFile(new URL('../src/composables/useTeaRecommendFeedback.js', import.meta.url), 'utf8'))
  .replace(/^import .*$/gm, '').replace(/^export /gm, '')
const deferred = () => { let resolve; const promise = new Promise(r => { resolve = r }); return { promise, resolve } }
function context(rows = [{ teaId: 1 }, { teaId: 1 }, { teaId: 2 }]) {
  const ctx = { ref, watch, rows, authSessionVersion: ref(1), authToken: ref('token'), onScopeDispose() {},
    uni: { showToast() {} }, fetchFeedbackStatus: async () => [], saveFeedback: async (_, value) => value, removeFeedback: async () => 0 }
  return ctx
}
const mount = ctx => runInNewContext(code + '\nuseTeaRecommendFeedback(() => rows)', ctx)

test('反馈去重、切换和取消，共享茶叶状态', async () => {
  const ctx = context()
  const requests = []
  ctx.fetchFeedbackStatus = async ids => { requests.push(Array.from(ids)); return [] }
  const s = mount(ctx)
  await s.loadFeedbackStatus()
  assert.deepEqual(requests.at(-1), [1, 2])
  await s.toggleFeedback(1, 1)
  assert.equal(s.getFeedback(1), 1)
  await s.toggleFeedback(1, -1)
  assert.equal(s.getFeedback(1), -1)
  await s.toggleFeedback(1, -1)
  assert.equal(s.getFeedback(1), 0)
})

test('保存期间禁止重复写入，旧账号响应不污染新账号', async () => {
  const ctx = context()
  const pending = deferred()
  let saves = 0
  ctx.saveFeedback = () => { saves++; return pending.promise }
  const s = mount(ctx)
  await s.loadFeedbackStatus()
  const saving = s.toggleFeedback(1, 1)
  assert.equal(s.pendingFeedbackId.value, 1)
  await s.toggleFeedback(1, -1)
  assert.equal(saves, 1)
  ctx.authSessionVersion.value++
  pending.resolve(1)
  await saving
  assert.equal(s.pendingFeedbackId.value, null)
  assert.equal(s.getFeedback(1), 0)
  assert.equal(s.feedbackReady.value, false)
})

test('加载失败不当作无反馈；分批状态查询最多50条', async () => {
  const ctx = context(Array.from({ length: 51 }, (_, i) => ({ teaId: i + 1 })))
  const sizes = []
  ctx.fetchFeedbackStatus = async ids => { sizes.push(ids.length); return [] }
  const s = mount(ctx)
  await s.loadFeedbackStatus()
  assert.deepEqual(sizes.slice(-2), [50, 1])
  ctx.fetchFeedbackStatus = async () => { throw new Error('network') }
  await s.loadFeedbackStatus()
  assert.equal(s.feedbackReady.value, false)
})
