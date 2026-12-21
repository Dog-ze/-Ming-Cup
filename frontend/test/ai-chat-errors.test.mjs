import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { ref, reactive, nextTick, watch } from 'vue'
import { createSseParser } from '../src/utils/sse.mjs'
import { isAuthExpiredError, normalizeApiCode } from '../src/utils/api-error.js'
import { formatBrewGuideText } from '../src/utils/ai-text.mjs'
import { normalizeRecommendCards } from '../src/utils/ai-tea-card.mjs'
import { normalizeFollowUps, appendFollowUp } from '../src/utils/ai-follow-ups.mjs'
import { normalizeAnswerSources } from '../src/utils/ai-answer-sources.mjs'
import { BREW_TIMER_KEY, useBrewTimer } from '../src/pages/ai-chat/useBrewTimer.js'

const read = path => readFile(new URL(path, import.meta.url), 'utf8')
const api = await read('../src/api/ai-chat.js')
const page = await read('../src/pages/ai-chat/chat.vue')
const script = page.split('<script setup>')[1].split('</script>')[0]
const error = code => 'event:error\ndata:' + JSON.stringify({ code, message: 'private-upstream' }) + '\n\n'
const delta = 'event:delta\ndata:{"content":"铁观音"}\n\n'
const done = 'event:done\ndata:{}\n\n'
const mockToken = 'mock.account-payload.signature'

for (const code of ['RECOMMENDATION_EXPIRED', 'RECOMMENDATION_LIMIT']) {
  test(code + ' 保留聊天、清除所有旧快照，下一次普通问答恢复', () => {
    const app = mount()
    for (const token of ['old', 'recent']) {
      app.send('推荐茶')
      app.respond(delta + 'event:done\ndata:' + JSON.stringify({
        recommendationState: token, followUps: [{label:'换茶',question:'调整推荐：换茶'}]
      }) + '\n\n')
    }
    app.send('换一款')
    assert.equal(app.requests.at(-1).data.recommendationState, 'recent')
    app.respond(error(code))
    assert.equal(app.last().errorCode, code)
    assert.doesNotMatch(app.last().content, /城市|位置/)
    assert.equal(app.cached().some(m => m.recommendationState), false)
    assert.equal(app.cached().some(m => m.content === '铁观音'), true)
    const next = mount()
    next.restore(app.cached())
    next.send('龙井怎么泡')
    assert.ok(!next.requests.at(-1).data.recommendationState)
    next.respond(delta + done)
    assert.equal(next.last().content,'铁观音')
  })
}
test('正常相邻回复保留待确认选项，并随实际请求发送', () => {
  for (const question of ['可以', '调整推荐：允许重复推荐']) {
    const app = mount()
    app.send('推荐茶')
    app.respond(delta + 'event:done\ndata:' + JSON.stringify({
      recommendationState: 'recent',
      followUps: [{ label:'允许重复推荐', question:'调整推荐：允许重复推荐' }]
    }) + '\n\n')
    app.send(question)
    assert.equal(app.requests.at(-1).data.recommendationState, 'recent')
    assert.equal(app.requests.at(-1).data.adjacentRecommendation, true)
  }
})
test('调整失败后可重复选择原方案，不能用模糊确认代替重选', () => {
  const app = mount()
  const question = '调整推荐：改为适中口味'
  app.send('推荐茶')
  app.respond(delta + 'event:done\ndata:' + JSON.stringify({
    recommendationState: 'recent', followUps: [{ label: '改为适中口味', question }]
  }) + '\n\n')
  for (let i = 0; i < 2; i++) {
    app.send(question)
    assert.equal(app.requests.at(-1).data.adjacentRecommendation, true)
    app.respond(error('NETWORK_ERROR'))
    assert.equal(app.last().followUps[0]?.question, question)
  }
  const restored = mount()
  restored.restore(app.cached())
  assert.equal(restored.last().followUps[0].question, question)
  restored.send(question)
  assert.equal(restored.requests.at(-1).data.adjacentRecommendation, true)
  restored.respond(error('RECOMMENDATION_EXPIRED'))
  assert.equal(restored.last().followUps.length, 0)
  app.send('可以')
  assert.equal(app.requests.at(-1).data.adjacentRecommendation, false)
})

test('问茶价格跟随积分账户配置，缺失时隐藏价格', async () => {
  let account = { chatCost: 17 }
  const app = mount(false, { getPointAccount: async () => account })
  await app.loadChatCost()
  assert.equal(app.chatCost.value, 17)
  account = {}
  await app.loadChatCost()
  assert.equal(app.chatCost.value, null)
})

test('首轮请求没有相邻推荐', () => {
  const app = mount()
  app.send('推荐茶')
  assert.equal(app.requests.at(-1).data.adjacentRecommendation, false)
})
test('回答失败后不得继续确认旧选项', () => {
  const app=mount()
  app.send('推荐茶')
  app.respond(delta + 'event:done\ndata:{"recommendationState":"old"}\n\n')
  app.send('龙井怎么泡')
  app.respond(error('NETWORK_ERROR'))
  app.send('可以')
  assert.equal(app.requests.at(-1).data.adjacentRecommendation,false)
})

