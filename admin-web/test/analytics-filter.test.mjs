import assert from 'node:assert/strict'
import test from 'node:test'
import { readFile } from 'node:fs/promises'
import { parse, compileScript } from 'vue/compiler-sfc'
import { effectScope, nextTick } from 'vue'
import { createRouter, createMemoryHistory } from 'vue-router'
import regionDictionary from '../src/assets/analytics-regions.json' with { type: 'json' }
import {
  PROVINCE_OPTIONS, getCityOptions, isValidCity, formatRegionName,
  defaultAnalyticsFilter, validateAnalyticsFilter, readFilterQuery,
  buildFilterQuery, buildFilterApiParams, sameFilterQuery,
} from '../src/utils/analytics-filter.js'
import { defaultDateRange } from '../src/utils/analytics.js'

const read = (file) => readFile(new URL(`../${file}`, import.meta.url), 'utf8')
const sample = {
  startDate: '2026-11-18', endDate: '2026-12-17',
  provinceCode: '320000', cityCode: '320500',
  metric: 'favorite', rankOrder: 'asc', conversionSort: 'convertedUsers',
}

test('省市下拉字典完整复用后端数据，包含无统计记录的城市', async () => {
  const backend = JSON.parse(await read('../backend/src/main/resources/analytics/regions.json'))
  assert.deepEqual(regionDictionary, backend.regions.map(({ provinceCode, provinceName, cityCode, cityName }) =>
    ({ provinceCode, provinceName, cityCode, cityName })))
  assert.equal(PROVINCE_OPTIONS.length, 32)
  assert.deepEqual(getCityOptions('')[0], undefined)
  assert.equal(getCityOptions('320000')[0].label, '全部城市')
  assert.equal(getCityOptions('320000').find(({ value }) => value === '320500').label, '苏州市')
  assert.ok(isValidCity('320000', '320500'))
  assert.equal(isValidCity('440000', '320500'), false)
  assert.equal(formatRegionName('320000', '320500'), '江苏省 / 苏州市')
  assert.equal(formatRegionName('110000', '110100'), '北京市')
})

test('业务时区快捷日期包含今天，跨月跨年正确', () => {
  const now = new Date('2026-12-31T16:00:00Z')
  assert.deepEqual(defaultDateRange(now, 1), ['2027-01-01', '2027-01-01'])
  assert.deepEqual(defaultDateRange(now, 7), ['2026-12-26', '2027-01-01'])
  assert.deepEqual(defaultDateRange(now, 30), ['2026-12-03', '2027-01-01'])
  assert.equal(defaultAnalyticsFilter(now).metric, 'recommend')
})

test('自定义日期与省市组合校验阻止反向日期、超过90天、跨省城市', () => {
  assert.throws(() => validateAnalyticsFilter({ ...sample, startDate: '2026-12-18' }), /不能晚于/)
  assert.throws(() => validateAnalyticsFilter({ ...sample, startDate: '2026-01-01' }), /不能超过90天/)
  assert.throws(() => validateAnalyticsFilter({ ...sample, provinceCode: '440000' }), /城市不属于/)
  assert.throws(() => validateAnalyticsFilter({ ...sample, provinceCode: '' }), /城市不属于/)
  assert.throws(() => validateAnalyticsFilter({ ...sample, metric: 'conversion' }), /统计指标/)
  assert.throws(() => validateAnalyticsFilter({ ...sample, conversionSort: 'favoriteUsers' }), /排序字段/)
})

test('URL 完整还原日期省市指标排序，API 仅接收业务条件', () => {
  const query = buildFilterQuery(sample)
  assert.deepEqual(readFilterQuery(query), sample)
  assert.deepEqual(buildFilterApiParams(sample), {
    startDate: sample.startDate, endDate: sample.endDate, provinceCode: '320000', cityCode: '320500',
  })
  assert.equal(sameFilterQuery(query, { ...query }), true)
  assert.equal(sameFilterQuery(query, { ...query, cityCode: '320100' }), false)
})

