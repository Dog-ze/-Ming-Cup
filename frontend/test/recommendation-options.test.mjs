import test from 'node:test'
import assert from 'node:assert/strict'
import { appendFollowUp, normalizeFollowUps } from '../src/utils/ai-follow-ups.mjs'
test('单选替换，不串联，不覆盖手写草稿',()=>{
  const items = ['允许推荐已收藏茶叶','改为适中口味','尝试其他茶类','允许重复推荐']
    .map(label=>({label, question:'调整推荐：'+label}))
  assert.deepEqual(normalizeFollowUps(items),items)
  assert.equal(appendFollowUp(items[0].question,items[1].question).value,items[1].question)
  assert.equal(appendFollowUp('草稿',items[0].question).value,'草稿')
  assert.equal(appendFollowUp(items[0].question,'其他问题').success,false)
})