test('成功的冲泡卡片随 done 展示，追问可使用卡片里的茶名和参数', () => {
  const app = mount()
  const brewCard = { teaName: '龙井', brewTemp: 85, brewTime: 90 }
  const doneWithCard = 'event:done\ndata:' + JSON.stringify({ brewCard }) + '\n\n'
  app.send('龙井怎么泡？')
  assert.equal(app.requests.at(-1).data.supportsBrewCard, true)
  app.respond(delta + doneWithCard)
  assert.deepEqual({ ...app.last().brewCard }, brewCard)
  app.send('那泡多久？')
  assert.match(app.requests.at(-1).data.history.at(-1).content, /建议浸泡 90 秒/)
  app.respond(delta + error('SERVICE_UNAVAILABLE') + doneWithCard)
  assert.equal(app.last().brewCard, null)
})

test('卡片缺少浸泡时间时只保留水温，旧 done 响应仍正常显示', () => {
  const app = mount()
  app.send('龙井怎么泡？')
  app.respond(delta + 'event:done\ndata:{"brewCard":{"teaName":"龙井","brewTemp":85}}\n\n')
  assert.deepEqual({ ...app.last().brewCard }, { teaName: '龙井', brewTemp: 85, brewTime: null })
  app.send('那泡多久？')
  app.respond(delta + done)
  assert.equal(app.last().brewCard, null)
})

// 运行真实页面逻辑，只替换平台生命周期、登录态和网络。
function mount(h5 = false, overrides = {}, storage = new Map()) {
  const requests = []
  const acks = []
  const routes = []
  const version = ref(0)
  const token = ref(mockToken)
  const removed = []
  let authClears = 0
  let recordClears = 0
  const platformApi = api.replace(/\/\/ #(ifdef|ifndef) H5([\s\S]*?)\/\/ #endif/g,
    (_, condition, body) => (condition === 'ifdef') === h5 ? body : '')
  const source = ('const { streamAiChat, resumeAiChatReceipts } = (() => {\n' + platformApi +
    '\nreturn { streamAiChat, resumeAiChatReceipts } })()\n' + script)
    .replace(/^import .*$/gm, '').replace(/^export /gm, '')
  const toasts = []
  let saved = []
  let modal
  let unload
  let networkChanged
  const app = runInNewContext(source + '\n;({ sendQuestion, stopWaiting, slowReply, goPoints, draft, messages, sending, buildHistory, showTeaDetail, closeTeaDetail, fillBrewQuestion, detailTea, fillFollowUp, restoreChatSession, requestExit, resumeAiChatReceipts, loadChatCost, chatCost })', {
    ref, reactive, nextTick, watch, createSseParser, formatBrewGuideText, AbortController, TextDecoder,
    setTimeout(callback, delay) { return setTimeout(callback, delay).unref() },
    clearTimeout, isAuthExpiredError, normalizeApiCode,
    normalizeRecommendCards, normalizeFollowUps, appendFollowUp, normalizeAnswerSources,
    readAiChatSession: () => saved,
    writeAiChatSession: ({ messages }) => { saved = JSON.parse(JSON.stringify(messages)) },
    BASE_URL: 'http://tea.test', authToken: token, authSessionVersion: version,
    clearAuthToken() { authClears++; token.value = ''; version.value++ }, clearRecordSession() { recordClears++ }, clearAiChatSession() { saved = [] },
    useUserStore: () => ({ get isLoggedIn() { return !!token.value } }), useLocationStore: () => ({ city: '泉州' }),
    createOperationId: () => 'chat-test', onLoad() {}, onUnload(callback) { unload = callback }, onBackPress() {}, onShow() {}, onHide() {},
    BREW_TIMER_KEY, useBrewTimer, provide() {},
    useTeaFavorite: () => ({
      isFavorite: () => false, pendingId: ref(null), statusReady: ref(true),
      statusLoading: ref(false), loadFavoriteStatus: async () => {}, toggleFavorite: async () => {}
    }),
    useTeaRecommendFeedback: () => ({
      getFeedback: () => 0, feedbackLoading: ref(false), feedbackReady: ref(true),
      pendingFeedbackId: ref(null), loadFeedbackStatus: async () => {}, toggleFeedback: async () => {}
    }),
    uni: {
      navigateTo({ url }) { routes.push(url) },
      getStorageInfoSync() { return { keys: [...storage.keys()] } },
      getStorageSync(key) { return storage.get(key) },
      setStorageSync(key, value) { storage.set(key, JSON.parse(JSON.stringify(value))) },
      removeStorageSync(key) { removed.push(key); storage.delete(key) },
      onNetworkStatusChange(callback) { networkChanged = callback },
      navigateBack() {},
      showModal(options) { modal = options },
      showToast(options) { toasts.push(options.title) },
      request(options) {
        if (/\/api\/ai\/chat\/[^/]+\/ack$/.test(options.url)) {
          acks.push(options)
          return { abort() {} }
        }
        requests.push(options)
        return { abort() {} }
      }
    },
    fetch: async () => new Response(error('REFUND_FAILED'), { headers: { 'Content-Type': 'text/event-stream' } }),
    ...overrides
  })
  return {
    ...app, requests, acks, routes, version, token, removed, toasts,
    network(isConnected) { networkChanged({ isConnected }) },
    authClears: () => authClears,
    recordClears: () => recordClears,
    restore(records) { saved = records; app.restoreChatSession() },
    cached() { return JSON.parse(JSON.stringify(saved)) },
    exit(confirm) { app.requestExit(); modal.success({ confirm }) },
    unload() { unload() },
    send(question) { app.draft.value = question; app.sendQuestion() },
    respond(data, statusCode = 200) { requests.at(-1).success({ statusCode, data }) },
    last() { return app.messages.value.at(-1) }
  }
}

