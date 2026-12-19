import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import test from 'node:test'
import { parse, compileScript } from 'vue/compiler-sfc'
import { init } from 'echarts'
import {
  buildAnalyticsParams,
  defaultDateRange,
  displayRate,
  displaySampleCount,
  displayTopTea,
  formatAnalyticsRate,
  formatCount,
  shanghaiToday,
  validateDateRange,
  validateOverview,
  validatePage,
  validateTrend,
} from '../src/utils/analytics.js'
import {
  createAnalyticsTrendOption,
  createCategoryOption,
  createTeaRankingOption,
  normalizeCategoryItems,
  normalizeTeaRankingItems,
  shortTeaName,
} from '../src/utils/analytics-chart.js'

const read = (file) => readFile(new URL(`../${file}`, import.meta.url), 'utf8')

function trendPoint(date, overrides = {}) {
  return {
    date,
    recommendUsers: 6,
    recommendCount: 8,
    favoriteUsers: 5,
    validFavoriteCount: 6,
    cancelFavoriteCount: 1,
    convertedUsers: 2,
    conversionRate: 33.33,
    conversionInsufficientSample: false,
    ...overrides,
  }
}

function trendData() {
  return {
    startDate: '2026-12-30',
    endDate: '2027-01-01',
    points: [
      trendPoint('2026-12-30'),
      trendPoint('2026-12-31', { recommendUsers: 0, convertedUsers: null, conversionRate: null, conversionInsufficientSample: true }),
      trendPoint('2027-01-01'),
    ],
    observationPending: true,
  }
}

test('地区偏好 API 覆盖六个只读查询并传递取消信号', async () => {
  const source = await read('src/api/admin-analytics.js')
  for (const [name, path] of [
    ['getAnalyticsOverview', 'overview'],
    ['getAnalyticsRegions', 'regions'],
    ['getAnalyticsTeaRanking', 'tea-ranking'],
    ['getAnalyticsCategoryRanking', 'category-ranking'],
    ['getAnalyticsConversion', 'conversion'],
    ['getAnalyticsTrend', 'trend'],
  ]) {
    assert.match(source, new RegExp(`${name} = \\(params, signal\\) =>\\s*request\\.get\\('\\/admin\\/analytics\\/${path}', \\{ params, signal \\}\\)`))
  }
})

test('地区偏好使用独立懒加载路由，保留用户数据页面', async () => {
  const router = await read('src/router/index.js')
  assert.match(router, /path: '\/regional-analytics'/)
  assert.match(router, /component: \(\) => import\('@\/views\/data\/RegionalAnalyticsView\.vue'\)/)
  assert.match(router, /path: '\/user-data'/)
  assert.match(router, /UserDataOverviewView\.vue/)
})

test('侧边栏提供地区偏好分析入口', async () => {
  const layout = await read('src/layouts/AdminLayout.vue')
  assert.match(layout, /DataAnalysis/)
  assert.match(layout, /index="\/regional-analytics"/)
  assert.match(layout, /地区偏好分析/)
  assert.match(layout, /index="\/user-data"/)
})

