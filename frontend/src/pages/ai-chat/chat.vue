<template>
  <view class="chat-page">
    <view class="page-header">
      <text class="eyebrow">一盏茗 · 智能问茶</text>
      <text class="page-title">说说此刻的状态，我来为你选茶</text>
      <text class="page-note">建议会结合当地天气、你的饮茶偏好和茶叶库生成。</text>
      <text v-if="chatCost !== null" class="point-note">每次问茶消耗 {{ chatCost }} 积分</text>
    </view>

    <scroll-view class="message-list" :scroll-y="messages.length > 1" :scroll-into-view="scrollTarget">
      <view v-for="(message, index) in messages" :id="`message-${message.id}`" :key="message.id" class="message-row" :class="message.role">
        <view class="message-bubble" :class="{ 'error-bubble': message.errorCode, 'waiting-bubble': message.pending && !message.content }">
          <AiBrewCard v-if="message.role === 'assistant' && message.brewCard && !message.pending && !message.errorCode"
                      :card="message.brewCard" :message-id="message.id" />
          <text v-if="message.content" class="message-content">{{ message.content }}</text>
          <view v-if="message.pending" class="reply-status">
            <view class="tea-cup" aria-hidden="true">
              <view class="steam"></view>
              <view class="steam"></view>
            </view>
            <text aria-live="polite">{{ message.content ? '正在回复' : slowReply ? '仍在思考' : '正在思考' }}</text>
            <button v-if="sending" class="stop-button" hover-class="stop-pressed" @tap="stopWaiting">停止等待</button>
          </view>
          <text v-if="message.pending && !message.content && slowReply" class="wait-note">这次需要一点时间，停止后会保留问题。</text>
          <view
            v-if="message.role === 'assistant' && !message.errorCode && !message.pending && message.recommendCards?.length"
            class="recommend-cards"
          >
            <AiTeaCard
              v-for="card in message.recommendCards"
              :key="card.teaId"
              :card="card"
              :favorite="isFavorite(card.teaId)"
              :favorite-pending="pendingId === card.teaId"
              :favorite-busy="pendingId !== null"
              :favorite-loading="statusLoading"
              :favorite-ready="statusReady"
              :logged-in="userStore.isLoggedIn"
              @details="showTeaDetail"
              @brew="fillBrewQuestion"
              @favorite="handleFavorite"
              :feedback="getFeedback(card.teaId)"
              :feedback-ready="feedbackReady"
              :feedback-busy="feedbackLoading || pendingFeedbackId !== null || sending"
              @feedback="handleRecommendFeedback"
              @feedback-retry="loadFeedbackStatus"
            />
          </view>
          <AiAnswerSources
            v-if="message.role === 'assistant' && !message.pending && !message.errorCode && message.sources?.length"
            :sources="message.sources"
          />
          <AiFollowUps
            v-if="index === messages.length - 1 && message.role === 'assistant' && !sending && !message.pending && message.followUps?.length"
            :items="message.followUps"
            :disabled="sending"
            @select="fillFollowUp"
          />
          <button v-if="message.errorCode === 'INSUFFICIENT_POINTS'" class="points-button"
                  :disabled="sending" @tap="goPoints">前往积分中心</button>
        </view>
      </view>
    </scroll-view>

    <view class="input-panel">
      <textarea
        v-model="draft"
        class="question-input"
        maxlength="1000"
        :disabled="sending"
        placeholder="例如：下午容易犯困，适合喝什么茶？"
        auto-height
      />
      <button class="send-button" :disabled="sending || pendingFeedbackId !== null || !draft.trim()" @tap="sendQuestion">
        {{ sending ? '生成中' : userStore.isLoggedIn ? '发送' : '去登录' }}
      </button>
    </view>
    <TeaDetailPopup :visible="detailTea !== null" :tea="detailTea" @close="closeTeaDetail" />
  </view>
</template>

