/**
 * 解析 SSE 文本流。UTF-8 字节由调用方使用流式 TextDecoder 解码。
 * CR、LF、CRLF 都是换行符；CRLF 即使横跨两个数据块也只算一次。
 * onEvent 可返回 false，通知解析器在终止事件处停止。
 */
export function createSseParser(onEvent) {
  let line = ''
  let eventName = ''
  let dataLines = []
  let skipLF = false
  let atStart = true
  let closed = false

  function dispatch() {
    const event = eventName || 'message'
    const dataText = dataLines.join('\n')
    const hasData = dataLines.length > 0
    eventName = ''
    dataLines = []
    if (!hasData) return

    let data
    try {
      data = JSON.parse(dataText)
    } catch {
      closed = true
      throw new SyntaxError('Invalid SSE JSON')
    }

    // 回调异常向上传递，由请求层区分业务回调错误与 JSON 错误。
    try {
      if (onEvent({ event, data }) === false) closed = true
    } catch (error) {
      closed = true
      throw error
    }
  }

  function endLine() {
    const value = line
    line = ''
    if (value === '') {
      dispatch()
      return
    }
    if (value.startsWith(':')) return // SSE 心跳注释
    const colon = value.indexOf(':')
    const field = colon < 0 ? value : value.slice(0, colon)
    let content = colon < 0 ? '' : value.slice(colon + 1)
    if (content.startsWith(' ')) content = content.slice(1)
    if (field === 'event') eventName = content
    if (field === 'data') dataLines.push(content)
  }

  return {
    push(chunk) {
      if (closed || chunk == null) return
      for (const char of String(chunk)) {
        if (closed) return
        if (atStart) {
          atStart = false
          if (char === '\uFEFF') continue
        }
        if (skipLF) {
          skipLF = false
          if (char === '\n') continue
        }
        if (char === '\r') {
          skipLF = true
          endLine()
        } else if (char === '\n') {
          endLine()
        } else {
          line += char
        }
      }
    },

    finish() {
      if (closed) return
      // 兼容连接正常结束时缺少最后空行的事件。
      if (line !== '') endLine()
      if (!closed) dispatch()
      closed = true
    }
  }
}
