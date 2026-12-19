import { prepareProvinceMap } from './region-map.js'

// GeoJSON.CN 文档提供免费的全国 / 省级在线数据接口。
// 固定版本，避免上游更新导致地区匹配不确定；不将第三方地图数据打包。
export const ONLINE_PROVINCE_MAP_URL = 'https://file.geojson.cn/tiandi/0.3.0/100000.topo.json'
export const ONLINE_PROVINCE_MAP_ATTRIBUTION = 'GeoJSON.CN / 天地图（0.3.0）'

// 将上游的 TopoJSON 拓扑转换成 ECharts 原生支持的 GeoJSON。
// 保留原字段、几何和附属要素；不自行简化、补画或修改行政边界。
export function topologyToGeoJson(topology) {
  if (topology?.type !== 'Topology' || !Array.isArray(topology.arcs)
      || !topology.objects || typeof topology.objects !== 'object') {
    throw new Error('在线地图拓扑格式不正确')
  }
  const transform = topology.transform
  if (transform && (!Array.isArray(transform.scale) || !Array.isArray(transform.translate)
    || transform.scale.length !== 2 || transform.translate.length !== 2
    || ![...transform.scale, ...transform.translate].every(Number.isFinite)
    || transform.scale.some((value) => value === 0))) {
    throw new Error('在线地图坐标转换参数异常')
  }
  function position(point) {
    if (!Array.isArray(point) || point.length < 2 || !point.every(Number.isFinite)) {
      throw new Error('在线地图坐标异常')
    }
    if (!transform) return [...point]
    return [
      point[0] * transform.scale[0] + transform.translate[0],
      point[1] * transform.scale[1] + transform.translate[1],
      ...point.slice(2),
    ]
  }
  const arcs = topology.arcs.map((arc) => {
    if (!Array.isArray(arc)) throw new Error('在线地图线段格式异常')
    let x = 0
    let y = 0
    return arc.map((point) => {
      if (!transform) return position(point)
      if (!Array.isArray(point) || point.length < 2 || !point.every(Number.isFinite)) {
        throw new Error('在线地图坐标异常')
      }
      x += point[0]
      y += point[1]
      return position([x, y, ...point.slice(2)])
    })
  })
  function line(indices) {
    if (!Array.isArray(indices)) throw new Error('在线地图线段索引异常')
    const result = []
    for (const index of indices) {
      if (!Number.isSafeInteger(index)) throw new Error('在线地图线段索引异常')
      const arc = arcs[index < 0 ? -index - 1 : index]
      if (!arc?.length) throw new Error('在线地图线段索引不存在')
      const points = index < 0 ? [...arc].reverse() : arc
      for (let i = result.length ? 1 : 0; i < points.length; i++) {
        result.push(points[i])
      }
    }
    if (result.length === 1) result.push(result[0])
    return result
  }
  function ring(indices) {
    const result = line(indices)
    if (result.length < 4) throw new Error('在线地图多边形坐标不足')
    const first = result[0], last = result.at(-1)
    if (first[0] !== last[0] || first[1] !== last[1]) {
      throw new Error('在线地图多边形未闭合')
    }
    return result
  }
  function geometry(item) {
    let coordinates
    switch (item?.type) {
      case 'Point': coordinates = position(item.coordinates); break
      case 'MultiPoint': coordinates = item.coordinates.map(position); break
      case 'LineString': coordinates = line(item.arcs); break
      case 'MultiLineString': coordinates = item.arcs.map(line); break
      case 'Polygon': coordinates = item.arcs.map(ring); break
      case 'MultiPolygon': coordinates = item.arcs.map((polygon) => polygon.map(ring)); break
      case 'GeometryCollection':
        return { type: item.type, geometries: item.geometries.map(geometry) }
      default: throw new Error('在线地图几何类型不支持')
    }
    return { type: item.type, coordinates }
  }
  const features = []
  function add(item) {
    if (item?.type === 'GeometryCollection') {
      item.geometries.forEach(add)
      return
    }
    // TopoJSON 中可能含只有属性、无几何的记录；不生成虚假坐标。
    if (item?.type == null) return
    features.push({
      type: 'Feature',
      ...(item.id != null ? { id: item.id } : {}),
      properties: item.properties ?? {},
      geometry: geometry(item),
    })
  }
  Object.values(topology.objects).forEach(add)
  return { type: 'FeatureCollection', features }
}

async function requestMap(url, parentSignal, online, fetcher, timeout) {
  parentSignal?.throwIfAborted()
  const controller = new AbortController()
  const cancel = () => controller.abort(parentSignal?.reason)
  parentSignal?.addEventListener('abort', cancel, { once: true })
  const timer = setTimeout(() => controller.abort(new Error('地图请求超时')), timeout)
  try {
    const response = await fetcher(url, {
      signal: controller.signal,
      credentials: online ? 'omit' : 'same-origin',
      ...(online ? { referrerPolicy: 'no-referrer' } : {}),
    })
    if (!response.ok) throw new Error('地图资源请求失败')
    const data = await response.json()
    controller.signal.throwIfAborted()
    return prepareProvinceMap(data?.type === 'Topology' ? topologyToGeoJson(data) : data)
  } finally {
    clearTimeout(timer)
    parentSignal?.removeEventListener('abort', cancel)
  }
}

export async function loadProvinceMap({
  localUrl, signal, fetcher = fetch, localTimeout = 3000, onlineTimeout = 12000,
}) {
  // 已配置的本地授权资源优先；否则请求公开的在线地图数据。
  try {
    const data = await requestMap(localUrl, signal, false, fetcher, localTimeout)
    return { data, source: 'local' }
  } catch {
    signal?.throwIfAborted()
  }
  try {
    const data = await requestMap(ONLINE_PROVINCE_MAP_URL, signal, true, fetcher, onlineTimeout)
    return { data, source: 'online' }
  } catch (error) {
    signal?.throwIfAborted()
    throw new Error('本地地图未配置或无效，在线地图加载失败：' + (error?.message || '网络异常'))
  }
}
