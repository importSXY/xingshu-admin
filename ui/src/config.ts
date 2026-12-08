/**
 * 构建期可配置参数，避免部署路径与后端地址写死在代码里。
 * 对应环境变量见 .env.example，构建时由 Vite 注入。
 */

/** 后端 API 基址，默认 /api/v1（开发走 Vite 代理，生产走同源反代） */
export const API_BASE: string = import.meta.env.VITE_API_BASE || '/api/v1'

/** 应用部署基础路径，部署在子目录时设置，如 /mcp-admin/ */
export const APP_BASE: string = import.meta.env.VITE_BASE || '/'
