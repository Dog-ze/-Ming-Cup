export const MAX_RECOMMEND_CARDS = 3

function normalizeText(value) {
  return typeof value === 'string' ? value.trim() : ''
}

export function normalizeRecommendCards(value) {
  if (!Array.isArray(value)) return []

  const seen = new Set()
  const cards = []
  for (const item of value) {
    const card = normalizeTeaCard(item)
    if (!card || seen.has(card.teaId)) continue
    seen.add(card.teaId)
    cards.push(card)
    if (cards.length === MAX_RECOMMEND_CARDS) break
  }
  return cards
}

function normalizeTeaCard(value) {
  if (!value || typeof value !== 'object') return null

  const teaId = Number.isInteger(value.teaId) && value.teaId > 0 ? value.teaId : null
  const name = normalizeText(value.name)
  if (teaId === null || !name) return null

  const caffeineText = normalizeText(value.caffeine)
  const flavors = Array.isArray(value.flavors)
    ? value.flavors.map(normalizeText).filter(Boolean).slice(0, 8)
    : []
  const brewTemp = Number.isInteger(value.brewTemp) && value.brewTemp > 0 && value.brewTemp <= 100
    ? value.brewTemp : null
  const brewTime = Number.isInteger(value.brewTime) && value.brewTime > 0 ? value.brewTime : null

  return {
    teaId,
    name,
    category: normalizeText(value.category),
    imageUrl: normalizeText(value.imageUrl),
    flavors,
    caffeine: ['低', '中', '高'].includes(caffeineText) ? caffeineText : '',
    brewTemp,
    brewTime
  }
}