test('done 展示成功后才提交回执，回执成功不改写答案也不重复提示', () => {
  const app = mount()
  app.send('推荐茶')
  assert.equal(app.acks.length, 0)
  app.respond(delta + done)

  assert.equal(app.acks.length, 1)
  assert.equal(app.acks[0].method, 'POST')
  assert.equal(app.acks[0].url, 'http://tea.test/api/ai/chat/chat-test/ack')
  assert.equal(app.acks[0].header.Authorization, 'Bearer ' + mockToken)
  assert.equal(app.acks[0].timeout, 10_000)
  assert.equal(app.last().pending, false)
  assert.equal(app.last().content, '铁观音')
  assert.equal(app.sending.value, false)

  app.acks[0].success({ statusCode: 200, data: { code: 0, msg: 'ok', data: true } })
  assert.deepEqual(app.toasts, [])
  assert.equal(app.last().errorCode, '')
  assert.equal(app.last().content, '铁观音')
})

test('回执失败或服务端未确认时保留已展示答案，提示稍后补发', async () => {
  for (const finish of [
    ack => ack.fail({ errMsg: 'network' }),
    ack => ack.success({ statusCode: 200, data: { code: 0, msg: 'ok', data: false } }),
    ack => ack.success({ statusCode: 500, data: { code: 500, msg: 'private', data: false } })
  ]) {
    const app = mount()
    app.send('推荐茶')
    app.respond(delta + done)
    finish(app.acks[0])
    await Promise.resolve()
    assert.equal(app.last().pending, false)
    assert.equal(app.last().errorCode, '')
    assert.equal(app.last().content, '铁观音')
    assert.equal(app.sending.value, false)
    assert.deepEqual(app.toasts, ['回答已显示，积分确认暂未送达，网络恢复后会重试。'])
    assert.equal(app.authClears(), 0)
  }
})

test('断网后重连只补发原回执，结算成功后不再重试', async () => {
  const storage = new Map()
  const app = mount(false, {}, storage)
  app.send('推荐茶')
  app.respond(delta + done)
  const initialAck = app.acks[0]
  initialAck.fail({ errMsg: 'request:fail network offline' })
  await tick()

  app.network(false)
  assert.equal(app.acks.length, 1)
  assert.equal(storage.size, 1)
  app.network(true)
  app.network(true)
  assert.equal(app.acks.length, 2)
  assert.equal(app.acks[1].url, initialAck.url)
  assert.equal(app.acks[1].header.Authorization, initialAck.header.Authorization)

  app.acks[1].success({ statusCode: 200, data: { code: 0, data: true } })
  await tick()
  app.network(true)
  assert.equal(storage.size, 0)
  assert.equal(app.acks.length, 2)
  assert.equal(app.requests.length, 1)
  assert.equal(app.last().content, '铁观音')
  assert.equal(app.toasts.length, 1)
})

test('服务端尚未写完 done 时按退避定时补发', async () => {
  let retry
  const app = mount(false, {
    setTimeout(callback, delay) {
      if (delay === 8000) return 'slow-reply'
      assert.equal(delay, 2_000)
      retry = callback
      return 1
    },
    clearTimeout() {}
  })
  app.send('推荐茶')
  app.respond(delta + done)
  app.acks[0].success({ statusCode: 200, data: { code: 0, data: false } })
  await tick()
  retry()
  assert.equal(app.acks.length, 2)
  assert.equal(app.acks[1].url, app.acks[0].url)
  app.acks[1].success({ statusCode: 200, data: { code: 0, data: true } })
  await tick()
  assert.equal(app.requests.length, 1)
})

test('重新启动应用可恢复待确认回执，换号后不会补发旧会话的待办', async () => {
  const storage = new Map()
  const old = mount(false, {}, storage)
  old.send('推荐茶')
  old.respond(delta + done)
  old.acks[0].fail({ errMsg: 'request:fail network offline' })
  await tick()

  const reloaded = mount(false, {}, storage)
  const confirming = reloaded.resumeAiChatReceipts()
  assert.equal(reloaded.acks[0].url, old.acks[0].url)
  assert.equal(reloaded.requests.length, 0)

  reloaded.token.value = 'mock.another-account.signature'
  reloaded.version.value++
  await reloaded.resumeAiChatReceipts()
  reloaded.acks[0].fail({ errMsg: 'old network failure' })
  await confirming
  reloaded.network(true)
  assert.equal(reloaded.acks.length, 1)
  assert.equal(storage.size, 1)
  assert.deepEqual(reloaded.toasts, [])
})

test('失败、缺 done 或 done 解析失败的回答绝不提交结算回执', () => {
  const app = mount()
  app.send('失败')
  app.respond(delta + error('REFUND_PENDING'))
  assert.equal(app.acks.length, 0)

  const truncated = mount()
  truncated.send('中断')
  truncated.respond(delta)
  assert.equal(truncated.acks.length, 0)

  const malformed = mount()
  malformed.send('损坏')
  malformed.respond(delta + 'event:done\ndata:{broken}\n\n')
  assert.equal(malformed.acks.length, 0)

  const empty = mount()
  empty.send('空回答')
  empty.respond(done)
  assert.equal(empty.acks.length, 0)
})

