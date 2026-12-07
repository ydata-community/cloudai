import { http, Page } from './http'

/** RSI 自迭代：定时根据评测任务的结果改写 Agent 提示词 */
export const rsiApi = {
  options: () => http.get<{ agents: any[]; evalTasks: any[] }>('/rsi/options'),
  list: (q?: string) => http.get<any[]>('/rsi', { q }),
  get: (id: number) => http.get<any>(`/rsi/${id}`),
  create: (data: any) => http.post<any>('/rsi', data),
  update: (id: number, data: any) => http.put<any>(`/rsi/${id}`, data),
  remove: (id: number) => http.del(`/rsi/${id}`),
  enable: (id: number, enabled: boolean) => http.put(`/rsi/${id}/enabled`, { enabled }),
  run: (id: number) => http.post<any>(`/rsi/${id}/run`),
  runs: (id: number, page = 1, size = 20) => http.get<Page<any>>(`/rsi/${id}/runs`, { page, size }),
  runDetail: (runId: number) => http.get<any>(`/rsi/runs/${runId}`),
  apply: (runId: number, data: { prompt?: string; force?: boolean } = {}) => http.post<any>(`/rsi/runs/${runId}/apply`, data),
  reject: (runId: number) => http.post<any>(`/rsi/runs/${runId}/reject`),
  rollback: (runId: number, force = false) => http.post<any>(`/rsi/runs/${runId}/rollback`, { force }),
}

export const RSI_STATUS: Record<string, { label: string; tone: string }> = {
  running: { label: '迭代中', tone: 'tag-blue' },
  pending: { label: '待确认', tone: 'tag-orange' },
  applied: { label: '已采纳', tone: 'tag-green' },
  skipped: { label: '已跳过', tone: '' },
  rejected: { label: '已忽略', tone: '' },
  rolled_back: { label: '已回滚', tone: 'tag-purple' },
  failed: { label: '失败', tone: 'tag-red' },
}
export const RSI_STAGE: Record<string, string> = {
  preparing: '准备中', evaluating: '正在执行评测', collecting: '收集评测结果', optimizing: '优化提示词中',
}
export const RSI_TRIGGER: Record<string, string> = { schedule: '定时', manual: '手动' }
