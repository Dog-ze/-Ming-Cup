import test from 'node:test'
import assert from 'node:assert/strict'
import { createSseParser } from '../src/utils/sse.mjs'

test('SSE 解析器可跨数据块还原 delta 和 done 事件', () => {
  const events = []
  const parser = createSseParser((event) => events.push(event))

  parser.push('event: delta\ndata: {"content":"建议')
  parser.push('"}\n\nevent: delta\ndata: {"content":"喝铁观音"}\n\nevent: done\ndata: {}\n\n')

  assert.deepEqual(events, [
    { event: 'delta', data: { content: '建议' } },
    { event: 'delta', data: { content: '喝铁观音' } },
    { event: 'done', data: {} }
  ])
})

test('任意切分位置、逐字符与混合换行均可还原全部事件', () => {
  const expected = [
    { event: 'delta', data: { content: '龙井茶🍵' } },
    { event: 'done', data: { sources: ['TEA_CATALOG'] } }
  ]
  for (const [a,b] of [['\r\n','\r\n'], ['\n','\n'], ['\r','\r'], ['\r\n','\n']]) {
    const wire = 'event:delta'+a+'data:{"content":"龙井茶🍵"}'+a+a+
      'event:done'+b+'data:{"sources":["TEA_CATALOG"]}'+b+b
    for (let i = 0; i <= wire.length; i++) {
      const events = []
      const parser = createSseParser(e => events.push(e))
      parser.push(wire.slice(0,i))
      parser.push(wire.slice(i))
      parser.finish()
      assert.deepEqual(events, expected, 'split '+i)
    }
    const events = []
    const parser = createSseParser(e => events.push(e))
    for (let i=0;i<wire.length;i++) parser.push(wire[i])
    parser.finish()
    assert.deepEqual(events, expected)
  }
})

test('BOM、心跳、多个 data 行、缺少最后空行均正常处理', () => {
  const events = []
  const parser = createSseParser(e => events.push(e))
  parser.push('\uFEFF:heartbeat\r\n\r\nevent:done\r\ndata: {\r\ndata: "ok":true\r\ndata: }')
  parser.finish()
  parser.finish()
  parser.push('event:done\ndata:{}\n\n')
  assert.deepEqual(events, [{event:'done', data:{ok:true}}])
})

test('损坏 JSON 停止解析并抛错，不能继续触发 done', () => {
  const events = []
  const parser = createSseParser(e => events.push(e))
  assert.throws(() => parser.push('event:delta\ndata:{bad}\n\nevent:done\ndata:{}\n\n'), SyntaxError)
  parser.finish()
  assert.deepEqual(events, [])
})

test('业务回调异常原样抛出，不能误报 JSON 解析错误', () => {
  const error = new Error('callback')
  const parser = createSseParser(() => { throw error })
  assert.throws(() => parser.push('event:done\ndata:{}\n\n'), err => err === error)
})

test('终止回调返回 false 时忽略同一块中的重复 done', () => {
  const events = []
  const parser = createSseParser(e => { events.push(e); return false })
  parser.push('event:done\ndata:{}\n\nevent:done\ndata:{bad}\n\n')
  parser.finish()
  assert.equal(events.length, 1)
})
