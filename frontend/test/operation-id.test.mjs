import test from 'node:test'
import assert from 'node:assert/strict'
import { createOperationId } from '../src/utils/operation-id.mjs'

test('每次操作生成可安全传给后端的不同请求标识', () => {
  const first = createOperationId('chat')
  const second = createOperationId('chat')

  assert.match(first, /^chat_[A-Za-z0-9_-]+$/)
  assert.match(second, /^chat_[A-Za-z0-9_-]+$/)
  assert.notEqual(first, second)
})

test('品茶记录新建使用 record 前缀，并满足后端 8 到 64 位及字符集约束', () => {
  const ids = Array.from({ length: 100 }, () => createOperationId('record'))

  for (const id of ids) {
    assert.match(id, /^record_[A-Za-z0-9_-]+$/)
    assert.match(id, /^[A-Za-z0-9_-]{8,64}$/)
    assert.ok(id.length <= 64)
  }
  assert.equal(new Set(ids).size, ids.length)
})
