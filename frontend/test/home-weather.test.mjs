import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { compile } from '@vue/compiler-dom'
import * as Vue from 'vue'
import { renderToString } from 'vue/server-renderer'

const page = await readFile(new URL('../src/pages/home/home.vue', import.meta.url), 'utf8')
const weatherCard = page.slice(
  page.indexOf('<view class="weather-card">'),
  page.indexOf('<view class="recommend-placeholder">')
).trim()
const { code } = compile(weatherCard, {
  prefixIdentifiers: true,
  isCustomElement: tag => ['view', 'text', 'image'].includes(tag)
})
const render = new Function('Vue', code)(Vue)
const script = page.split('<script setup>')[1].split('</script>')[0].replace(/^import .*$/gm, '')

async function showWeather(reading, getWeather) {
  const { loadWeather, ...bindings } = runInNewContext(script + `
    weather.value = reading
    ;({ weather, climateText, updateText, weatherTitle, loadWeather })
  `, {
    reading,
    getWeather,
    ref: Vue.ref,
    computed: Vue.computed,
    watch: () => {},
    onLoad: () => {},
    onShow: () => {},
    onPullDownRefresh: () => {},
    useLocationStore: () => ({}),
    useUserStore: () => ({}),
    authSessionVersion: Vue.ref(0),
    useTeaFavorite: () => ({}),
    uni: { showToast: () => {} }
  })
  if (getWeather) await loadWeather()
  return renderToString(Vue.createSSRApp({ setup: () => bindings, render }))
}

test('默认天气清楚标示数据来源并且没有更新时间', async () => {
  const html = await showWeather({
    source: 'fallback', temperature: 22, humidity: 60, climateTag: 'mild',
    updatedAt: '2026-01-01T12:00:00+08:00'
  })

  assert.match(html, /class="weather-label">默认天气</)
  assert.match(html, /22°C/)
  assert.doesNotMatch(html, /刚刚|数据时间|此刻天气/)
})

test('降级缓存标示历史天气并显示原天气数据时间', async () => {
  const html = await showWeather({
    source: 'stale_cache', temperature: 19, humidity: 60, climateTag: 'mild',
    updatedAt: '2026-01-01T08:25:00+08:00'
  })

  assert.match(html, /class="weather-label">历史天气</)
  assert.match(html, /数据时间/)
  assert.match(html, /01-01 08:25/)
  assert.doesNotMatch(html, /刚刚|此刻天气/)
})

test('可用天气展示数据时间，保留温度为零的天气数据', async () => {
  const html = await showWeather({
    source: 'open-meteo', temperature: 0, humidity: 65, climateTag: 'cold',
    updatedAt: '2025-12-31T23:45:00Z'
  })

  assert.match(html, /class="weather-label">此刻天气</)
  assert.match(html, /0°C/)
  assert.match(html, /01-01 07:45/)
  assert.doesNotMatch(html, /刚刚/)
})

test('天气刷新失败时，上一次的数据降级为历史天气', async () => {
  const html = await showWeather({
    source: 'open-meteo', temperature: 19, humidity: 60, climateTag: 'mild',
    weatherText: '晴', updatedAt: '2026-01-01T08:25:00+08:00'
  }, async () => { throw new Error('offline') })

  assert.match(html, /class="weather-label">历史天气</)
  assert.match(html, /19°C/)
  assert.match(html, /01-01 08:25/)
})
