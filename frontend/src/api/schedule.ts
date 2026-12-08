import { http, Page } from './http'

export const scheduleApi = {
  list: (q?: string, status?: string) => http.get<any[]>('/schedules', { q, status }),
  create: (data: any) => http.post('/schedules', data),
  update: (id: number, data: any) => http.put(`/schedules/${id}`, data),
  remove: (id: number) => http.del(`/schedules/${id}`),
  enable: (id: number, enabled: boolean) => http.put(`/schedules/${id}/enabled`, { enabled }),
  trigger: (id: number, skipDependencies = false) => http.post(`/schedules/${id}/trigger?skipDependencies=${skipDependencies}`),
  runs: (id: number, onlyUnfinished: boolean, page = 1) => http.get<Page<any>>(`/schedules/${id}/runs`, { onlyUnfinished, page, size: 20 }),
  preview: (cron: string, timezone = 'Asia/Shanghai') => http.post<string[]>('/schedules/preview', { cron, timezone }, { silent: true }),
  /** 放行 / 取消一条等待上游的执行记录 */
  releaseRun: (id: number, runId: number) => http.post(`/schedules/${id}/runs/${runId}/release`),
  cancelRun: (id: number, runId: number) => http.post(`/schedules/${id}/runs/${runId}/cancel`),
  /** 立即检查上游依赖（编辑弹窗「检测一次」） */
  checkDependencies: (dependencies: any, timezone = 'Asia/Shanghai') =>
    http.post<{ bizdate: string; outcome: string; results: any[] }>('/schedules/dependency/check', { dependencies, timezone }),
  /** 可作为依赖源的 MCP 工具源（本空间、已启用） */
  mcpSources: () => http.get<any[]>('/tool-plugins/options', { type: 'mcp' }),
}

export const DEP_PLATFORMS = [
  { label: 'Heart', value: 'heart' },
  { label: 'DataWorks', value: 'dataworks' },
]

export const DEP_STATE: Record<string, { label: string; tone: string }> = {
  ready: { label: '已就绪', tone: 'tag-green' },
  waiting: { label: '等待中', tone: 'tag-blue' },
  failed: { label: '失败', tone: 'tag-red' },
  error: { label: '检查异常', tone: 'tag-orange' },
}

export function defaultDependencies() {
  return { mode: 'all', bizdateOffset: -1, pollSeconds: 120, timeoutMinutes: 360, onTimeout: 'fail', onUpstreamFailed: 'fail', items: [] as any[] }
}

export const channelApi = {
  list: (type: string) => http.get<{ records: any[]; counts: Record<string, number>; active: number }>('/channels', { type }),
  options: () => http.get<any[]>('/channels/options'),
  create: (data: any) => http.post('/channels', data),
  update: (id: string, data: any) => http.put(`/channels/${id}`, data),
  setStatus: (id: string, status: string) => http.put(`/channels/${id}/status`, { status }),
  remove: (id: string) => http.del(`/channels/${id}`),
}

export const RUN_STATUS: Record<string, { label: string; tone: string }> = {
  success: { label: '成功', tone: 'tag-green' },
  failed: { label: '失败', tone: 'tag-red' },
  skipped: { label: '已跳过', tone: 'tag-orange' },
  running: { label: '执行中', tone: 'tag-blue' },
  waiting: { label: '等待上游', tone: 'tag-purple' },
}

export const FEISHU_SETTINGS = [
  { key: 'requireMention', label: '需要 @ 机器人', desc: '开启后，群聊消息须 @ 机器人才会触发回复' },
  { key: 'filterAtAll', label: '过滤 @所有人消息', desc: '开启后，仅 @所有人且未显式 @机器人的消息不会触发回复' },
  { key: 'topicSession', label: '话题独立会话', desc: '仅对飞书话题群生效；开启后每个话题会创建独立 Session。Agent 的会话方式选了「每次提问拆分为独立对话」时不用开' },
  { key: 'showFooter', label: '显示回复脚注', desc: '在回复卡片底部显示模型、耗时和 Token 用量' },
  { key: 'finalOnly', label: '仅发送最终回复', desc: '执行期间不发送中间内容，会话结束后一次性回复' },
  { key: 'showTyping', label: '显示处理中表情', desc: '收到消息后，在原消息上显示敲键盘表情' },
  { key: 'replyInThread', label: '以话题形式回复', desc: '开启后，普通群聊中的回复会在触发消息下创建话题' },
]