<script setup>
import { nextTick, reactive, ref, provide, watch } from 'vue'
import { onBackPress, onLoad, onUnload, onShow, onHide } from '@dcloudio/uni-app'
import { BREW_TIMER_KEY, useBrewTimer } from './useBrewTimer.js'
import { streamAiChat } from '@/api/ai-chat.js'
import { getPointAccount } from '@/api/points.js'
import { useLocationStore } from '@/store/location.js'
import { useUserStore } from '@/store/user.js'
import { formatBrewGuideText } from '@/utils/ai-text.mjs'
import { normalizeRecommendCards } from '@/utils/ai-tea-card.mjs'
import { authToken, authSessionVersion } from '@/utils/auth-session.js'
import { readAiChatSession, writeAiChatSession, clearAiChatSession } from '@/utils/ai-chat-session.js'
import { createOperationId } from '@/utils/operation-id.mjs'
import { useTeaFavorite } from '@/composables/useTeaFavorite.js'
import { useTeaRecommendFeedback } from '@/composables/useTeaRecommendFeedback.js'
import AiBrewCard from './AiBrewCard.vue'
import AiTeaCard from './AiTeaCard.vue'
import AiFollowUps from './AiFollowUps.vue'
import AiAnswerSources from './AiAnswerSources.vue'
import { normalizeAnswerSources } from '@/utils/ai-answer-sources.mjs'
import { normalizeFollowUps, appendFollowUp } from '@/utils/ai-follow-ups.mjs'
import TeaDetailPopup from '@/components/tea-detail-popup/tea-detail-popup.vue'

const locationStore = useLocationStore()
const userStore = useUserStore()
const brewTimer = useBrewTimer()
provide(BREW_TIMER_KEY, brewTimer)
const draft = ref('')
const chatCost = ref(null)
let priceRequest = 0

async function loadChatCost() {
  const requestId = ++priceRequest
  chatCost.value = null
  if (!userStore.isLoggedIn) return
  try {
    const account = await getPointAccount()
    if (requestId === priceRequest && Number.isSafeInteger(account.chatCost) && account.chatCost > 0) {
      chatCost.value = account.chatCost
    }
  } catch {
    // 账户接口不可用时不展示未经确认的价格。
  }
}
const sending = ref(false)
const slowReply = ref(false)
let loginFromDraft = false
watch(sending, (pending, _, onCleanup) => {
  slowReply.value = false
  if (!pending) return
  const timer = setTimeout(() => { slowReply.value = true }, 8000)
  onCleanup(() => clearTimeout(timer))
}, { flush: 'sync' })
const scrollTarget = ref('')
const detailTea = ref(null)
const initialMessage = {
  id: 1,
  role: 'assistant',
  content: '你好，我可以根据你的状态、天气和饮茶习惯推荐合适的茶。',
  brewCard: null, recommendCards: [], followUps: [], sources: []
}
const messages = ref([initialMessage])
function favoriteCandidates() {
  const seen = new Set()
  const cards = []
  for (const message of messages.value) {
    for (const card of message.recommendCards || []) {
      if (!card || seen.has(card.teaId)) continue
      seen.add(card.teaId)
      cards.push(card)
    }
  }
  return cards
}
const { isFavorite, pendingId, statusReady, statusLoading, loadFavoriteStatus, toggleFavorite } =
  useTeaFavorite(favoriteCandidates, { operationSource: 'UNKNOWN' })
const { getFeedback, feedbackLoading, feedbackReady, pendingFeedbackId, loadFeedbackStatus, toggleFeedback } =
  useTeaRecommendFeedback(favoriteCandidates)
let nextMessageId = 2
let activeRequest = null
let midnightTimer = null
let leaving = false
let leaveConfirmed = false
// 账号、午夜或离开页面后，旧请求的迟到回包不得恢复已清除的记录。
let conversationEpoch = 0
let conversationDate = new Date().toDateString()

onLoad(() => {
  locationStore.restore()
  restoreChatSession()
  scheduleMidnightExpiry()
})

onShow(() => {
  brewTimer.show()
  loadFavoriteStatus()
  loginFromDraft = false
  loadChatCost()
  loadFeedbackStatus()
  if (conversationDate !== new Date().toDateString()) expireChatAtMidnight()
})

