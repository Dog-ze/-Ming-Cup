import { useRecommendBatch } from '../src/composables/useRecommendBatch.js'
import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { compile } from '@vue/compiler-dom'
import * as Vue from 'vue'
import { renderToString } from 'vue/server-renderer'
import { describeTea } from '../src/utils/recommend-reasons.mjs'

const codes = ['POSITIVE_FEEDBACK', 'FLAVOR_MATCH', 'WEATHER_MATCH', 'STRENGTH_MATCH', 'PURPOSE_MATCH']
const tea = {
  name: '西湖龙井', category: '绿茶', flavorTags: ['清淡鲜爽', '清淡鲜爽', null],
  brewTemp: 85, brewTime: 30,
  reasonTags: [...codes].reverse().concat(['UNKNOWN', 'FLAVOR_MATCH']),
  reasonDetails: codes.map(code => ({ code, description: '说明 ' + code }))
}

test('卡片优先显示反馈、口味和天气，详细依据不截断', () => {
  const info = describeTea(tea)
  assert.deepEqual(info.tags.map(t => t.code), codes.slice(0, 3))
  assert.deepEqual(info.details.map(d => d.code), codes)
  assert.equal(info.summary, '说明 POSITIVE_FEEDBACK')
  assert.deepEqual(info.flavors, ['清淡鲜爽'])
  assert.match(info.brew, /85℃.*30 秒/)
})

test('无依据不推测标签，单独缺温度或时间仍展示有效建议', () => {
  assert.deepEqual(describeTea({ ...tea, reasonTags: [] }).details, [])
  assert.equal(describeTea({ brewTemp: 101, brewTime: 20 }).brew, '浸泡 20 秒')
  assert.equal(describeTea({ brewTemp: 85, brewTime: -1 }).brew, '建议水温 85℃')
  assert.equal(describeTea({ reason: '旧版', score: 99 }).summary, '')
})

test('首页选择、关闭、切换茶叶均复用当前列表，刷新后清除旧依据', async () => {
  const page = await readFile(new URL('../src/pages/home/home.vue', import.meta.url), 'utf8')
  const script = page.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')
  const noop = () => {}
  const state = runInNewContext(script + '\n;({ recommendData, selectedTea })', {
    ref: Vue.ref, computed: Vue.computed, watch: Vue.watch,
    authSessionVersion: Vue.ref(0),
    useLocationStore: () => ({}), useUserStore: () => ({}), useRecommendBatch, useTeaFavorite: () => ({}),
    onHide: noop, onLoad: noop, onShow: noop, onPullDownRefresh: noop
  })
  // 执行首页模板中的真实事件处理代码，不需要加载其余页面组件。
  const handler = name => {
    const expression = page.match(new RegExp('@' + name + '="([^"]+)"'))[1]
    const { code } = compile('<button @tap="' + expression + '"/>', { prefixIdentifiers: true })
    const render = new Function('Vue', code)(Vue)
    return recommendation => render(Vue.proxyRefs({ ...state, recommendation }), []).props.onTap()
  }
  const explain = handler('explain')
  const close = handler('close')
  state.recommendData.value = { recommendations: [tea, { name: '白牡丹' }] }
  const original = state.recommendData.value
  explain(original.recommendations[0])
  assert.equal(state.selectedTea.value, original.recommendations[0])
  close()
  assert.equal(state.selectedTea.value, null)
  assert.equal(state.recommendData.value, original)
  explain(original.recommendations[1])
  assert.equal(state.selectedTea.value.name, '白牡丹')
  state.recommendData.value = null
  assert.equal(state.selectedTea.value, null)
})

test('弹窗渲染当前茶的所有依据，切换茶叶后缺失项显示提示', async () => {
  const source = await readFile(new URL('../src/pages/home/components/RecommendReasonPopup.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(source, /@\/api\/|uni\.request|fetch\(/)
  const { code } = compile(source.split('<template>')[1].split('</template>')[0], {
    prefixIdentifiers: true, isCustomElement: () => true
  })
  const render = new Function('Vue', code)(Vue)
  const show = item => renderToString(Vue.createSSRApp({
    setup: () => ({ info: describeTea(item), emit() {}, noop() {} }), render
  }))
  const first = await show(tea)
  for (const code of codes) assert.ok(first.includes('说明 ' + code))
  assert.match(first, /西湖龙井/)
  const next = await show({ name: '白牡丹' })
  assert.match(next, /白牡丹/)
  assert.match(next, /暂无详细推荐依据/)
  assert.match(next, /暂无冲泡参数/)
  assert.doesNotMatch(next, /西湖龙井|85℃|POSITIVE_FEEDBACK/)
})
