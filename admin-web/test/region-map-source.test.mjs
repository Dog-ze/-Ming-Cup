import assert from 'node:assert/strict'
import test from 'node:test'
import { PROVINCES } from '../src/utils/region-map.js'
import {
  loadProvinceMap, topologyToGeoJson, ONLINE_PROVINCE_MAP_URL,
} from '../src/utils/region-map-source.js'

// 合成拓扑仅作为测试数据，不能用作真实地理地图。
function fixture() {
  return {
    type: 'Topology',
    transform: { scale: [0.1, 0.1], translate: [100, 20] },
    objects: { default: {
      type: 'GeometryCollection',
      geometries: PROVINCES.map((region, i) => ({
        type: 'Polygon', properties: { code: region.code, name: region.name }, arcs: [[i]],
      })).concat({ type: 'LineString', properties: { name: '附属边界' }, arcs: [34, -36] }),
    } },
    arcs: PROVINCES.map((_, i) => [[i, 0], [1, 0], [0, 1], [-1, 0], [0, -1]])
      .concat([[[0, 0], [1, 1]], [[2, 2], [-1, -1]]]),
  }
}
const json = (data) => ({ ok: true, json: async () => data })

test('拓扑坐标增量转换、几何集合和反向共享线段正确处理', () => {
  const geojson = topologyToGeoJson(fixture())
  assert.equal(geojson.features.length, 35)
  assert.equal(geojson.features[0].properties.code, '110000')
  assert.deepEqual(geojson.features[0].geometry.coordinates[0],
    [[100, 20], [100.1, 20], [100.1, 20.1], [100, 20.1], [100, 20]])
  assert.deepEqual(geojson.features.at(-1).geometry.coordinates,
    [[100, 20], [100.1, 20.1], [100.2, 20.2]])
})

test('本地有效地图优先，不发起外部请求', async () => {
  const urls = []
  const result = await loadProvinceMap({
    localUrl: '/maps/china-provinces.geojson',
    fetcher: async (url) => { urls.push(url); return json(topologyToGeoJson(fixture())) },
  })
  assert.equal(result.source, 'local')
  assert.deepEqual(urls, ['/maps/china-provinces.geojson'])
})

test('本地缺失时在线加载，完整省份匹配且不携带凭证或来源地址', async () => {
  const calls = []
  const result = await loadProvinceMap({
    localUrl: '/maps/china-provinces.geojson',
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return url === ONLINE_PROVINCE_MAP_URL ? json(fixture()) : { ok: false }
    },
  })
  assert.equal(result.source, 'online')
  assert.equal(calls.length, 2)
  assert.equal(calls[1].url, ONLINE_PROVINCE_MAP_URL)
  assert.equal(calls[1].options.credentials, 'omit')
  assert.equal(calls[1].options.referrerPolicy, 'no-referrer')
  assert.equal(result.data.features.find((feature) => feature.properties.code === '320000').properties.mapKey, '320000')
})

test('本地返回错误 HTML 时继续在线加载，在线缺省份时拒绝显示', async () => {
  const missing = fixture()
  missing.objects.default.geometries.shift()
  await assert.rejects(loadProvinceMap({
    localUrl: '/map',
    fetcher: async (url) => url === '/map'
      ? { ok: true, json: async () => { throw new SyntaxError('HTML') } }
      : json(missing),
  }), /缺少地区/)
})

test('切换页面或重试取消时，不继续发起在线请求', async () => {
  const controller = new AbortController()
  const calls = []
  await assert.rejects(loadProvinceMap({
    localUrl: '/map', signal: controller.signal,
    fetcher: async (url) => { calls.push(url); controller.abort(); return { ok: false } },
  }), { name: 'AbortError' })
  assert.deepEqual(calls, ['/map'])
})

test('本地请求超时自动尝试在线接口；两边失败后组件可回退', async () => {
  const calls = []
  await assert.rejects(loadProvinceMap({
    localUrl: '/map', localTimeout: 5, onlineTimeout: 5,
    fetcher: async (url, options) => {
      calls.push(url)
      return new Promise((_, reject) => {
        options.signal.addEventListener('abort', () => reject(options.signal.reason), { once: true })
      })
    },
  }), /在线地图加载失败/)
  assert.deepEqual(calls, ['/map', ONLINE_PROVINCE_MAP_URL])
})