watch(authSessionVersion, () => {
  loadChatCost()
  // 账号切换时，不能继续发送旧账号的对话和推荐卡片。
  conversationEpoch++
  activeRequest?.abort()
  activeRequest = null
  sending.value = false
  if (!loginFromDraft || !authToken.value) draft.value = ''
  loginFromDraft = false
  brewTimer.clear()
  clearAiChatSession()
  detailTea.value = null
  messages.value = [{ ...initialMessage }]
  nextMessageId = 2
  leaving = false
  loadFavoriteStatus()
}, { flush: 'sync' })

onHide(() => {
  brewTimer.hide()
})

onUnload(() => {
  conversationEpoch++
  activeRequest?.abort()
  clearTimeout(midnightTimer)
  brewTimer.destroy()
})

onBackPress(() => {
  if (detailTea.value) {
    detailTea.value = null
    return true
  }
  if (leaveConfirmed) return false
  requestExit()
  return true
})

function goPoints() {
  if (!sending.value) uni.navigateTo({ url: '/pages/points/points' })
}

function normalizeBrewCard(value) {
  if (!value || typeof value.teaName !== 'string') return null
  const teaName = value.teaName.trim()
  if (!teaName) return null

  const brewTemp = Number.isInteger(value.brewTemp) &&
    value.brewTemp > 0 && value.brewTemp <= 100 ? value.brewTemp : null
  const brewTime = Number.isInteger(value.brewTime) && value.brewTime > 0 ? value.brewTime : null
  return brewTemp === null && brewTime === null ? null : { teaName, brewTemp, brewTime }
}

// 仅将成功完成的问答对传给模型，错误气泡只保留在本地页面。
function buildHistory() {
  const turns = []
  for (let i = 1; i < messages.value.length; i++) {
    const question = messages.value[i - 1]
    const answer = messages.value[i]
    if (question.role !== 'user' || answer.role !== 'assistant' || answer.errorCode ||
        answer.pending || !question.content?.trim()) continue
    const card = normalizeBrewCard(answer.brewCard)
    // 保留用户看过的卡片内容，帮助识别指代。后端仍按本轮茶库资料回答。
    const cardText = card ? [
      `${card.teaName} · 冲泡建议`,
      card.brewTemp == null ? '' : `建议水温 ${card.brewTemp}℃`,
      card.brewTime == null ? '' : `建议浸泡 ${card.brewTime} 秒`
    ].filter(Boolean).join('\n') : ''
    const content = [cardText, answer.content?.trim()].filter(Boolean).join('\n')
    if (content) turns.push(question, { role: 'assistant', content })
  }
  return turns.slice(-8).map(({ role, content }) => ({ role, content: content.slice(0, 2000) }))
}

// 与近期问答窗口保持一致：只收集成功完成的四轮对话中的推荐卡片。
function buildPreviousRecommendedTeaIds() {
  const completed = []
  for (let i = 1; i < messages.value.length; i++) {
    const question = messages.value[i - 1]
    const answer = messages.value[i]
    if (question.role !== 'user' || answer.role !== 'assistant' || answer.errorCode ||
        answer.pending || !question.content?.trim() ||
        (!answer.content?.trim() && !normalizeBrewCard(answer.brewCard))) continue
    completed.push(answer)
  }
  const ids = new Set()
  for (const answer of completed.slice(-4)) {
    for (const card of normalizeRecommendCards(answer.recommendCards)) {
      if (Number.isSafeInteger(card.teaId) && card.teaId > 0) ids.add(card.teaId)
    }
  }
  return Array.from(ids).slice(-24)
}

// 失败后只保留刚才实际选择过的那组按钮，不能用“可以”确认旧方案。
function retryOptions(previous, question) {
  const options = (previous?.followUps || []).filter(item => item.question.startsWith('调整推荐：'))
  return options.some(item => item.question === question) ? options : []
}

function stopWaiting() {
  if (!sending.value || !activeRequest) return
  // abort 会同步通知错误处理器，由它统一完成本轮清理。
  activeRequest.abort(true)
}

