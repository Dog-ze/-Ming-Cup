import assert from 'node:assert/strict'
import test from 'node:test'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import { effectScope } from 'vue'
import { init, registerMap } from 'echarts'
import {
  MAP_COLORS, PROVINCES, normalizeProvinceCode, isSupportedProvince,
  getProvinceName, prepareProvinceMap, buildMapItems, readRegionMetric,
  getRegionColor, createRegionMapOption,
} from '../src/utils/region-map.js'

const read = (name) => readFile(new URL(`../${name}`, import.meta.url), 'utf8')
const get = (items, code) => items.find((item) => item.name === code)

// 仅用于测试 ECharts 与编码匹配的虚拟几何，不能用于展示真实地理地图。
function fixture() {
  return {
    type: 'FeatureCollection',
    features: PROVINCES.map(({ code }, i) => ({
      type: 'Feature',
      properties: { gb: `156${code}`, name: `测试区域 ${i}` },
      geometry: {
        type: 'Polygon',
        coordinates: [[[i, 0], [i + 0.7, 0], [i + 0.7, 0.7], [i, 0.7], [i, 0]]],
      },
    })),
  }
}

test('统计支持的省份编码与当前后端字典一致', async () => {
  const dictionary = JSON.parse(await read('../backend/src/main/resources/analytics/regions.json'))
  const codes = [...new Set(dictionary.regions.map((row) => row.provinceCode))].sort()
  assert.deepEqual(PROVINCES.filter((item) => item.supported).map((item) => item.code).sort(), codes)
  assert.equal(getProvinceName('320000'), '江苏省')
  assert.equal(isSupportedProvince('810000'), false)
  assert.equal(isSupportedProvince('UNKNOWN'), false)
})

test('行政区编码兼容数字、六位字符串和九位 GB 编码', () => {
  assert.equal(normalizeProvinceCode(320000), '320000')
  assert.equal(normalizeProvinceCode('156320000'), '320000')
  assert.equal(normalizeProvinceCode('320500'), null)
  assert.equal(normalizeProvinceCode('invalid'), null)
})

test('完整地图通过编码匹配并保持原始几何不变', () => {
  const source = fixture()
  source.features[0].properties = { code: '110000', name: '北京' }
  source.features.push({
    type: 'Feature', properties: { name: '附属要素' },
    geometry: { type: 'LineString', coordinates: [[0, 0], [1, 1]] },
  })
  const prepared = prepareProvinceMap(source)
  assert.equal(prepared.features[0].properties.mapKey, '110000')
  assert.equal(prepared.features[0].geometry, source.features[0].geometry)
  assert.equal(prepared.features.length, 35)
  assert.match(prepared.features.at(-1).properties.mapKey, /^extra-/)
  assert.equal(source.features[0].properties.mapKey, undefined)
})

test('拒绝缺少省份、重复编码、冲突编码和无效地图', () => {
  const missing = fixture()
  missing.features.pop()
  assert.throws(() => prepareProvinceMap(missing), /缺少地区/)
  const duplicate = fixture()
  duplicate.features.push(duplicate.features[0])
  assert.throws(() => prepareProvinceMap(duplicate), /重复/)
  const conflicting = fixture()
  conflicting.features[0].properties.adcode = '320000'
  assert.throws(() => prepareProvinceMap(conflicting), /冲突/)
  const invalid = fixture()
  invalid.features[0].geometry = { type: 'Point', coordinates: [0, 0] }
  assert.throws(() => prepareProvinceMap(invalid), /几何格式异常/)
  assert.throws(() => prepareProvinceMap({}), /格式不正确/)
})

test('单用户统计、零数据、缺失数据和样本隐藏各自正确显示', () => {
  assert.deepEqual(readRegionMetric({ recommendUsers: 1 }, 'recommend'), { value: 1, text: '1 人' })
  assert.equal(readRegionMetric({ recommendUsers: 0 }, 'recommend').value, 0)
  assert.equal(readRegionMetric({}, 'recommend').value, null)
  assert.equal(readRegionMetric(null, 'recommend').value, null)
  assert.deepEqual(readRegionMetric({ favoriteUsers: 3, favoriteInsufficientSample: true }, 'favorite'),
    { value: null, text: '样本不足' })
  assert.equal(readRegionMetric({ favoriteUsers: -1 }, 'favorite').value, null)
})