test('完成的问答自动保存，重新打开页面恢复卡片、追问和参考依据', () => {
  const app = mount()
  app.send('推荐茶')
  const brewCard = { teaName: '龙井', brewTemp: 85, brewTime: 90 }
  app.respond(delta + 'event:done\ndata:' + JSON.stringify({
    brewCard, sources: ['TEA_CATALOG', 'USER_RECOMMEND_FEEDBACK'],
    recommendCards: [{ teaId: 5, name: '龙井', category: '绿茶' }],
    followUps: [{ label: '冲泡方法', question: '龙井怎么泡？' }]
  }) + '\n\n')
  app.unload()
  const refreshed = mount()
  refreshed.restore(app.cached())
  assert.equal(refreshed.messages.value.length, 3)
  assert.equal(refreshed.last().content, '铁观音')
  assert.deepEqual({ ...refreshed.last().brewCard }, brewCard)
  assert.equal(refreshed.last().recommendCards[0].teaId, 5)
  assert.equal(refreshed.last().followUps[0].question, '龙井怎么泡？')
  assert.deepEqual(Array.from(refreshed.last().sources), ['TEA_CATALOG', 'USER_RECOMMEND_FEEDBACK'])
  assert.equal(refreshed.buildHistory().length, 2)
})

test('刷新时保存尚未完成的问题，恢复后标记中断且不污染下一轮历史', () => {
  const app = mount()
  app.send('第一问')
  app.respond(delta + done)
  app.send('第二问')
  app.unload()
  const refreshed = mount()
  refreshed.restore(app.cached())
  assert.equal(refreshed.messages.value.at(-2).content, '第二问')
  assert.equal(refreshed.last().pending, false)
  assert.equal(refreshed.last().errorCode, 'STREAM_INTERRUPTED')
  assert.equal(refreshed.sending.value, false)
  assert.equal(refreshed.buildHistory().length, 2)
  refreshed.send('第三问')
  assert.equal(refreshed.requests.at(-1).data.history.length, 2)
  assert.equal(refreshed.messages.value.at(-2).id, 6)
})

test('主动不保留会清除自动保存记录，迟到回包不能重新写入', () => {
  const app = mount()
  app.send('问题')
  assert.equal(app.cached().length, 3)
  app.exit(false)
  app.respond(delta + done)
  app.unload()
  assert.deepEqual(app.cached(), [])
})

test('退出选择保留后可恢复中断问题，切换账号清除自动保存记录', () => {
  const app = mount()
  app.send('问题')
  app.exit(true)
  assert.equal(app.cached().at(-1).errorCode, 'STREAM_INTERRUPTED')
  app.version.value++
  assert.deepEqual(app.cached(), [])
})

test('问茶请求声明来源能力，默认城市未确认，来源不会混入下轮聊天正文', () => {
  const app = mount()
  app.send('铁观音是什么茶？')
  assert.equal(app.requests[0].data.supportsSources, true)
  assert.equal(app.requests[0].data.locationConfirmed, false)
  app.respond(delta + 'event:done\ndata:{"sources":["TEA_CATALOG","UNKNOWN"]}\n\n')
  assert.deepEqual(Array.from(app.last().sources), ['TEA_CATALOG'])
  app.send('怎么泡？')
  assert.equal(JSON.stringify(app.requests[1].data.history).includes('TEA_CATALOG'), false)
  app.respond(delta + done)
  assert.equal(app.last().sources.length, 0)
  assert.deepEqual(Array.from(app.messages.value.at(-3).sources), ['TEA_CATALOG'])
})

test('错误响应即使后续带来源也不展示', () => {
  const app = mount()
  app.send('怎么泡？')
  app.respond(error('SERVICE_UNAVAILABLE') + 'event:done\ndata:{"sources":["AI_GENERAL"]}\n\n')
  assert.equal(app.last().sources.length, 0)
})

test('保留历史成功回答的合法标签，旧记录、失败、未完成消息无来源', () => {
  const app = mount()
  const message = { role: 'assistant', sources: ['LOCAL_WEATHER', 'UNKNOWN'] }
  app.restore([{ id: 1, role: 'assistant' }, { ...message, id: 2 }, { ...message, id: 3, pending: true },
    { ...message, id: 4, errorCode: 'FAILED' }, { ...message, id: 5, role: 'user' }])
  assert.deepEqual(Array.from(app.messages.value, m => Array.from(m.sources)), [[], ['LOCAL_WEATHER'], [], [], []])
  assert.match(page, /<AiAnswerSources\s+v-if="message.role === 'assistant' && !message.pending && !message.errorCode && message.sources\?\.length"/)
})

const follow = { label: '怎么冲泡？', question: '铁观音怎么泡？' }
const followDone = 'event:done\ndata:' + JSON.stringify({ followUps: [follow] }) + '\n\n'

test('快捷追问随 done 返回，点击只填草稿，用户确认后才发送一次', () => {
  const app = mount()
  app.send('铁观音是什么茶？')
  assert.equal(app.requests[0].data.supportsFollowUps, true)
  app.fillFollowUp(follow)
  assert.equal(app.draft.value, '')
  app.respond(delta + followDone)
  assert.equal(app.last().followUps[0].question, follow.question)
  app.fillFollowUp(app.last().followUps[0])
  assert.equal(app.draft.value, follow.question)
  assert.equal(app.requests.length, 1)
  app.sendQuestion()
  assert.equal(app.requests.length, 2)
  assert.equal(app.requests[1].data.message, follow.question)
  assert.equal(app.requests[1].data.history.some(turn => turn.content.includes(follow.question)), false)
  app.respond(delta + done)
  assert.equal(app.last().followUps.length, 0)
})

