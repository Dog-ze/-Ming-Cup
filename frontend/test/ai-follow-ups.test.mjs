import test from 'node:test'
import assert from 'node:assert/strict'
import { normalizeFollowUps, appendFollowUp } from '../src/utils/ai-follow-ups.mjs'

const item = { label: '可以泡几次？', question: '西湖龙井可以泡几次？' }

test('空数据及旧接口返回空列表', () => {
  for (const input of [null, undefined, {}, '茶', []]) assert.deepEqual(normalizeFollowUps(input), [])
})

test('仅保留有效的标题和问题，忽略多余字段', () => {
  const values = [null, {}, { label: 123, question: '茶' }, { ...item, label: ' ' },
    { ...item, question: '茶\n叶' }, { ...item, label: '茶'.repeat(31) },
    { ...item, question: '茶'.repeat(1001) }, { ...item, extra: true }]
  assert.deepEqual(normalizeFollowUps(values), [item])
})

test('去重后按原顺序最多展示三项', () => {
  const items = [item, { ...item, label: '重复问题' }, { ...item, question: '重复标题' },
    ...[1, 2, 3].map(n => ({ label: '标题' + n, question: '问题' + n }))]
  assert.deepEqual(normalizeFollowUps(items).map(v => v.label), [item.label, '标题1', '标题2'])
})

test('不覆盖草稿，不产生多余换行，拒绝重复行', () => {
  assert.equal(appendFollowUp('  ', item.question).value, item.question)
  const draft = '清淡\n'
  assert.equal(appendFollowUp(draft, item.question).value, draft + item.question)
  assert.equal(appendFollowUp(draft + item.question, item.question).reason, 'DUPLICATE')
})

test('长度上限包含换行符，异常输入不改变草稿', () => {
  assert.equal(appendFollowUp('茶'.repeat(998), '问').value.length, 1000)
  const draft = '茶'.repeat(999)
  assert.deepEqual(appendFollowUp(draft, '问'), { success: false, reason: 'TOO_LONG', value: draft })
  for (const value of ['', null, 2, '\n', '茶\r叶']) {
    assert.deepEqual(appendFollowUp(draft, value), { success: false, reason: 'INVALID', value: draft })
  }
})