function sendQuestion() {
  const question = draft.value.trim()
  if (!question || sending.value || pendingFeedbackId.value !== null) return
  if (leaving || leaveConfirmed) return
  if (!userStore.isLoggedIn) {
    loginFromDraft = true
    uni.navigateTo({
      url: '/pages/login/login?redirect=%2Fpages%2Fai-chat%2Fchat',
      fail: () => { loginFromDraft = false }
    })
    return
  }

  if (conversationDate !== new Date().toDateString()) expireChatAtMidnight()
  const history = buildHistory()
  const previousRecommendedTeaIds = buildPreviousRecommendedTeaIds()
  const previousAnswer = messages.value.slice().reverse()
    .find(m => m.role === 'assistant' && !m.pending && !m.errorCode)
  const recommendationState = previousAnswer?.recommendationState
  const lastMessage = messages.value[messages.value.length - 1]
  const options = retryOptions(lastMessage, question)
  const adjacentRecommendation = !!recommendationState && (previousAnswer === lastMessage || options.length > 0)
  const sendVersion = authSessionVersion.value
  const sendEpoch = conversationEpoch
  const userMessage = { id: nextMessageId++, role: 'user', content: question }
  const assistantMessage = reactive({
    id: nextMessageId++, role: 'assistant', content: '', pending: true, errorCode: '',
    brewCard: null, recommendCards: [], followUps: [], sources: []
  })
  messages.value.push(userMessage, assistantMessage)
  draft.value = ''
  sending.value = true
  scrollTo(assistantMessage.id)
  // 在发出网络请求之前保存问题，刷新时可保留已完成的聊天和本次问题。
  saveChatSession()

  const requestData = {
    message: question,
    history,
    previousRecommendedTeaIds,
    supportsRecommendationState: true,
    adjacentRecommendation,
    recommendationState,
    supportsBrewCard: true,
    supportsRecommendCards: true,
    supportsFollowUps: true,
    supportsSources: true,
    locationConfirmed: locationStore.locationConfirmed === true,
    city: locationStore.city,
    requestId: createOperationId('chat')
  }
  if (locationStore.longitude !== null && locationStore.latitude !== null) {
    requestData.longitude = locationStore.longitude
    requestData.latitude = locationStore.latitude
  }

  function finish() {
    assistantMessage.pending = false
    sending.value = false
    activeRequest = null
    saveChatSession()
    scrollTo(assistantMessage.id)
  }

  const task = streamAiChat(requestData, {
    onEvent(event) {
      if (sendVersion !== authSessionVersion.value || sendEpoch !== conversationEpoch || !assistantMessage.pending) return false
      if (conversationDate !== new Date().toDateString()) {
        expireChatAtMidnight()
        return false
      }
      if (event.event === 'delta') {
        assistantMessage.content += event.data?.content || ''
        scrollTo(assistantMessage.id)
      }
      if (event.event === 'done') {
        // 先完整解析元数据，再一次性提交，避免异常时留下部分成功状态。
        Object.assign(assistantMessage, {
          content: formatBrewGuideText(assistantMessage.content),
          brewCard: normalizeBrewCard(event.data?.brewCard),
          recommendCards: normalizeRecommendCards(event.data?.recommendCards),
          recommendationState: event.data?.recommendationState || null,
          followUps: normalizeFollowUps(event.data?.followUps),
          sources: normalizeAnswerSources(event.data?.sources)
        })
        finish()
        if (assistantMessage.recommendCards.length) loadFavoriteStatus()
      }
    },
    onError({ code, message, authInvalidated }) {
      if (authInvalidated) {
        // 仅本次认证失效触发游客会话时提示一次，旧会话回调保持静默。
        if (authSessionVersion.value === sendVersion + 1 && !authToken.value) {
          uni.showToast({ title: message, icon: 'none' })
        }
        return
      }
      if (sendVersion !== authSessionVersion.value) return
      if (sendEpoch !== conversationEpoch || !assistantMessage.pending) return
      if (conversationDate !== new Date().toDateString()) {
        expireChatAtMidnight()
        return
      }
      assistantMessage.brewCard = null
      assistantMessage.recommendCards = []
      assistantMessage.recommendationState = null
      assistantMessage.followUps = recommendationState ? options : []
      assistantMessage.sources = []
      if (code === 'RECOMMENDATION_EXPIRED' || code === 'RECOMMENDATION_LIMIT') {
        assistantMessage.followUps = []
        // 仅清除失效的推荐凭证及其按钮，保留文字、卡片和其他追问。
        for (const row of messages.value) {
          if (row.role !== 'assistant') continue
          row.recommendationState = null
          row.followUps = (row.followUps || []).filter(item => !item.question?.startsWith('调整推荐：'))
        }
      }
      assistantMessage.errorCode = code
      assistantMessage.content = message
      if (['WAIT_CANCELLED', 'NETWORK_ERROR', 'CONNECT_TIMEOUT', 'READ_TIMEOUT', 'STREAM_INTERRUPTED', 'AI_BUSY', 'SERVICE_UNAVAILABLE'].includes(code)) {
        draft.value = question
      }
      finish()
    },
    onSettlementUnconfirmed() {
      if (sendVersion !== authSessionVersion.value || sendEpoch !== conversationEpoch) return
      uni.showToast({ title: '回答已显示，积分确认暂未送达，网络恢复后会重试。', icon: 'none', duration: 3000 })
    }
  })
  if (sendVersion === authSessionVersion.value && sendEpoch === conversationEpoch && assistantMessage.pending) activeRequest = task
}