test('保留草稿，重复点击、输入超长都不发送', () => {
  const app = mount()
  app.draft.value = '喜欢清淡的茶'
  app.fillFollowUp(follow)
  app.fillFollowUp(follow)
  assert.equal(app.draft.value, '喜欢清淡的茶\n铁观音怎么泡？')
  assert.equal(app.toasts.at(-1), '该问题已在输入框中')
  app.draft.value = '茶'.repeat(1000)
  app.fillFollowUp(follow)
  assert.equal(app.draft.value.length, 1000)
  assert.equal(app.requests.length, 0)
})

test('问茶异常后迟到的 done 不会展示追问', () => {
  const app = mount()
  app.send('铁观音是什么茶？')
  app.respond(error('SERVICE_UNAVAILABLE') + followDone)
  assert.equal(app.last().followUps.length, 0)
})

test('当天恢复聊天时校验追问，支持旧记录并过滤失败和未完成消息', () => {
  const app = mount()
  const base = { role: 'assistant', followUps: [follow, follow, null] }
  app.restore([{ id: 1, role: 'assistant' }, { ...base, id: 2, pending: true },
    { ...base, id: 3, errorCode: 'SERVICE_UNAVAILABLE' }, { ...base, id: 4 }])
  assert.deepEqual(Array.from(app.messages.value, message => message.followUps.length), [0, 0, 0, 1])
  assert.match(page, /<AiFollowUps\s+v-if="index === messages.length - 1[^"]*!sending[^"]*!message.pending[^"]*message.followUps/)
})

test('积分不足显示安全提示并提供积分中心入口，下一轮只带成功对话', () => {
  const app = mount()
  app.send('推荐一款茶')
  app.respond(delta + done)
  app.send('失败的问题')
  app.respond(error('INSUFFICIENT_POINTS') + done)
  assert.equal(app.last().errorCode, 'INSUFFICIENT_POINTS')
  assert.match(app.last().content, /积分不足/)
  assert.doesNotMatch(app.last().content, /private/)
  assert.equal(app.sending.value, false)
  assert.match(page, /v-if="message.errorCode === 'INSUFFICIENT_POINTS'"[^>]*@tap="goPoints"/)
  app.goPoints()
  assert.equal(app.routes[0], '/pages/points/points')
  app.send('那款怎么泡？')
  assert.deepEqual(Array.from(app.requests.at(-1).data.history, item => item.content), ['推荐一款茶', '铁观音'])
})

test('App 普通 JSON、HTTP 限流、网络中断和未知异常各自显示安全文案', () => {
  const app = mount()
  app.send('A')
  app.respond('{"code":40902,"msg":"private"}')
  assert.equal(app.last().errorCode, 'INSUFFICIENT_POINTS')
  app.send('B')
  app.respond('', 429)
  assert.equal(app.last().errorCode, 'RATE_LIMITED')
  app.send('C')
  app.respond(delta)
  assert.equal(app.last().errorCode, 'STREAM_INTERRUPTED')
  app.send('D')
  app.respond(error('unknown'))
  assert.equal(app.last().errorCode, 'SERVICE_UNAVAILABLE')
  assert.doesNotMatch(app.last().content, /private/)
  app.send('E')
  app.requests.at(-1).fail()
  assert.equal(app.last().errorCode, 'NETWORK_ERROR')
  assert.equal(app.buildHistory().length, 0)
})

test('迟到的登录失效响应不能清除新会话', () => {
  const app = mount()
  app.send('A')
  app.version.value++
  app.respond('', 401)
  assert.equal(app.version.value, 1)
  app.send('B')
  app.respond('{"code":40101,"msg":"private"}')
  assert.equal(app.version.value, 2)
  assert.equal(app.messages.value.length, 1)
  assert.match(app.toasts.at(-1), /登录已失效/)
})

test('近期推荐ID只来自成功问答，去重且不会包含错误响应卡片', () => {
  const app = mount()
  const card = (teaId, name) => ({ teaId, name })
  const finishCards = cards => delta + 'event:done\ndata:' + JSON.stringify({ recommendCards: cards }) + '\n\n'
  app.send('推荐茶')
  app.respond(finishCards([card(1, '龙井'), card(2, '白牡丹')]))
  app.send('还有其他的吗？')
  assert.deepEqual(Array.from(app.requests.at(-1).data.previousRecommendedTeaIds), [1, 2])
  app.respond(finishCards([card(2, '白牡丹'), card(3, '铁观音')]))
  app.send('继续')
  assert.deepEqual(Array.from(app.requests.at(-1).data.previousRecommendedTeaIds), [1, 2, 3])
  app.respond(error('SERVICE_UNAVAILABLE') + finishCards([card(4, '红茶')]))
  app.send('继续')
  assert.deepEqual(Array.from(app.requests.at(-1).data.previousRecommendedTeaIds), [1, 2, 3])
  app.respond(delta + done)
})

