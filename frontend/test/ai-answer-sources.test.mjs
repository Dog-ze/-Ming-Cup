import test from 'node:test'
import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { runInNewContext } from 'node:vm'
import { normalizeAnswerSources, getAnswerSourceLabel } from '../src/utils/ai-answer-sources.mjs'

test('个人收藏来源仅在后端明确返回时展示', () => {
  assert.deepEqual(normalizeAnswerSources(['AI_GENERAL', 'USER_FAVORITES', 'TEA_CATALOG']),
    ['TEA_CATALOG', 'USER_FAVORITES'])
  assert.equal(getAnswerSourceLabel('USER_FAVORITES'), '个人收藏')
  assert.deepEqual(normalizeAnswerSources(['TEA_CATALOG']), ['TEA_CATALOG'])
})

test('品茶记录来源仅在后端明确返回时展示', () => {
  assert.deepEqual(normalizeAnswerSources(['AI_GENERAL', 'USER_TEA_RECORDS', 'USER_FAVORITES']),
    ['USER_FAVORITES', 'USER_TEA_RECORDS'])
  assert.equal(getAnswerSourceLabel('USER_TEA_RECORDS'), '品茶记录')
  assert.deepEqual(normalizeAnswerSources(['USER_PREFERENCE']), ['USER_PREFERENCE'])
})

test('推荐反馈来源仅在后端明确返回时展示', () => {
  assert.deepEqual(normalizeAnswerSources(['AI_GENERAL', 'USER_RECOMMEND_FEEDBACK', 'TEA_CATALOG']),
    ['TEA_CATALOG', 'USER_RECOMMEND_FEEDBACK'])
  assert.equal(getAnswerSourceLabel('USER_RECOMMEND_FEEDBACK'), '推荐反馈')
  assert.deepEqual(normalizeAnswerSources(['TEA_CATALOG']), ['TEA_CATALOG'])
})

test('去重并按固定顺序展示可信标签，不和通用知识混用', () => {
  const codes = normalizeAnswerSources(['AI_GENERAL', 'LOCAL_WEATHER', 'TEA_CATALOG',
    'USER_PREFERENCE', 'TEA_CATALOG', 'UNKNOWN', 'constructor', '__proto__', null, 1])
  assert.deepEqual(codes, ['TEA_CATALOG', 'USER_PREFERENCE', 'LOCAL_WEATHER'])
  assert.deepEqual(codes.map(getAnswerSourceLabel), ['茶库资料', '个人偏好', '当地天气'])
  assert.equal(getAnswerSourceLabel('AI_GENERAL'), 'AI 通用知识')
  assert.equal(getAnswerSourceLabel('toString'), '')
})

test('未知来源和旧接口不补标签，通用知识必须显式传入', () => {
  for (const value of [null, undefined, {}, 'TEA_CATALOG', ['DATABASE'], [false]]) {
    assert.deepEqual(normalizeAnswerSources(value), [])
  }
  assert.deepEqual(normalizeAnswerSources([' AI_GENERAL ']), ['AI_GENERAL'])
})

const source = await readFile(new URL('../src/store/location.js', import.meta.url), 'utf8')
function locationStore(saved) {
  const store = runInNewContext(source.replace(/^import .*$/gm, '').replace('export const', 'const') +
    '\nuseLocationStore', {
    defineStore: (_, options) => Object.assign(options.state(), options.actions),
    uni: { getStorageSync: () => saved, setStorageSync: (_, data) => { saved = data } }
  })
  store.restore()
  return store
}

test('初始位置、注册默认城市和旧缓存中的默认北京均未确认', () => {
  const store = locationStore()
  assert.equal(store.locationConfirmed, false)
  store.setLocation({ city: '北京市', longitude: null, latitude: null })
  store.restore()
  assert.equal(store.locationConfirmed, false)
  assert.equal(locationStore({ city: '北京市' }).locationConfirmed, false)
})

test('主动选北京和真实定位可以确认，显式未确认优先于坐标', () => {
  const store = locationStore()
  store.setLocation({ city: '北京市', locationConfirmed: true })
  store.locationConfirmed = false
  store.restore()
  assert.equal(store.locationConfirmed, true)
  const coords = { city: '北京市', longitude: 116.4, latitude: 39.9 }
  assert.equal(locationStore(coords).locationConfirmed, true)
  assert.equal(locationStore({ ...coords, locationConfirmed: false }).locationConfirmed, false)
  store.setLocation(coords)
  assert.equal(store.locationConfirmed, true)
  store.setLocation({ city: '北京市' })
  assert.equal(store.locationConfirmed, false)
})