test('每个分级边界着色准确且无效数值不被显示为零', () => {
  for (const [value, color] of [
    [null, MAP_COLORS.unavailable], [-1, MAP_COLORS.unavailable], [0, MAP_COLORS.zero],
    [1, MAP_COLORS.low], [4, MAP_COLORS.low], [5, MAP_COLORS.medium],
    [19, MAP_COLORS.medium], [20, MAP_COLORS.high], [49, MAP_COLORS.high],
    [50, MAP_COLORS.veryHigh],
  ]) assert.equal(getRegionColor(value), color)
})

test('地图通过编码匹配、切换指标、隐藏不足样本并区分未覆盖区域', () => {
  const rows = [
    { provinceCode: '320000', provinceName: '江苏', recommendUsers: 10, favoriteUsers: 2 },
    { provinceCode: '440000', recommendUsers: 4, recommendInsufficientSample: true, favoriteUsers: 0 },
    { provinceCode: '810000', recommendUsers: 99 },
  ]
  const recommend = buildMapItems(rows, 'recommend', '320000')
  const favorite = buildMapItems(rows, 'favorite')
  assert.equal(recommend.length, 34)
  assert.equal(get(recommend, '320000').value, 10)
  assert.equal(get(recommend, '320000').itemStyle.borderWidth, 2.5)
  assert.equal(get(favorite, '320000').value, 2)
  assert.equal(get(recommend, '440000').value, '-')
  assert.equal(get(recommend, '440000').displayText, '样本不足')
  assert.equal(get(favorite, '440000').value, 0)
  assert.equal(get(recommend, '810000').value, '-')
  assert.equal(get(recommend, '110000').value, '-')
})

test('实际 ECharts SSR 可注册、渲染编码地图，tooltip 不泄漏隐藏数值', () => {
  const mapName = 'region-map-test-fixture'
  registerMap(mapName, prepareProvinceMap(fixture()))
  const option = createRegionMapOption(mapName, buildMapItems([
    { provinceCode: '320000', recommendUsers: 1 },
    { provinceCode: '440000', recommendUsers: 123, recommendInsufficientSample: true },
  ]), 'recommend')
  assert.equal(option.series[0].nameProperty, 'mapKey')
  assert.match(option.tooltip.formatter({ name: '320000' }), /江苏省\n推荐人数：1 人/)
  assert.match(option.tooltip.formatter({ name: '440000' }), /样本不足/)
  assert.doesNotMatch(option.tooltip.formatter({ name: '440000' }), /123/)
  assert.equal(option.tooltip.formatter({ name: 'extra-34' }), '')
  const chart = init(null, null, { renderer: 'svg', ssr: true, width: 800, height: 400 })
  try {
    chart.setOption(option)
    assert.match(chart.renderToSVGString(), /<svg/)
    assert.equal(chart.getModel().getSeriesByIndex(0).getData().getName(0), '110000')
  } finally { chart.dispose() }
})

test('地图组件可编译，接入页面并提供缺失地图和请求失败的独立回退', async () => {
  const source = await read('src/views/data/analytics/RegionMap.vue')
  const { descriptor, errors } = parse(source)
  assert.deepEqual(errors, [])
  assert.ok(compileScript(descriptor, { id: 'region-map', inlineTemplate: true }).content)
  assert.match(source, /province-grid/)
  assert.match(source, /maps\/china-provinces\.geojson/)
  assert.match(source, /controller\?\.abort\(\)/)
  assert.match(source, /chart\?\.dispose\(\)/)
  assert.match(source, /返回全国/)
  assert.match(source, /未知地区/)
  const page = await read('src/views/data/RegionalAnalyticsView.vue')
  assert.match(page, /<RegionMap/)
  assert.match(page, /@select-province="handleProvinceSelect"/)
  assert.match(page, /@retry="retryRegionMap"/)
})

