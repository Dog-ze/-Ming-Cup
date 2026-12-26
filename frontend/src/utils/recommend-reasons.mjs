const reasons = [
  ['POSITIVE_FEEDBACK', '感兴趣', '#ffecdc', '#924716'],
  ['FLAVOR_MATCH', '符合口味', '#e4f3e8', '#246248'],
  ['WEATHER_MATCH', '天气适宜', '#e5f1fa', '#335f80'],
  ['STRENGTH_MATCH', '浓度适宜', '#efe6de', '#775033'],
  ['PURPOSE_MATCH', '符合饮茶目的', '#faf0ce', '#745b20']
].map(([code, title, backgroundColor, color]) => ({ code, title, style: { backgroundColor, color } }))

const list = value => Array.isArray(value) ? value : []
const clean = value => typeof value === 'string' ? value.trim() : ''

export function describeTea(tea = {}) {
  const codes = new Set(list(tea.reasonTags))
  const tags = reasons.filter(item => codes.has(item.code))
  const details = tags.map(item => ({
    ...item,
    description: clean(list(tea.reasonDetails).find(d => d?.code === item.code)?.description)
  })).filter(item => item.description)
  const flavors = [...new Set(list(tea.flavorTags).map(clean).filter(Boolean))]
  const brew = []
  if (Number.isInteger(tea.brewTemp) && tea.brewTemp > 0 && tea.brewTemp <= 100) {
    brew.push('建议水温 ' + tea.brewTemp + '℃')
  }
  if (Number.isInteger(tea.brewTime) && tea.brewTime > 0) brew.push('浸泡 ' + tea.brewTime + ' 秒')
  return {
    tags: tags.slice(0, 3),
    details,
    flavors,
    category: clean(tea.category) || '分类待补充',
    name: clean(tea.name) || '未命名茶叶',
    brew: brew.join('  ·  '),
    summary: details[0]?.description || ''
  }
}