function scrollTo(messageId) {
  nextTick(() => {
    scrollTarget.value = `message-${messageId}`
  })
}

function interruptPendingAnswer(message) {
  if (message.role !== 'assistant' || !message.pending) return message
  return {
    ...message,
    content: '本次回答已中断，你可以重新发送问题。',
    pending: false,
    errorCode: 'STREAM_INTERRUPTED',
    brewCard: null,
    recommendCards: [],
    recommendationState: null,
    followUps: [],
    sources: []
  }
}

function restoreChatSession() {
  const savedMessages = readAiChatSession()
  if (!savedMessages.length) return

  const restored = []
  for (const savedMessage of savedMessages) {
    const message = interruptPendingAnswer(savedMessage)
    const canShowCards = message.role === 'assistant' && !message.errorCode && !message.pending
    const question = restored[restored.length - 1]
    const canRetry = message.role === 'assistant' && message.errorCode && question?.role === 'user'
    const options = canRetry ? retryOptions(restored[restored.length - 2], question.content) : []
    restored.push({
      ...message,
      brewCard: canShowCards ? normalizeBrewCard(message.brewCard) : null,
      recommendCards: canShowCards ? normalizeRecommendCards(message.recommendCards) : [],
      recommendationState: canShowCards ? message.recommendationState || null : null,
      followUps: canShowCards ? normalizeFollowUps(message.followUps) : options,
      sources: canShowCards ? normalizeAnswerSources(message.sources) : []
    })
  }
  messages.value = restored
  nextMessageId = savedMessages.reduce((maxId, message) => Math.max(maxId, Number(message.id) || 0), 0) + 1
  scrollTo(savedMessages[savedMessages.length - 1].id)
}

function hasConversation() {
  return messages.value.some((message) => message.role === 'user')
}

function saveChatSession() {
  if (leaveConfirmed || !authToken.value || !hasConversation() || conversationDate !== new Date().toDateString()) return
  writeAiChatSession({ messages: messages.value, expectedToken: authToken.value })
}

function requestExit() {
  if (leaving) return

  const exitEpoch = ++conversationEpoch
  activeRequest?.abort()
  activeRequest = null
  sending.value = false
  messages.value = messages.value.map(interruptPendingAnswer)

  if (!hasConversation()) {
    clearAiChatSession()
    leavePage()
    return
  }

  leaving = true
  uni.showModal({
    title: '保留聊天记录？',
    content: '保留后可在今天内继续查看，明天零点自动清除。',
    confirmText: '保留',
    cancelText: '不保留',
    success({ confirm }) {
      if (exitEpoch !== conversationEpoch) return
      if (confirm) {
        saveChatSession()
      } else {
        clearAiChatSession()
      }
      leavePage()
    },
    fail() {
      if (exitEpoch === conversationEpoch) {
        leaving = false
        saveChatSession()
      }
    }
  })
}