test('非法 URL、重复参数、无效城市自动规范化且不传递额外参数', () => {
  const now = new Date('2026-12-17T03:00:00Z')
  const result = readFilterQuery({
    ...sample, startDate: ['2026-12-01', '2026-12-02'],
    provinceCode: '440000', cityCode: '320500',
    metric: 'invalid', rankOrder: 'invalid', conversionSort: 'invalid', userId: 'secret',
  }, now)
  assert.equal(result.startDate, '2026-12-11')
  assert.equal(result.endDate, '2026-12-17')
  assert.equal(result.provinceCode, '440000')
  assert.equal(result.cityCode, '')
  assert.equal(result.metric, 'recommend')
  assert.equal(result.rankOrder, 'desc')
  assert.equal(result.conversionSort, 'conversionRate')
  assert.equal(Object.hasOwn(buildFilterQuery(result), 'userId'), false)
  assert.equal(readFilterQuery({ ...sample, provinceCode: '810000' }).provinceCode, '')
})

test('筛选组件实际可编译，地图与图表均接收统一视角', async () => {
  for (const file of ['AnalyticsFilter.vue', 'RegionMap.vue', 'RegionRanking.vue', 'TeaPreferenceChart.vue']) {
    const source = await read(`src/views/data/analytics/${file}`)
    const { descriptor, errors } = parse(source)
    assert.deepEqual(errors, [], file)
    assert.ok(compileScript(descriptor, { id: file, inlineTemplate: true }).content)
  }
  const form = await read('src/views/data/analytics/AnalyticsFilter.vue')
  assert.match(form, /form\.cityCode = ''/)
  assert.match(form, /选择城市/)
  assert.match(form, /近 30 天/)
  const page = await read('src/views/data/RegionalAnalyticsView.vue')
  assert.match(page, /useAnalyticsRouteFilters/)
  assert.match(page, /@change-metric="handleMetricChange"/)
  assert.equal((page.match(/:metric="metric"/g) || []).length, 3)
})

test('Vue Router 实际恢复筛选、提交同条件刷新、清理无效 URL 和返回全国', async () => {
  const source = (await read('src/views/data/analytics/useAnalyticsRouteFilters.js'))
    .replace("'vue'", JSON.stringify(import.meta.resolve('vue')))
    .replace("'@/utils/analytics-filter'", JSON.stringify(new URL('../src/utils/analytics-filter.js', import.meta.url).href))
  const { useAnalyticsRouteFilters } = await import('data:text/javascript,' + encodeURIComponent(source))
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/regional-analytics', component: {} },
    { path: '/dashboard', component: {} },
  ] })
  await router.push({ path: '/regional-analytics', query: buildFilterQuery(sample) })
  const applied = []
  let refreshes = 0
  const scope = effectScope()
  const page = scope.run(() => useAnalyticsRouteFilters({
    getRoute: () => router.currentRoute.value, router,
    applyFilters: (filters) => applied.push(filters),
    refresh: () => refreshes++,
  }))
  try {
    assert.deepEqual(page.filters.value, sample)
    assert.equal(applied.length, 1)
    await page.submit({ ...sample, provinceCode: '440000', cityCode: '' })
    await nextTick()
    assert.equal(applied.at(-1).provinceCode, '440000')
    assert.equal(router.currentRoute.value.query.cityCode, undefined)
    await page.submit(page.filters.value)
    assert.equal(refreshes, 1)
    await page.submit({ ...sample, provinceCode: '', cityCode: '' })
    await nextTick()
    assert.equal(applied.at(-1).provinceCode, '')
    assert.equal(router.currentRoute.value.query.provinceCode, undefined)
    await router.replace({ query: { ...buildFilterQuery(sample), cityCode: '440100', userId: 'ignored' } })
    await nextTick()
    // 规范化路由是异步 replace，等待当前导航完成。
    for (let i = 0; i < 10 && router.currentRoute.value.query.userId; i++) {
      await new Promise((resolve) => setImmediate(resolve))
    }
    assert.equal(page.filters.value.cityCode, '')
    assert.equal(router.currentRoute.value.query.userId, undefined)
    assert.equal(router.currentRoute.value.query.cityCode, undefined)
    const count = applied.length
    await router.push('/dashboard')
    await nextTick()
    assert.equal(applied.length, count)
  } finally { scope.stop() }
})
