export function parseOptionalPrice(raw) {
  if (raw === null || raw === undefined) return { ok: true, value: null }
  const text = String(raw).trim()
  if (text === '') return { ok: true, value: null }
  if (/^-\d/.test(text)) return { ok: false, message: '价格不能小于 0' }

  const match = /^(\d+)(?:\.(\d{1,2}))?$/.exec(text)
  if (!match) return { ok: false, message: '请输入有效的价格，最多 8 位整数、2 位小数' }

  const integerPart = match[1].replace(/^0+/, '')
  if (integerPart.length > 8) return { ok: false, message: '价格最多 8 位整数' }

  return { ok: true, value: Number(text) }
}