test('省份联动实际控制器：全国地图独立请求、切换省份、日期、重置、快速切换', async () => {
  // 把 Vite 别名替换为测试模块 URL，真实使用 Vue 与 useLatestRequest。
  const source = await read('src/views/data/analytics/useAnalyticsPage.js')
  const calls = []
  const fetchers = {
    getAnalyticsOverview: async () => ({}),
    getAnalyticsRegions: async () => ({}),
    getAnalyticsTeaRanking: async () => ({}),
    getAnalyticsCategoryRanking: async () => ({}),
    getAnalyticsConversion: async () => ({}),
    getAnalyticsTrend: async () => ({}),
  }
  for (const name of Object.keys(fetchers)) {
    fetchers[name] = async (params, signal) => {
      calls.push({ name, params: { ...params }, signal })
      return { list: [], total: 0, page: params.page || 1, pageSize: params.pageSize || 10 }
    }
  }
  const key = Symbol.for('ming-region-map-test-fetchers')
  globalThis[key] = fetchers
  const apiModule = 'data:text/javascript,' + encodeURIComponent(
    Object.keys(fetchers).map((name) =>
      `export const ${name} = (...args) => globalThis[Symbol.for('ming-region-map-test-fetchers')].${name}(...args)`).join('\n'),
  )
  const vueUrl = import.meta.resolve('vue')
  const url = (path) => new URL(`../src/${path}`, import.meta.url).href
  const rewritten = source.replace("'vue'", JSON.stringify(vueUrl))
    .replace("'@/api/admin-analytics'", JSON.stringify(apiModule))
    .replace("'@/utils/analytics'", JSON.stringify(url('utils/analytics.js')))
    .replace("'@/utils/region-map'", JSON.stringify(url('utils/region-map.js')))
    .replace("'./useLatestRequest.js'", JSON.stringify(url('views/data/analytics/useLatestRequest.js')))
  const { useAnalyticsPage } = await import('data:text/javascript,' + encodeURIComponent(rewritten))
  const scope = effectScope()
  const page = scope.run(useAnalyticsPage)
  const mapCalls = () => calls.filter((entry) =>
    entry.name === 'getAnalyticsRegions' && entry.params.level === 'province' && entry.params.pageSize === 100)
  try {
    page.refresh()
    assert.equal(mapCalls().length, 1)
    assert.equal(mapCalls()[0].params.provinceCode, undefined)
    page.changeRegionPage(2)
    page.changeConversionPage(2)
    page.selectProvince('320000')
    assert.equal(page.regionPage.value, 1)
    assert.equal(page.conversionPage.value, 1)
    assert.equal(mapCalls().length, 1)
    const details = calls.filter((entry) => entry.params.provinceCode === '320000')
    assert.equal(details.length, 7)
    assert.equal(details.find((entry) => entry.name === 'getAnalyticsRegions').params.level, 'city')
    page.selectProvince('440000')
    assert.ok(details.every((entry) => entry.signal.aborted))
    page.dateRange.value = ['2026-12-01', '2026-12-05']
    page.search()
    assert.equal(page.applied.value.provinceCode, '440000')
    assert.equal(mapCalls().at(-1).params.startDate, '2026-12-01')
    assert.equal(mapCalls().at(-1).params.provinceCode, undefined)
    assert.throws(() => page.selectProvince('810000'), /暂不支持/)
    page.selectProvince('')
    assert.equal(page.applied.value.provinceCode, undefined)
    page.selectProvince('320000')
    page.reset()
    assert.equal(page.applied.value.provinceCode, undefined)
    assert.equal(page.regionLevel.value, 'city')
    const countBefore = mapCalls().length
    const start = page.applied.value.startDate, end = page.applied.value.endDate
    page.applyFilters({
      startDate: start, endDate: end, provinceCode: '320000', cityCode: '320500',
      metric: 'favorite', rankOrder: 'asc', conversionSort: 'convertedUsers',
    })
    assert.equal(mapCalls().length, countBefore)
    const cityDetails = calls.filter((entry) => entry.params.cityCode === '320500')
    assert.equal(cityDetails.length, 7)
    assert.ok(cityDetails.every(({ params }) => params.provinceCode === '320000'
      && params.startDate === start && params.endDate === end))
    const ranking = cityDetails.find(({ name }) => name === 'getAnalyticsRegions')
    assert.equal(ranking.params.sortBy, 'favoriteUsers')
    assert.equal(ranking.params.sortOrder, 'asc')
    assert.equal(cityDetails.find(({ name }) => name === 'getAnalyticsConversion').params.sortBy, 'convertedUsers')
    assert.ok(cityDetails.filter(({ name }) => name === 'getAnalyticsTeaRanking').every(({ params }) => params.sortOrder === 'desc'))
    page.changeRegionLevel('province')
    assert.equal(page.regionLevel.value, 'city')
    page.selectProvince('320000')
    assert.equal(page.applied.value.cityCode, undefined)
    assert.ok(cityDetails.every(({ signal }) => signal.aborted))
  } finally {
    scope.stop()
    delete globalThis[key]
  }
})