function leavePage() {
  leaveConfirmed = true
  conversationEpoch++
  activeRequest?.abort()
  activeRequest = null
  uni.navigateBack()
}

function scheduleMidnightExpiry() {
  clearTimeout(midnightTimer)
  const now = new Date()
  const nextMidnight = new Date(now)
  nextMidnight.setHours(24, 0, 0, 0)
  midnightTimer = setTimeout(expireChatAtMidnight, nextMidnight.getTime() - now.getTime())
}

function expireChatAtMidnight() {
  conversationEpoch++
  conversationDate = new Date().toDateString()
  activeRequest?.abort()
  activeRequest = null
  sending.value = false
  leaving = false
  brewTimer.clear()
  clearAiChatSession()
  detailTea.value = null
  messages.value = [{ ...initialMessage }]
  nextMessageId = 2
  loadFavoriteStatus()
  scheduleMidnightExpiry()
}

function showTeaDetail(card) {
  if (card) detailTea.value = card
}

function closeTeaDetail() {
  detailTea.value = null
}

function handleRecommendFeedback(event) {
  if (!event?.teaId || sending.value) return
  if (!userStore.isLoggedIn) {
    uni.navigateTo({ url: '/pages/login/login?redirect=%2Fpages%2Fai-chat%2Fchat' })
    return
  }
  toggleFeedback(event.teaId, event.value)
}

function handleFavorite(card) {
  if (!card?.teaId) return
  if (!userStore.isLoggedIn) {
    uni.navigateTo({ url: '/pages/login/login?redirect=%2Fpages%2Fai-chat%2Fchat' })
    return
  }
  toggleFavorite(card.teaId)
}

// 仅更新草稿，发送及扣分仍由原来的发送按钮触发。
function fillFollowUp(item) {
  if (sending.value || !item?.question) return
  const result = appendFollowUp(draft.value, item.question)
  if (!result.success) {
    if (result.reason === 'INVALID') return
    if (result.reason === 'DRAFT') {
      uni.showToast({ title: '请先发送或清空当前草稿', icon: 'none' })
      return
    }
    const title = result.reason === 'DUPLICATE' ? '该问题已在输入框中' : '输入框已满，请先发送或清空'
    uni.showToast({ title, icon: 'none' })
    return
  }
  draft.value = result.value
  uni.showToast({ title: '已填入输入框，请确认后发送', icon: 'none' })
}

function fillBrewQuestion(card) {
  if (sending.value || !card?.name) return

  const question = `${card.name}怎么泡？`
  const current = draft.value.trim()

  if (!current) {
    draft.value = question
  } else {
    const next = `${current}\n${question}`
    if (next.length > 1000) {
      uni.showToast({ title: '输入框已满，请先发送或清空', icon: 'none' })
      return
    }
    draft.value = next
  }

  uni.showToast({ title: '已填入输入框，请确认后发送', icon: 'none' })
}
</script>

<style scoped lang="scss">
.chat-page {
  display: flex;
  flex-direction: column;
  height: calc(100vh - var(--window-top) - var(--window-bottom));
  overflow: hidden;
  box-sizing: border-box;
  padding: 48rpx 32rpx calc(220rpx + env(safe-area-inset-bottom));
  background: #faf8f2 url('@/static/images/app-background-tea.png') center top / cover fixed no-repeat;
  color: #26342d;
}