test('账号切换清空对话、草稿及历史推荐ID，迟到回包不污染新账号', () => {
  const app = mount()
  app.send('推荐茶')
  app.respond(delta + 'event:done\ndata:{"recommendCards":[{"teaId":1,"name":"龙井"}]}\n\n')
  app.send('还有其他的吗？')
  const old = app.requests.at(-1)
  app.draft.value = '旧账号草稿'
  app.version.value++
  assert.equal(app.messages.value.length, 1)
  assert.equal(app.draft.value, '')
  assert.equal(app.sending.value, false)
  app.send('新账号推荐')
  const current = app.requests.at(-1)
  assert.deepEqual(Array.from(current.data.previousRecommendedTeaIds), [])
  assert.equal(current.data.history.length, 0)
  old.success({ statusCode: 200, data: delta + done })
  assert.equal(app.sending.value, true)
  app.respond(delta + done)
  assert.equal(app.sending.value, false)
})

test('H5 的退款错误不会被流结束回调覆盖', async () => {
  const app = mount(true)
  app.send('A')
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(app.last().errorCode, 'REFUND_FAILED')
  assert.match(app.last().content, /联系管理员/)
  assert.equal(app.sending.value, false)
})

test('推荐卡片随 done 展示，失败时清空', () => {
  const app = mount()
  const cards = [{ teaId: 25, name: '龙井', category: '绿茶', flavors: ['清香'], brewTemp: 85, brewTime: 90 }]
  const doneWithCards = 'event:done\ndata:' + JSON.stringify({ recommendCards: cards }) + '\n\n'

  app.send('推荐一款茶')
  app.respond(delta + doneWithCards)

  assert.equal(app.requests.at(-1).data.supportsRecommendCards, true)
  assert.deepEqual(app.last().recommendCards, [{
    teaId: 25, name: '龙井', category: '绿茶', imageUrl: '',
    flavors: ['清香'], caffeine: '', brewTemp: 85, brewTime: 90
  }])

  app.send('再推荐一款')
  app.respond(delta + error('SERVICE_UNAVAILABLE') + doneWithCards)
  assert.equal(app.last().recommendCards.length, 0)
})

test('详情按钮只打开弹窗，泡法按钮只填入问题，不自动发送', () => {
  const app = mount()
  const card = { teaId: 7, name: '西湖龙井', brewTemp: 85, brewTime: 90 }

  app.showTeaDetail(card)
  assert.equal(app.detailTea.value.name, '西湖龙井')
  assert.equal(app.requests.length, 0)
  app.closeTeaDetail()
  assert.equal(app.detailTea.value, null)

  app.fillBrewQuestion(card)
  assert.equal(app.requests.length, 0)
  assert.equal(app.draft.value, '西湖龙井怎么泡？')
  assert.equal(app.toasts.at(-1), '已填入输入框，请确认后发送')
})


test('App 完成事件无结束符，重复 done 不覆盖成功状态', () => {
  const app = mount()
  app.send('A')
  app.respond(delta + done + 'event:done\ndata:{bad}\n\n')
  assert.equal(app.last().content, '铁观音')
  assert.equal(app.sending.value,false)
  app.send('B')
  app.respond(delta + done.trimEnd())
  assert.equal(app.last().content, '铁观音')
  assert.equal(app.last().pending,false)
})

test('App JSON 损坏、空响应、错误 delta/done 均能结束并重新发送', () => {
  const app = mount()
  for(const wire of [delta+'event:done\ndata:{oops}\n\n'+done,
    null, 'event:delta\ndata:{"content":123}\n\n', delta+'event:done\ndata:null\n\n']) {
    app.send('测试')
    app.respond(wire)
    assert.equal(app.last().errorCode,'SSE_PARSE_ERROR')
    assert.equal(app.last().pending,false)
    assert.equal(app.sending.value,false)
    assert.equal(app.last().recommendCards.length,0)
  }
  app.send('重试')
  app.respond(delta+done)
  assert.equal(app.last().content,'铁观音')
})

test('页面 done 回调异常时不留下卡片或推荐凭证，允许重新提问', () => {
  let fail = false
  const app = mount(false, { normalizeAnswerSources(value) {
    if (fail) throw new Error('callback')
    return normalizeAnswerSources(value)
  } })
  app.send('A')
  fail = true
  app.respond(delta+'event:done\ndata:{"recommendationState":"partial","recommendCards":[{"teaId":1,"name":"龙井"}]}\n\n')
  assert.equal(app.last().errorCode,'CALLBACK_ERROR')
  assert.equal(app.last().recommendationState,null)
  assert.equal(app.last().recommendCards.length,0)
  assert.equal(app.sending.value,false)
  assert.equal(app.cached().at(-1).errorCode,'CALLBACK_ERROR')
  fail = false
  app.send('B')
  app.respond(delta+done)
  assert.equal(app.last().content,'铁观音')
})

const tick = () => new Promise(resolve => setImmediate(resolve))
const sseResponse = stream => new Response(stream, {headers:{'Content-Type':'text/event-stream'}})
test('H5 中文及 emoji 逐字节传输，done 后主动释放未关闭流并恢复历史', async () => {
  let cancelled = false
  const wire = 'event:delta\r\ndata:{"content":"龙井茶🍵"}\r\n\r\n'+
    'event:done\r\ndata:{"recommendCards":[{"teaId":1,"name":"龙井"}],"sources":["TEA_CATALOG"]}\r\n\r\n'+done
  const bytes = new TextEncoder().encode(wire)
  const app = mount(true, { fetch: async () => sseResponse(new ReadableStream({
    start(controller) { for(const byte of bytes) controller.enqueue(Uint8Array.of(byte)) },
    cancel() { cancelled = true }
  })) })
  app.send('A')
  await tick()
  assert.equal(app.last().content,'龙井茶🍵')
  assert.equal(app.last().recommendCards[0].teaId,1)
  assert.equal(app.sending.value,false)
  assert.equal(cancelled,true)
  const restored = mount()
  restored.restore(app.cached())
  assert.equal(restored.last().content,'龙井茶🍵')
  assert.equal(restored.last().sources[0],'TEA_CATALOG')
})

