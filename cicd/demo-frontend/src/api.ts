import axios from 'axios'

// Cùng domain: ingress chuyển /api → demo-backend
export const api = axios.create({ baseURL: '/api', timeout: 5000 })

export type Info = { app: string; version: string; env: string; hostname: string }
export type Hello = { message: string; service: string; version: string }

export const getInfo = () => api.get<Info>('/info').then((r) => r.data)
export const getHello = (name: string) => api.get<Hello>('/hello', { params: { name } }).then((r) => r.data)