.eyebrow,
.page-title,
.page-note,
.message-bubble text { display: block; }
.message-content { white-space: pre-wrap; overflow-wrap: anywhere; }
.recommend-cards { margin-top: 16rpx; white-space: normal; }
.eyebrow { color: #8daa98; font-size: 24rpx; letter-spacing: 2rpx; }
.page-title { margin-top: 12rpx; color: #175b43; font-size: 40rpx; font-weight: 600; line-height: 1.35; }
.page-note { margin-top: 14rpx; color: #718578; font-size: 24rpx; line-height: 1.65; }
.point-note { display:block; margin-top: 8rpx; color: #8f6944; font-size: 23rpx; }

.message-list {
  flex: 1;
  min-height: 0;
  margin-top: 28rpx;
}

.message-row { display: flex; margin-bottom: 20rpx; }
.message-row.assistant { justify-content: flex-start; }
.message-row.user { justify-content: flex-end; }
.message-bubble {
  max-width: 82%;
  padding: 22rpx 24rpx;
  border-radius: 20rpx;
  font-size: 27rpx;
  line-height: 1.75;
  white-space: pre-wrap;
}
.assistant .message-bubble { color: #405247; background: #ffffff; box-shadow: 0 8rpx 24rpx rgba(38, 52, 45, .06); }
.user .message-bubble { color: #ffffff; background: #175b43; }
.waiting-bubble { padding: 12rpx 14rpx 12rpx 24rpx; }
.reply-status {
  display: flex;
  align-items: center;
  gap: 14rpx;
  color: #285b46;
  font-size: 26rpx;
  white-space: nowrap;
}
.message-content + .reply-status { margin-top: 16rpx; }
.tea-cup {
  position: relative;
  width: 36rpx;
  height: 18rpx;
  margin-top: 14rpx;
  border-radius: 3rpx 3rpx 18rpx 18rpx;
  background: #347458;
}
.tea-cup::after {
  content: '';
  position: absolute;
  left: 9rpx;
  bottom: -4rpx;
  width: 18rpx;
  height: 4rpx;
  border-radius: 2rpx;
  background: inherit;
}
.steam {
  position: absolute;
  bottom: 23rpx;
  left: 11rpx;
  width: 4rpx;
  height: 11rpx;
  border-radius: 4rpx;
  background: #65977c;
  animation: tea-steam 1.8s ease-in-out infinite;
}
.steam + .steam { left: 21rpx; animation-delay: -.9s; }
@keyframes tea-steam {
  0%, 100% { opacity: .35; transform: translateY(2rpx); }
  50% { opacity: 1; transform: translateY(-4rpx); }
}
@media (prefers-reduced-motion: reduce) {
  .steam { animation: none; }
}
.stop-button {
  display: flex;
  align-items: center;
  gap: 10rpx;
  margin: 0 0 0 10rpx;
  padding: 0 20rpx;
  border-radius: 32rpx;
  background: #edf5ef;
  color: #286048;
  font-size: 24rpx;
  line-height: 64rpx;
}
.stop-button::before {
  content: '';
  width: 14rpx;
  height: 14rpx;
  border-radius: 3rpx;
  background: currentColor;
}
.stop-button::after { border: 0; }
.stop-button:active, .stop-pressed { background: #d9ebdf; }
.stop-button:focus-visible { outline: 2px solid #175b43; }
.wait-note { margin: 6rpx 10rpx 8rpx 0; color: #587064; font-size: 24rpx; }
.assistant .error-bubble {
  background: #fff8ed;
  border: 1rpx solid #efdfc8;
  color: #885727;
  box-shadow: none;
}
.points-button {
  display: inline-block;
  margin: 16rpx 0 0;
  padding: 0 24rpx;
  border-radius: 12rpx;
  background: #175b43;
  color: #fff;
  font-size: 24rpx;
  line-height: 60rpx;
}
.points-button::after { border: 0; }

.input-panel {
  position: fixed;
  right: 32rpx;
  bottom: calc(72rpx + env(safe-area-inset-bottom));
  left: 32rpx;
  z-index: 2;
  box-sizing: border-box;
  display: flex;
  align-items: flex-end;
  gap: 16rpx;
  padding: 18rpx;
  border: 1rpx solid #dce8de;
  border-radius: 20rpx;
  background: rgba(255, 255, 255, .96);
  box-shadow: 0 8rpx 24rpx rgba(38, 52, 45, .08);
}
.question-input { flex: 1; min-height: 48rpx; max-height: 160rpx; color: #26342d; font-size: 27rpx; line-height: 1.55; }
.send-button { flex-shrink: 0; margin: 0; padding: 0 24rpx; border: 0; border-radius: 14rpx; color: #ffffff; background: #175b43; font-size: 25rpx; line-height: 62rpx; }
.send-button::after { border: 0; }
.send-button[disabled] { color: #8daa98; background: #e8eee8; }
</style>
