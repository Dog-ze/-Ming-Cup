import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { MAX_RECOMMEND_CARDS, normalizeRecommendCards } from '../src/utils/ai-tea-card.mjs'

const source = async (path) => readFile(new URL(path, import.meta.url), 'utf8')

test('推荐卡片只保留最多三张有效的启用茶资料', () => {
  const cards = normalizeRecommendCards([
    { teaId: 1, name: ' 龙井 ', category: '绿茶', imageUrl: ' /uploads/tea/1.png ',
      flavors: [' 清香 ', '', '鲜爽'], caffeine: '中', brewTemp: 85, brewTime: 90 },
    { teaId: 1, name: '重复龙井' },
    { teaId: 2, name: '碧螺春', flavors: ['花果香'], brewTemp: 80, brewTime: 120 },
    { teaId: 3, name: '铁观音', brewTemp: 95, brewTime: 20 },
    { teaId: 4, name: '第四款' }
  ])

  assert.equal(MAX_RECOMMEND_CARDS, 3)
  assert.equal(cards.length, 3)
  assert.deepEqual(cards[0], {
    teaId: 1, name: '龙井', category: '绿茶', imageUrl: '/uploads/tea/1.png',
    flavors: ['清香', '鲜爽'], caffeine: '中', brewTemp: 85, brewTime: 90
  })
  assert.deepEqual(cards.map(({ teaId }) => teaId), [1, 2, 3])
})

test('无效推荐卡片字段被忽略，缺少编号或名称的卡片整张丢弃', () => {
  assert.deepEqual(normalizeRecommendCards(null), [])
  assert.deepEqual(normalizeRecommendCards({}), [])
  assert.deepEqual(normalizeRecommendCards([
    { teaId: 0, name: '龙井' },
    { teaId: '2', name: '龙井' },
    { teaId: 3, name: '   ' },
    null,
    { teaId: 4, name: '白茶', flavors: [' ', '毫香', 5], caffeine: '超高',
      brewTemp: 101, brewTime: 0, imageUrl: 12 }
  ]), [{
    teaId: 4, name: '白茶', category: '', imageUrl: '',
    flavors: ['毫香'], caffeine: '', brewTemp: null, brewTime: null
  }])
  assert.equal(normalizeRecommendCards([
    { teaId: 5, name: '白茶', flavors: ['1', '2', '3', '4', '5', '6', '7', '8', '9'] }
  ])[0].flavors.length, 8)
})

test('详情弹窗展示资料且不请求接口；推荐卡片提供详情、冲泡和收藏入口', async () => {
  const popup = await source('../src/components/tea-detail-popup/tea-detail-popup.vue')
  const card = await source('../src/pages/ai-chat/AiTeaCard.vue')
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(popup, /茶叶详情/)
  assert.match(popup, /咖啡因等级/)
  assert.match(popup, /建议水温/)
  assert.match(popup, /建议冲泡时间/)
  assert.match(popup, /风味特点/)
  assert.match(popup, /暂无资料/)
  assert.match(popup, /resolveImageUrl/)
  assert.doesNotMatch(popup, /from '@\/api/)
  assert.match(card, /查看茶叶详情/)
  assert.match(card, /查看冲泡方法/)
  assert.match(card, /emit\('details'/)
  assert.match(card, /emit\('brew'/)
  assert.match(card, /emit\('favorite'/)
  assert.match(card, /@tap\.stop="toggleFavorite"/)
  assert.match(card, /★ 已收藏/)
  assert.match(card, /保存中/)
  assert.match(chat, /message\.recommendCards\?\.length/)
  assert.match(chat, /supportsRecommendCards: true/)
  assert.match(chat, /normalizeRecommendCards\(event\.data\?\.recommendCards\)/)
  assert.match(chat, /assistantMessage\.recommendCards = \[\]/)
  assert.match(chat, /if \(detailTea\.value\) \{[\s\S]*?return true/)
  assert.match(chat, /function fillBrewQuestion\(card\)/)
  assert.match(chat, /useTeaFavorite\(favoriteCandidates, \{ operationSource: 'UNKNOWN' \}\)/)
  assert.match(chat, /@favorite="handleFavorite"/)
  assert.match(chat, /:favorite-pending="pendingId === card\.teaId"/)
  assert.match(chat, /:favorite-ready="statusReady"/)
  assert.doesNotMatch(chat.slice(chat.indexOf('function fillBrewQuestion'), chat.indexOf('</script>')),
    /sendQuestion\(/)
})
