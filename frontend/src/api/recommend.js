import { request } from '@/utils/request.js'

export function getRecommend(data = {}, silent = false) {
  return request({ url: '/api/recommend', method: 'GET', data, silent })
}
