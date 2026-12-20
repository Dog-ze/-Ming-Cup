import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'

const read = path => readFile(new URL(`../${path}`, import.meta.url), 'utf8')

test('积分中心路由和接口已提供', async () => {
  const [pages, api, page] = await Promise.all([
    read('src/pages.json'), read('src/api/points.js'), read('src/pages/points/points.vue')
  ])
  assert.match(pages, /pages\/points\/points/)
  assert.match(api, /\/api\/points\/account/)
  assert.match(api, /\/api\/points\/daily-claim/)
  assert.match(page, /每日领取 20 积分/)
  assert.match(page, /dailyClaimed/)
  assert.match(page, /transactionPage\.records/)
  assert.match(page, /已领取/)
})

test('个人页和 AI 页面展示积分入口与扣费规则', async () => {
  const [profile, home, chat] = await Promise.all([
    read('src/pages/profile/profile.vue'), read('src/pages/home/home.vue'), read('src/pages/ai-chat/chat.vue')
  ])
  assert.match(profile, /积分中心/)
  assert.doesNotMatch(home, /今日首次免费|5 积分|brewGuide|getPointAccount/i)
  assert.match(home, /goAiChat/)
  assert.match(chat, /每次问茶消耗 {{ chatCost }} 积分/)
  assert.match(chat, /getPointAccount\(/)
})

test('积分中心不再展示已下线的独立泡法收费规则', async () => {
  const points = await read('src/pages/points/points.vue')
  assert.doesNotMatch(points, /AI 泡法每日首次免费/)
  assert.match(points, /AI 问茶每次 {{ chatCost }} 积分/)
  assert.match(points, /account\.chatCost/)
})
