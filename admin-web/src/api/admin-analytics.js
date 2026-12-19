import request from '@/utils/request'

export const getAnalyticsOverview = (params, signal) =>
  request.get('/admin/analytics/overview', { params, signal })

export const getAnalyticsRegions = (params, signal) =>
  request.get('/admin/analytics/regions', { params, signal })

export const getAnalyticsTeaRanking = (params, signal) =>
  request.get('/admin/analytics/tea-ranking', { params, signal })

export const getAnalyticsCategoryRanking = (params, signal) =>
  request.get('/admin/analytics/category-ranking', { params, signal })

export const getAnalyticsConversion = (params, signal) =>
  request.get('/admin/analytics/conversion', { params, signal })

export const getAnalyticsTrend = (params, signal) =>
  request.get('/admin/analytics/trend', { params, signal })