test('五个展示组件可编译，且仅通过页面数据展示状态和重试', async () => {
  const files = [
    'src/views/data/RegionalAnalyticsView.vue',
    'src/views/data/analytics/AnalyticsOverview.vue',
    'src/views/data/analytics/RegionRanking.vue',
    'src/views/data/analytics/TeaPreferenceChart.vue',
    'src/views/data/analytics/TeaConversionTable.vue',
    'src/views/data/analytics/AnalyticsTrendChart.vue',
  ]
  for (const file of files) {
    const source = await read(file)
    const filename = file.split('/').at(-1)
    const { descriptor, errors } = parse(source, { filename })
    assert.deepEqual(errors, [], filename)
    assert.ok(compileScript(descriptor, { id: filename, inlineTemplate: true }).content, filename)
    assert.doesNotMatch(source, /axios\.get\(|fetch\(|getAnalyticsOverview\(|getAnalyticsRegions\(|getAnalyticsTeaRanking\(|getAnalyticsCategoryRanking\(|getAnalyticsConversion\(|getAnalyticsTrend\(/, file)
  }
})

test('地区偏好页面和组件包含筛选、加载、错误、空数据和样本不足状态', async () => {
  const page = await read('src/views/data/RegionalAnalyticsView.vue')
  const filter = await read('src/views/data/analytics/AnalyticsFilter.vue')
  const components = (await Promise.all([
    'AnalyticsOverview.vue', 'RegionRanking.vue', 'TeaPreferenceChart.vue', 'TeaConversionTable.vue', 'AnalyticsTrendChart.vue',
  ].map((name) => read(`src/views/data/analytics/${name}`)))).join('\n')
  assert.match(page, /<AnalyticsFilter/)
  assert.match(filter, /type="daterange"/)
  assert.match(filter, /最多 90 天/)
  assert.match(page, /useAnalyticsPage/)
  assert.match(page, /el-alert/)
  assert.match(page, /@retry/)
  assert.match(page, /sampleThreshold \?\? 1/)
  assert.match(components, /el-skeleton/)
  assert.match(components, /el-empty/)
  assert.match(components, /重新加载/)
  assert.match(components, /样本不足/)
  assert.doesNotMatch(page + '\n' + components, /少于 5 人/)
})

test('新页面不展示个人字段', async () => {
  const files = [
    'src/views/data/RegionalAnalyticsView.vue',
    'src/views/data/analytics/AnalyticsOverview.vue',
    'src/views/data/analytics/RegionRanking.vue',
    'src/views/data/analytics/TeaPreferenceChart.vue',
    'src/views/data/analytics/TeaConversionTable.vue',
    'src/views/data/analytics/AnalyticsTrendChart.vue',
  ]
  const source = (await Promise.all(files.map(read))).join('\n')
  assert.doesNotMatch(source, /手机号|姓名|经纬度|userId|phone|latitude|longitude/)
})

test('请求管理会取消旧请求、忽略过期响应，并在页面卸载时清理', async () => {
  const source = await read('src/views/data/analytics/useLatestRequest.js')
  assert.match(source, /new AbortController\(\)/)
  assert.match(source, /active\?\.abort\(\)/)
  assert.match(source, /active === current/)
  assert.match(source, /onScopeDispose\(clear\)/)
  const page = await read('src/views/data/analytics/useAnalyticsPage.js')
  assert.match(page, /overview\.load\(applied\.value\)/)
  assert.match(page, /regions\.load\(regionParams\(\)\)/)
  assert.match(page, /categories\.load\(applied\.value\)/)
  assert.match(page, /teaRanking\.load\(applied\.value\)/)
  assert.match(page, /conversion\.load\(conversionParams\(\)\)/)
  assert.match(page, /trend\.load\(applied\.value\)/)
  assert.equal((page.match(/getAnalyticsTeaRanking\(/g) || []).length, 2)
})

test('图表在模板切换和页面卸载时释放实例与监听器', async () => {
  const source = await read('src/views/data/analytics/useAnalyticsChart.js')
  assert.match(source, /ResizeObserver/)
  assert.match(source, /removeEventListener\('resize', schedule\)/)
  assert.match(source, /chart\?\.dispose\(\)/)
  assert.match(source, /onBeforeUnmount\(release\)/)
})

test('默认日期按 Asia/Shanghai 计算并支持跨年', () => {
  assert.equal(shanghaiToday(new Date('2026-12-31T15:59:59Z')), '2026-12-31')
  assert.equal(shanghaiToday(new Date('2026-12-31T16:00:00Z')), '2027-01-01')
  assert.deepEqual(defaultDateRange(new Date('2026-12-31T16:30:00Z')), ['2026-12-26', '2027-01-01'])
  assert.deepEqual(defaultDateRange(new Date('2026-12-31T16:30:00Z'), 1), ['2027-01-01', '2027-01-01'])
})

test('日期范围校验拒绝反向、缺失和超过90天', () => {
  assert.deepEqual(validateDateRange(['2026-01-01', '2026-03-31']), { startDate: '2026-01-01', endDate: '2026-03-31' })
  assert.throws(() => validateDateRange(['2026-04-01', '2026-01-01']), /开始日期不能晚于结束日期/)
  assert.throws(() => validateDateRange(['2026-01-01', '2026-04-01']), /不能超过90天/)
  assert.throws(() => validateDateRange(['2026-01-01']), /完整的日期范围/)
  assert.throws(() => validateDateRange(['2026-02-30', '2026-03-01']), /日期不存在/)
})

test('查询参数整理会去掉空值、规范化代码并拒绝非法排序和分页', () => {
  assert.deepEqual(buildAnalyticsParams({
    startDate: '2026-01-01', endDate: '2026-01-07',
    provinceCode: ' 320000 ', cityCode: '',
    page: 2, pageSize: 10, sortBy: 'favoriteusers', sortOrder: 'DESC',
  }), {
    startDate: '2026-01-01', endDate: '2026-01-07', provinceCode: '320000',
    page: 2, pageSize: 10, sortBy: 'favoriteUsers', sortOrder: 'desc',
  })
  assert.throws(() => buildAnalyticsParams({ startDate: '2026-01-01' }), /同时填写/)
  assert.throws(() => buildAnalyticsParams({ startDate: '2026-01-01', endDate: '2026-01-07', pageSize: 101 }), /1到100/)
  assert.throws(() => buildAnalyticsParams({ startDate: '2026-01-01', endDate: '2026-01-07', sortBy: 'name' }), /排序字段不正确/)
  assert.throws(() => buildAnalyticsParams({ startDate: '2026-01-01', endDate: '2026-01-07', level: 'district' }), /地区层级不正确/)
})

test('计数、转化率和样本不足展示逻辑', () => {
  assert.equal(formatCount(1234), '1,234')
  assert.equal(formatCount(null), '—')
  assert.equal(formatAnalyticsRate(50), '50.00%')
  assert.equal(formatAnalyticsRate(null), '—')
  assert.equal(displayRate(null, { recommendUsers: 0 }), '暂无数据')
  assert.equal(displayRate(null, { insufficientSample: true, recommendUsers: 2 }), '样本不足')
  assert.equal(displayRate(50, { insufficientSample: false, recommendUsers: 5 }), '50.00%')
  assert.equal(displaySampleCount(null, true), '样本不足')
  assert.equal(displaySampleCount(7, false), '7')
  assert.equal(displayTopTea(null, true), '样本不足')
  assert.equal(displayTopTea(null, false), '—')
  assert.equal(displayTopTea('西湖龙井', false), '西湖龙井')
})

test('概览、分页和趋势响应校验拒绝异常数据', () => {
  const overview = {
    startDate: '2026-01-01', endDate: '2026-01-07',
    recommendUsers: 6, recommendCount: 8, favoriteUsers: 5,
    validFavoriteCount: 6, cancelFavoriteCount: 1,
    convertedUsers: 2, conversionRate: 33.33,
    conversionInsufficientSample: false, observationPending: false,
  }
  assert.deepEqual(validateOverview(structuredClone(overview)), overview)
  assert.throws(() => validateOverview({ ...overview, recommendUsers: -1 }))
  assert.throws(() => validateOverview({ ...overview, conversionRate: 101 }))
  assert.equal(validatePage({ list: [], page: 1, pageSize: 10, total: 0 }).total, 0)
  assert.throws(() => validatePage({ list: {}, page: 1, pageSize: 10, total: 0 }))
  assert.throws(() => validatePage({ list: [], page: 0, pageSize: 10, total: 0 }))
  const trend = validateTrend(trendData())
  assert.equal(trend.points.length, 3)
  assert.throws(() => validateTrend({ ...trendData(), points: trendData().points.slice(1) }))
  assert.throws(() => validateTrend({ ...trendData(), points: [trendData().points[0], trendData().points[0], trendData().points[2]] }))
  assert.throws(() => validateTrend({ ...trendData(), points: trendData().points.map((point) => ({ ...point, favoriteUsers: -1 })) }))
})

test('茶类和茶叶图表数据按样本标记过滤，名称与数值保持有效', () => {
  const categoryRows = [
    { category: '绿茶', recommendUsers: 10, favoriteUsers: 6, recommendInsufficientSample: false, favoriteInsufficientSample: false },
    { category: '白茶', recommendUsers: null, favoriteUsers: 2, recommendInsufficientSample: true, favoriteInsufficientSample: false },
  ]
  const recommend = normalizeCategoryItems(categoryRows, 'recommend')
  assert.deepEqual(recommend.items.map((item) => [item.name, item.value]), [['绿茶', 10]])
  assert.equal(recommend.hiddenCount, 1)
  const favorite = normalizeCategoryItems(categoryRows, 'favorite')
  assert.deepEqual(favorite.items.map((item) => item.name), ['绿茶', '白茶'])
  assert.equal(favorite.hiddenCount, 0)

  const teaRows = Array.from({ length: 12 }, (_, index) => ({
    teaId: index + 1,
    teaName: `茶${index + 1}`,
    recommendUsers: index + 1,
    recommendInsufficientSample: false,
  }))
  const teas = normalizeTeaRankingItems(teaRows, 'recommend')
  assert.equal(teas.items.length, 10)
  assert.equal(teas.items[0].name, '茶12')
  assert.equal(teas.items[0].value, 12)
})

function render(t, option, width = 420, height = 260) {
  const chart = init(null, null, { renderer: 'svg', ssr: true, width, height })
  t.after(() => chart.dispose())
  chart.setOption({ ...option, animation: false }, { notMerge: true })
  const svg = chart.renderToSVGString()
  assert.match(svg, /<svg/)
  assert.doesNotMatch(svg, /NaN|Infinity/)
}

test('茶类环形图和茶叶排行图可生成并渲染', (t) => {
  const items = normalizeCategoryItems([
    { category: '绿茶', recommendUsers: 10, recommendInsufficientSample: false },
  ], 'recommend').items
  const categoryOption = createCategoryOption(items)
  assert.ok(categoryOption.tooltip.formatter.includes('\n'))
  assert.ok(categoryOption.series[0].data[0].itemStyle.color)
  render(t, categoryOption)

  const teaItems = normalizeTeaRankingItems([
    { teaId: 1, teaName: '杭州西湖明前特级龙井茶', recommendUsers: 8, recommendInsufficientSample: false },
  ], 'recommend').items
  const teaOption = createTeaRankingOption(teaItems, '推荐人数')
  assert.equal(shortTeaName('杭州西湖明前特级龙井茶'), '杭州西湖明前特级…')
  assert.equal(teaOption.yAxis.axisLabel.formatter('杭州西湖明前特级龙井茶'), '杭州西湖明前特级…')
  assert.equal(teaOption.yAxis.data[0], '杭州西湖明前特级龙井茶')
  assert.match(teaOption.tooltip.formatter([{ name: '杭州西湖明前特级龙井茶', value: 8 }]), /推荐人数：8 人/)
  render(t, teaOption)
})

test('趋势图支持单日、90天和空转化率，不产生非法数值', (t) => {
  const single = createAnalyticsTrendOption([trendPoint('2027-01-01')])
  assert.equal(single.xAxis.boundaryGap, true)
  assert.equal(single.series.length, 2)
  render(t, single, 320)

  const points90 = Array.from({ length: 90 }, (_, index) => {
    const date = new Date(Date.UTC(2026, 0, 1 + index)).toISOString().slice(0, 10)
    return trendPoint(date, index === 89 ? { conversionRate: null, conversionInsufficientSample: true, recommendUsers: 2 } : {})
  })
  const option90 = createAnalyticsTrendOption(points90)
  assert.equal(option90.xAxis.axisLabel.interval, 11)
  assert.match(option90.tooltip.formatter([{ dataIndex: 0 }]), /推荐用户：6 人/)
  assert.match(option90.tooltip.formatter([{ dataIndex: 89 }]), /样本不足/)
  render(t, option90)
})
