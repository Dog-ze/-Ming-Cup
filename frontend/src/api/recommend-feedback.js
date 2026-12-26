import { preferencesChanged } from '@/composables/useRecommendBatch.js'
import { request } from '@/utils/request.js'

const url = '/api/recommend-feedback'
export function fetchFeedbackStatus(teaIds) {
  return request({ url: url + '/status', method: 'POST', data: { teaIds } })
}
export function saveFeedback(teaId, feedback) {
  return request({ url: url + '/' + teaId, method: 'PUT', data: { feedback } }).then(preferencesChanged)
}
export function removeFeedback(teaId) {
  return request({ url: url + '/' + teaId, method: 'DELETE' }).then(preferencesChanged)
}
