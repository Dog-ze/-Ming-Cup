import { request } from '@/utils/request.js'

export function getAnalyticsPreference() {
  return request({ url: '/api/user/analytics-preference', method: 'GET' })
}

export function updateAnalyticsPreference(enabled) {
  return request({
    url: '/api/user/analytics-preference',
    method: 'PUT',
    data: { enabled }
  })
}
