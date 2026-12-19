import request from '@/utils/request'

export const getAiOverview = (params, signal) =>
  request.get('/admin/ai/overview', { params, signal })

export const getAiLogs = (params, signal) =>
  request.get('/admin/ai/logs', { params, signal })

export const getAiLogDetail = (id, signal) =>
  request.get('/admin/ai/logs/' + encodeURIComponent(String(id)), { signal })

export const getAiErrors = (params, signal) =>
  request.get('/admin/ai/errors', { params, signal })

export const getAiErrorSummary = (params, signal) =>
  request.get('/admin/ai/errors/summary', { params, signal })

// 异常积分核对：第一版只读，前端不提供人工退款或改结算状态的入口。
export const getAiSettlements = (params, signal) =>
  request.get('/admin/ai/settlements', { params, signal })

export const getAiSettlementDetail = (id, signal) =>
  request.get('/admin/ai/settlements/' + encodeURIComponent(String(id)), { signal })
