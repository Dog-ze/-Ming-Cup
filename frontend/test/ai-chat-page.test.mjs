import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'

const source = async (path) => readFile(new URL(path, import.meta.url), 'utf8')

test('首页提供问茶入口，聊天页接收 delta 并在 done 后结束生成状态', async () => {
  const home = await source('../src/pages/home/home.vue')
  const pages = await source('../src/pages.json')
  const chat = await source('../src/pages/ai-chat/chat.vue')
  const api = await source('../src/api/ai-chat.js')

  assert.match(home, /@tap="goAiChat"/)
  assert.match(home, /function goAiChat\(\)/)
  assert.match(pages, /pages\/ai-chat\/chat/)
  assert.match(api, /\/api\/ai\/chat\/stream/)
  assert.match(chat, /streamAiChat\(/)
  assert.match(chat, /event === 'delta'/)
  assert.match(chat, /event === 'done'/)
})

test('问茶入口位于今日茶建议标题行，输入框固定在页面底部', async () => {
  const home = await source('../src/pages/home/home.vue')
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(home, /<view class="recommend-header">[\s\S]*?今日茶建议[\s\S]*?@tap="goAiChat"/)
  assert.match(chat, /\.input-panel\s*\{[\s\S]*?position: fixed;/)
  assert.match(chat, /\.input-panel\s*\{[\s\S]*?bottom: calc\(72rpx \+ env\(safe-area-inset-bottom\)\);/)
  assert.match(chat, /padding: 48rpx 32rpx calc\(220rpx \+ env\(safe-area-inset-bottom\)\)/)
})

test('聊天消息只能在中间区域滚动，不会把底部输入框推出屏幕', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(chat, /\.chat-page\s*\{[\s\S]*?height: calc\(100vh - var\(--window-top\) - var\(--window-bottom\)\);/)
  assert.doesNotMatch(chat, /\.chat-page\s*\{[\s\S]*?min-height: 100vh;/)
  assert.match(chat, /\.message-list\s*\{[\s\S]*?flex: 1;[\s\S]*?min-height: 0;/)
})

test('初始欢迎语不启用滚动，发送问题后才允许消息区滚动', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(chat, /:scroll-y="messages\.length > 1"/)
  assert.match(chat, /messages\.value\.push\(userMessage, assistantMessage\)/)
})

test('离开有对话的问茶页时询问是否保存，并在当天恢复记录', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(chat, /import \{ onBackPress, onLoad, onUnload, onShow, onHide \} from '@dcloudio\/uni-app'/)
  assert.match(chat, /readAiChatSession, writeAiChatSession, clearAiChatSession/)
  assert.match(chat, /onBackPress\(\(\) => \{[\s\S]*?requestExit\(\)[\s\S]*?return true/)
  assert.match(chat, /uni\.showModal\([\s\S]*?confirmText: '保留'/)
  assert.match(chat, /writeAiChatSession\(\{ messages: messages\.value/)
  assert.match(chat, /setTimeout\(expireChatAtMidnight/)
  const exitFunction = chat.slice(chat.indexOf('function requestExit'), chat.indexOf('function leavePage'))
  const abortIndex = exitFunction.indexOf('activeRequest?.abort()')
  const modalIndex = exitFunction.indexOf('uni.showModal(')
  assert.ok(abortIndex > -1 && abortIndex < modalIndex)
})

test('聊天页在生成期间禁止重复发送，并在页面离开时中断请求', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(chat, /:disabled="sending \|\| pendingFeedbackId !== null \|\| !draft\.trim\(\)"/)
  assert.match(chat, /if \(!question \|\| sending\.value \|\| pendingFeedbackId\.value !== null\) return/)
  assert.match(chat, /onUnload\(\(\) => \{[\s\S]*?activeRequest\?\.abort\(\)/)
})

test('推荐卡片接入聊天页，详情弹窗优先于离开确认', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')

  assert.match(chat, /<AiTeaCard/)
  assert.match(chat, /<TeaDetailPopup/)
  assert.match(chat, /@details="showTeaDetail"/)
  assert.match(chat, /@brew="fillBrewQuestion"/)
  assert.match(chat, /supportsRecommendCards: true/)
  assert.match(chat, /recommendCards: canShowCards \? normalizeRecommendCards\(message\.recommendCards\) : \[\]/)
  assert.match(chat, /function showTeaDetail\(card\)/)
  assert.match(chat, /function closeTeaDetail\(\)/)
})

test('AI 卡片收藏接入聊天页并复用登录与收藏状态', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')
  assert.match(chat, /@favorite="handleFavorite"/)
  assert.match(chat, /useTeaFavorite\(favoriteCandidates, \{ operationSource: 'UNKNOWN' \}\)/)
  assert.match(chat, /function handleFavorite\(card\)/)
  assert.match(chat, /if \(!userStore\.isLoggedIn\) \{[\s\S]*?pages\/login\/login\?redirect=%2Fpages%2Fai-chat%2Fchat/)
  assert.match(chat, /toggleFavorite\(card\.teaId\)/)
  assert.match(chat, /onShow\(\(\) => \{\s*brewTimer\.show\(\)\s*loadFavoriteStatus\(\)/)
  assert.match(chat, /if \(assistantMessage\.recommendCards\.length\) loadFavoriteStatus\(\)/)
})

test('冲泡计时只接入成功卡片且由聊天页面统一管理', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')
  const card = await source('../src/pages/ai-chat/AiBrewCard.vue')
  assert.match(chat, /const brewTimer = useBrewTimer\(\)/)
  assert.match(chat, /provide\(BREW_TIMER_KEY, brewTimer\)/)
  assert.match(chat, /<AiBrewCard[^>]*!message.pending[^>]*!message.errorCode[^>]*:message-id="message.id"/)
  assert.match(card, /<BrewTimer\s+v-if="isValidBrewTime\(card.brewTime\)"/)
  assert.match(card, /:message-id="messageId"/)
})

test('切换页面恢复倒计时，卸载或午夜清理时清除任务', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')
  assert.match(chat, /onShow\(\(\) => \{\s*brewTimer.show\(\)/)
  assert.match(chat, /onHide\(\(\) => \{\s*brewTimer.hide\(\)/)
  assert.match(chat, /onUnload\(\(\) => \{[^}]*brewTimer.destroy\(\)/)
  assert.match(chat, /function expireChatAtMidnight\(\) \{[^}]*brewTimer.clear\(\)/)
})

test('失败或中断的聊天记录不恢复推荐凭证', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')
  assert.match(chat, /recommendationState: canShowCards \? message\.recommendationState \|\| null : null/)
  assert.match(chat, /function interruptPendingAnswer[\s\S]*?recommendationState: null/)
})

test('认证失效只在对应游客会话提示，旧会话回调静默退出', async () => {
  const chat = await source('../src/pages/ai-chat/chat.vue')
  assert.match(chat, /if \(authInvalidated\) \{[\s\S]*?authSessionVersion\.value === sendVersion \+ 1 && !authToken\.value/)
  assert.match(chat, /if \(sendVersion !== authSessionVersion\.value\) return/)
})
