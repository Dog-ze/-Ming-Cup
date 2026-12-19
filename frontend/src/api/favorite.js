import { request } from '@/utils/request.js'
import { useLocationStore } from '@/store/location.js'

const url = '/api/favorites'

export function fetchFavorites(page, pageSize = 10) {
  return request({ url, data: { page, pageSize } })
}

export function fetchFavoriteStatus(teaIds) {
  return request({ url: url + '/status', method: 'POST', data: { teaIds } })
}

export function setFavorite(teaId, active, context = {}) {
  const location = useLocationStore()
  const data = {
    operationSource: context.operationSource || 'UNKNOWN',
    locationSource: location.locationSource
  }
  if (active && context.recommendLogId != null) data.recommendLogId = String(context.recommendLogId)
  if (location.locationSource === 'MANUAL' || location.locationSource === 'CONFIRMED_PROFILE') {
    data.province = location.province
    data.city = location.city
  } else if (location.locationSource === 'GPS') {
    data.longitude = location.longitude
    data.latitude = location.latitude
    data.coordinateSystem = location.coordinateSystem
  }
  return request({ url: url + '/' + teaId, method: active ? 'PUT' : 'DELETE', data })
}