test('H5 收到部分回答后网络断开，结束生成并允许重新提问', async () => {
  let controller
  let call = 0
  const app = mount(true,{fetch: async () => ++call === 1
    ? sseResponse(new ReadableStream({start(c){controller=c;c.enqueue(new TextEncoder().encode(delta))}}))
    : sseResponse(delta+done)})
  app.send('A')
  await tick()
  assert.equal(app.last().content,'铁观音')
  assert.equal(app.sending.value,true)
  controller.error(new Error('network'))
  await tick()
  assert.equal(app.last().errorCode,'STREAM_INTERRUPTED')
  assert.equal(app.sending.value,false)
  app.send('B')
  await tick()
  assert.equal(app.last().content,'铁观音')
  assert.equal(app.sending.value,false)
})

test('H5 EOF 缺 done、JSON 损坏和不完整 UTF-8 分别正确报错', async () => {
  for(const [body,code] of [[delta,'STREAM_INTERRUPTED'],
    [delta+'event:done\ndata:{broken}\n\n','SSE_PARSE_ERROR'],
    [Uint8Array.of(0xe9,0xbe),'SSE_PARSE_ERROR']]) {
    const app=mount(true,{fetch:async()=>sseResponse(body)})
    app.send('A')
    await tick()
    assert.equal(app.last().errorCode,code)
    assert.equal(app.sending.value,false)
  }
})

test('App 请求超时可以重试', () => {
  const app=mount()
  app.send('A')
  app.requests.at(-1).fail({errMsg:'request:fail timeout'})
  assert.equal(app.last().errorCode,'READ_TIMEOUT')
  assert.equal(app.sending.value,false)
  app.send('B')
  app.respond(delta+done)
  assert.equal(app.last().content,'铁观音')
})

test('游客问茶登录后保留草稿，不自动发送，切换账号清空', () => {
  const app = mount()
  app.token.value = ''
  app.version.value++
  app.send('今天喝什么茶？')
  assert.match(decodeURIComponent(app.routes.at(-1)), /redirect=\/pages\/ai-chat\/chat/)
  app.token.value = mockToken
  app.version.value++
  assert.equal(app.draft.value, '今天喝什么茶？')
  assert.equal(app.requests.length, 0)
  app.version.value++
  assert.equal(app.draft.value, '')
})

test('问茶登录优先返回原页，直接打开登录则重定向，首页仍使用 switchTab', async () => {
  const login = (await read('../src/pages/login/login.vue')).split('<script setup>')[1].split('</script>')[0]
  const calls = []
  const pages = [{ route: 'pages/ai-chat/chat' }, { route: 'pages/login/login' }]
  const app = runInNewContext(login.replace(/^import .*$/gm, '') + '\n;({ redirect, returnAfterLogin })', {
    ref, reactive, computed: () => {}, onLoad() {}, useUserStore: () => ({}), getCurrentPages: () => pages,
    uni: { navigateBack: () => calls.push('back'), redirectTo: o => calls.push(o.url), switchTab: o => calls.push('tab' + o.url) }
  })
  app.redirect.value = '/pages/ai-chat/chat'
  app.returnAfterLogin()
  pages.shift()
  app.returnAfterLogin()
  app.redirect.value = '/pages/home/home'
  app.returnAfterLogin()
  assert.deepEqual(calls, ['back', '/pages/ai-chat/chat', 'tab/pages/home/home'])
})

test('等待较久时提示，手动停止后恢复问题且忽略迟到的回答', () => {
  let slow
  const app = mount(false, { setTimeout(fn, ms) { if (ms === 8000) slow = fn } })
  app.send('想喝红茶')
  slow()
  assert.equal(app.slowReply.value, true)
  app.stopWaiting()
  app.respond(delta + done)
  assert.equal(app.last().errorCode, 'WAIT_CANCELLED')
  assert.equal(app.draft.value, '想喝红茶')
  assert.equal(app.sending.value, false)
  assert.equal(app.slowReply.value, false)
})

test('H5 客户端 65 秒总超时终止读取，迟到中止不覆盖提示并允许重试', async () => {
  let fireTimeout
  let timeoutMs
  let aborted = false
  let attempt = 0
  const app=mount(true,{
    setTimeout(callback,ms) {
      if(ms===65_000){fireTimeout=callback;timeoutMs=ms;return 'stream-timeout'}
      return setTimeout(callback,ms)
    },
    clearTimeout(id){if(id!=='stream-timeout')clearTimeout(id)},
    fetch: async(_url,options) => {
      if(++attempt===1) return sseResponse(new ReadableStream({
        start(controller) {
          controller.enqueue(new TextEncoder().encode(delta))
          options.signal.addEventListener('abort',() => {aborted=true;controller.error(new Error('aborted'))})
        }
      }))
      return sseResponse(delta+done)
    }
  })
  app.send('A')
  await tick()
  assert.equal(timeoutMs,65_000)
  assert.equal(app.sending.value,true)
  fireTimeout()
  await tick()
  assert.equal(aborted,true)
  assert.equal(app.last().errorCode,'READ_TIMEOUT')
  assert.equal(app.sending.value,false)
  app.send('B')
  await tick()
  assert.equal(app.last().content,'铁观音')
  assert.equal(app.last().pending,false)
})

