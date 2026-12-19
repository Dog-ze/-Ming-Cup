import { isCount } from './analytics.js'

export const PROVINCE_NAMES = Object.freeze({
  '110000': '北京市', '120000': '天津市', '130000': '河北省',
  '140000': '山西省', '150000': '内蒙古自治区', '210000': '辽宁省',
  '220000': '吉林省', '230000': '黑龙江省', '310000': '上海市',
  '320000': '江苏省', '330000': '浙江省', '340000': '安徽省',
  '350000': '福建省', '360000': '江西省', '370000': '山东省',
  '410000': '河南省', '420000': '湖北省', '430000': '湖南省',
  '440000': '广东省', '450000': '广西壮族自治区', '460000': '海南省',
  '500000': '重庆市', '510000': '四川省', '520000': '贵州省',
  '530000': '云南省', '540000': '西藏自治区', '610000': '陕西省',
  '620000': '甘肃省', '630000': '青海省', '640000': '宁夏回族自治区',
  '650000': '新疆维吾尔自治区', '710000': '台湾省',
  '810000': '香港特别行政区', '820000': '澳门特别行政区',
})

const UNSUPPORTED_CODES = new Set(['710000', '810000', '820000'])
export const isSupportedProvince = (code) =>
  Object.hasOwn(PROVINCE_NAMES, code) && !UNSUPPORTED_CODES.has(code)
export const getProvinceName = (code) => PROVINCE_NAMES[code] || '未知地区'
export const PROVINCES = Object.freeze(Object.entries(PROVINCE_NAMES).map(
  ([code, name]) => Object.freeze({ code, name, supported: isSupportedProvince(code) }),
))

export const MAP_COLORS = Object.freeze({
  unavailable: '#e5e7eb', zero: '#f0f2f4', low: '#c4e3d1',
  medium: '#87bfa2', high: '#4c9870', veryHigh: '#246047',
})

export const MAP_LEGEND = Object.freeze([
  { color: MAP_COLORS.unavailable, text: '暂无可展示数据 / 未覆盖' },
  { color: MAP_COLORS.zero, text: '0 人' },
  { color: MAP_COLORS.low, text: '1–4 人' },
  { color: MAP_COLORS.medium, text: '5–19 人' },
  { color: MAP_COLORS.high, text: '20–49 人' },
  { color: MAP_COLORS.veryHigh, text: '50 人及以上' },
])

export function normalizeProvinceCode(value) {
  const code = String(value ?? '').trim()
  if (/^\d{2}0000$/.test(code)) return code
  if (/^156\d{2}0000$/.test(code)) return code.slice(3)
  return null
}

// 校验统计区域覆盖范围；不修改任何几何边界。数据来源与使用许可仍须人工核验。
export function prepareProvinceMap(geoJson) {
  if (geoJson?.type !== 'FeatureCollection' || !Array.isArray(geoJson.features)) {
    throw new Error('地图资源格式不正确')
  }
  const foundCodes = new Set()
  const features = geoJson.features.map((feature, index) => {
    if (feature?.type !== 'Feature' || !feature.geometry) throw new Error('地图区域格式不正确')
    const properties = feature.properties || {}
    const codes = [...new Set([properties.adcode, properties.code, properties.gb]
      .map(normalizeProvinceCode).filter((code) => Object.hasOwn(PROVINCE_NAMES, code)))]
    if (codes.length > 1) throw new Error('地图区域编码冲突')
    const code = codes[0]
    if (code) {
      if (!['Polygon', 'MultiPolygon'].includes(feature.geometry.type)
          || !Array.isArray(feature.geometry.coordinates) || !feature.geometry.coordinates.length) {
        throw new Error(`省份地图几何格式异常：${code}`)
      }
      if (foundCodes.has(code)) throw new Error(`地图存在重复省份编码：${code}`)
      foundCodes.add(code)
    }
    return { ...feature, properties: { ...properties, mapKey: code || `extra-${index}` } }
  })
  const missing = PROVINCES.filter(({ code }) => !foundCodes.has(code))
  if (missing.length) throw new Error(`地图缺少地区：${missing.map(({ name }) => name).join('、')}`)
  return { ...geoJson, features }
}

export function readRegionMetric(row, metric) {
  const favorite = metric === 'favorite'
  const field = favorite ? 'favoriteUsers' : 'recommendUsers'
  const flag = favorite ? 'favoriteInsufficientSample' : 'recommendInsufficientSample'
  if (row?.[flag]) return { value: null, text: '样本不足' }
  if (!isCount(row?.[field])) return { value: null, text: '暂无可展示数据' }
  return { value: row[field], text: `${row[field].toLocaleString('zh-CN')} 人` }
}

export function getRegionColor(value) {
  if (!isCount(value)) return MAP_COLORS.unavailable
  if (value === 0) return MAP_COLORS.zero
  if (value < 5) return MAP_COLORS.low
  if (value < 20) return MAP_COLORS.medium
  if (value < 50) return MAP_COLORS.high
  return MAP_COLORS.veryHigh
}

export function buildMapItems(rows = [], metric = 'recommend', selectedProvince = '') {
  const rowMap = new Map(rows.map((row) => [row.provinceCode, row]))
  return PROVINCES.map((region) => {
    const data = region.supported ? readRegionMetric(rowMap.get(region.code), metric)
      : { value: null, text: '当前统计系统暂未覆盖' }
    const selected = region.code === selectedProvince
    return {
      name: region.code,
      value: data.value ?? '-',
      displayName: region.name,
      displayText: data.text,
      supported: region.supported,
      itemStyle: {
        areaColor: getRegionColor(data.value),
        borderColor: selected ? '#173f2e' : '#ffffff',
        borderWidth: selected ? 2.5 : 0.8,
      },
    }
  })
}

export function createRegionMapOption(mapName, items, metric) {
  const name = metric === 'favorite' ? '收藏人数' : '推荐人数'
  const itemsByCode = new Map(items.map((item) => [item.name, item]))
  return {
    animationDuration: 300,
    tooltip: {
      trigger: 'item', confine: true, renderMode: 'richText',
      formatter(params) {
        const item = itemsByCode.get(params.name)
        return item ? `${item.displayName}\n${name}：${item.displayText}` : ''
      },
    },
    series: [{
      id: 'regional-preference-map', name, type: 'map', map: mapName,
      nameProperty: 'mapKey', roam: true, scaleLimit: { min: 1, max: 4 },
      selectedMode: false,
      label: { show: false },
      itemStyle: { areaColor: MAP_COLORS.unavailable, borderColor: '#ffffff', borderWidth: 0.8 },
      emphasis: {
        label: { show: true, color: '#173f2e', formatter: ({ name: code }) =>
          Object.hasOwn(PROVINCE_NAMES, code) ? getProvinceName(code) : '' },
        itemStyle: { borderColor: '#246047', borderWidth: 2 },
      },
      data: items,
    }],
  }
}
