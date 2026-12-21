// H5 默认请求当前站点。App 和小程序在构建时从环境变量读取可访问的后端地址。
export const BASE_URL = (import.meta.env.VITE_API_BASE_URL || '').trim().replace(/\/+$/, '')