function assertDisabled(app) {
  assert.equal(app.token.value, '')
  assert.equal(app.sending.value, false)
  assert.equal(app.messages.value.length, 1)
  assert.deepEqual(app.cached(), [])
  assert.equal(app.authClears(), 1)
  assert.equal(app.recordClears(), 1)
  assert.ok(app.removed.includes('user'))
  assert.deepEqual(app.toasts, ['账号已停用，请联系管理员'])
}

for (const status of [200, 401]) {
  for (const code of [40103, '40103']) {
    test('App HTTP '+status+' 账号停用 '+typeof code+'：清会话且只提示一次', () => {
      const app = mount()
      app.send('先正常回答')
      app.respond(delta + done)
      app.send('停用后提问')
      const req = app.requests.at(-1)
      const body = JSON.stringify({code, msg:'private-upstream'})
      app.respond(body, status)
      req.success({statusCode:status, data:body})
      req.fail({statusCode:status, data:body})
      assertDisabled(app)
      app.send('游客提问')
      assert.equal(app.requests.length, 2)
      assert.match(app.routes.at(-1), /pages\/login\/login/)
    })
    test('H5 HTTP '+status+' 账号停用 '+typeof code, async () => {
      const app = mount(true, {fetch: async () => new Response(JSON.stringify({code}), {
        status, headers:{'Content-Type':'application/json;charset=UTF-8'}
      })})
      app.send('问茶')
      await tick()
      assertDisabled(app)
    })
  }
}

test('App fail 回调携带 40103 仍识别账号停用', () => {
  const app = mount()
  app.send('问题')
  app.requests.at(-1).fail({statusCode:401, data:{code:40103}})
  assertDisabled(app)
})

for (const code of [40103, '40103', 'ACCOUNT_DISABLED']) {
  test('SSE 停用错误 '+String(code)+' 中断回答并忽略迟到 done', () => {
    const app = mount()
    app.send('问题')
    app.respond(delta + error(code) + done)
    assertDisabled(app)
  })
}

test('普通 401、40101 与 SSE LOGIN_EXPIRED 正确提示重新登录', () => {
  for (const [data,status] of [['',401],['{"code":40101}',200],
    ['{"code":"40101"}',401], [error('LOGIN_EXPIRED'),200]]) {
    const app = mount()
    app.send('问题')
    app.respond(data,status)
    assert.equal(app.token.value,'')
    assert.equal(app.sending.value,false)
    assert.deepEqual(app.toasts,['登录已失效，请重新登录。'])
    assert.equal(app.authClears(),1)
  }
})

test('网络错误保留 token、账号版本、旧聊天，不显示退出登录提示', () => {
  const app = mount()
  app.send('正常问题')
  app.respond(delta+done)
  app.send('失败问题')
  app.requests.at(-1).fail({errMsg:'network disconnected'})
  assert.equal(app.last().errorCode,'NETWORK_ERROR')
  assert.equal(app.token.value,mockToken)
  assert.equal(app.version.value,0)
  assert.equal(app.recordClears(),0)
  assert.deepEqual(app.toasts,[])
  assert.ok(app.cached().some(m=>m.content==='铁观音'))
  assert.equal(app.sending.value,false)
})

test('旧账号停用响应不影响新账号及其在途问答', () => {
  const app = mount()
  app.send('旧账号')
  const old = app.requests.at(-1)
  app.token.value = 'new-account'
  app.version.value++
  app.send('新账号')
  old.success({statusCode:401,data:'{"code":40103}'})
  old.fail({statusCode:401,data:'{"code":40103}'})
  assert.equal(app.token.value,'new-account')
  assert.equal(app.version.value,1)
  assert.equal(app.authClears(),0)
  assert.equal(app.recordClears(),0)
  assert.equal(app.sending.value,true)
  assert.deepEqual(app.toasts,[])
  app.respond(delta+done)
  assert.equal(app.last().content,'铁观音')
})

test('H5 旧账号停用响应和同 token 重新登录后的旧请求均被忽略', async () => {
  let resolveOld
  const old = new Promise(resolve=>{resolveOld=resolve})
  let count=0
  const app=mount(true,{fetch:async()=>++count===1 ? old : sseResponse(delta+done)})
  app.send('旧问题')
  app.version.value++
  app.send('新问题')
  resolveOld(new Response('{"code":40103}',{status:401,headers:{'Content-Type':'application/json'}}))
  await tick()
  assert.equal(app.token.value,mockToken)
  assert.equal(app.version.value,1)
  assert.equal(app.authClears(),0)
  assert.deepEqual(app.toasts,[])
  assert.equal(app.last().content,'铁观音')
})

test('H5 中途收到 SSE 停用事件释放连接、清会话，仅显示一次停用提示', async () => {
  let cancelled = false
  const app=mount(true,{fetch:async()=>sseResponse(new ReadableStream({
    start(c){c.enqueue(new TextEncoder().encode(delta+error('ACCOUNT_DISABLED')+done))},
    cancel(){cancelled=true}
  }))})
  app.send('问题')
  await tick()
  assertDisabled(app)
  assert.equal(cancelled,true)
})
