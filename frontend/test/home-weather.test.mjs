import { useRecommendBatch } from '../src/composables/useRecommendBatch.js'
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
    weather.value = initialWeather
    ;({ weather, reading, weatherLoading, climateText, updateText, weatherTitle, loadWeather })
  `, {
    initialWeather: reading,
    getWeather,
    ref: Vue.ref,
    computed: Vue.computed,
    watch: () => {},
    onLoad: () => {},
    onShow: () => {},
    onHide: () => {},
    onPullDownRefresh: () => {},
    useLocationStore: () => ({}),
    useUserStore: () => ({}),
    authSessionVersion: Vue.ref(0),
    useRecommendBatch, useTeaFavorite: () => ({}),
    uni: { showToast: () => {} }
  })
  if (getWeather) await loadWeather()
  return renderToString(Vue.createSSRApp({ setup: () => bindings, render }))
}

function mountLocation(getCurrentLocation) {
  let dialog
  const location = { revision: 1, city: '泉州市', setLocation(value) { this.city = value.city } }
  const app = runInNewContext(script + '\n;({ useCurrentLocation, chooseCity, cityPickerVisible, locating })', {
    getCurrentLocation, setTimeout, clearTimeout, getLocationErrorMessage: () => '定位失败',
    ref: Vue.ref, computed: Vue.computed, watch() {}, onLoad() {}, onShow() {}, onHide() {}, onPullDownRefresh() {},
    useLocationStore: () => location, useUserStore: () => ({}), authSessionVersion: Vue.ref(0),
    useRecommendBatch, useTeaFavorite: () => ({}), uni: { showModal(options) { dialog = options } }
  })
  return { ...app, location, confirm: () => dialog.success({ confirm: true }) }
}

test('定位失败时保留原城市，确认后打开城市选择器', async () => {
  const app = mountLocation(async () => { throw new Error('permission denied') })
  await app.useCurrentLocation()
  assert.equal(app.locating.value, false)
  assert.equal(app.location.city, '泉州市')
  app.confirm()
  assert.equal(app.cityPickerVisible.value, true)
})

test('手动选择城市后忽略迟到的定位结果', async () => {
  let resolve
  const app = mountLocation(() => new Promise(done => { resolve = done }))
  const pending = app.useCurrentLocation()
  app.chooseCity()
  resolve({ city: '北京市' })
  await pending
  assert.equal(app.location.city, '泉州市')
})

test('天气降级不把占位温度、湿度或气候显示为观测值', async () => {
  const html = await showWeather({
    source: 'fallback', temperature: 22, humidity: 60, climateTag: 'mild',
    updatedAt: '2026-01-01T12:00:00+08:00'
  })

  assert.match(html, /天气暂不可用/)
  assert.match(html, /--°C/)
  assert.match(html, /下拉刷新可重试/)
  assert.doesNotMatch(html, /22°C|60%|温和|数据时间|此刻天气/)
})

test('首次请求离线时停止展示加载提示', async () => {
  const html = await showWeather(null, async () => { throw new Error('offline') })
  assert.match(html, /天气暂不可用/)
  assert.doesNotMatch(html, /正在获取天气|数据时间/)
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
  assert.match(html, /60%/)
  assert.match(html, /温和/)
  assert.match(html, /01-01 08:25/)
})

function mountHome(getRecommend, getWeather, location = { city: '泉州', restore() {} }) {
  let init
  const state = runInNewContext(script + '\n;({ weather, recommendError, recommendData, weatherLoading })', {
    ref: Vue.ref, computed: Vue.computed, watch: Vue.watch, onLoad(fn) { init = fn },
    onShow() {}, onHide() {}, onPullDownRefresh() {},
    useLocationStore: () => location,
    useUserStore: () => ({ isLoggedIn: false }),
    useRecommendBatch, useTeaFavorite: () => ({ loadFavoriteStatus: async () => {} }),
    authSessionVersion: Vue.ref(0), uni: { showToast() {} }, getRecommend, getWeather
  })
  return { init, ...state }
}

test('首页复用推荐天气，旧的兜底响应不能覆盖新天气', async () => {
  const pending = Promise.withResolvers()
  let calls = 0
  let result = { weather: null, recommendations: [] }
  const location = Vue.reactive({ city: '泉州', restore() {} })
  const app = mountHome(async () => result, () => { calls++; return pending.promise }, location)
  const first = app.init()
  await new Promise(resolve => setImmediate(resolve))
  assert.equal(calls, 1)
  result = { weather: { city: '厦门' }, recommendations: [] }
  location.city = '厦门'
  await new Promise(resolve => setImmediate(resolve))
  pending.resolve({ city: '泉州' })
  await first
  assert.equal(calls, 1)
  assert.equal(app.weather.value.city, '厦门')
  assert.equal(app.weatherLoading.value, false)
})

test('推荐失败时独立获取天气，保留推荐重试入口', async () => {
  const app = mountHome(async () => { throw Error('offline') }, async () => ({ city: '泉州' }))
  await app.init()
  assert.equal(app.weather.value.city, '泉州')
  assert.equal(app.recommendError.value, true)
})

test('恢复上次手选城市时只请求一次推荐，切换后立即刷新', async () => {
  const cities = []
  const location = Vue.reactive({
    city: '北京',
    restore() { this.city = '泉州'; this.locationSource = 'MANUAL' }
  })
  const app = mountHome(async ({ city }) => {
    cities.push(city)
    return { weather: { city }, recommendations: [] }
  }, undefined, location)
  await app.init()
  assert.deepEqual(cities, ['泉州'])
  location.city = '厦门'
  await Vue.nextTick()
  assert.deepEqual(cities, ['泉州', '厦门'])
})
