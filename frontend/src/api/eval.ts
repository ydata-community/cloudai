import { http, authedUrl, Page } from './http'

export const evalApi = {
  list: (q?: string) => http.get<any[]>('/evals', { q }),
  get: (id: number) => http.get<any>(`/evals/${id}`),
  create: (data: any) => http.post('/evals', data),
  update: (id: number, data: any) => http.put(`/evals/${id}`, data),
  remove: (id: number) => http.del(`/evals/${id}`),
  enable: (id: number, enabled: boolean) => http.put(`/evals/${id}/enabled`, { enabled }),
  run: (id: number) => http.post<any>(`/evals/${id}/run`),
  runs: (id: number, page = 1) => http.get<Page<any>>(`/evals/${id}/runs`, { page, size: 20 }),
  stopRun: (runId: number) => http.post(`/evals/runs/${runId}/stop`),
  results: (q: Record<string, any>) => http.get<Page<any>>('/evals/results', q),
  result: (id: number) => http.get<any>(`/evals/results/${id}`),
  rerun: (id: number) => http.post(`/evals/results/${id}/rerun`),
  candidates: (data: { agentIds: string[]; filters: any; taskId?: number; page?: number; size?: number }) =>
    http.post<Page<any>>('/evals/candidates', data),
  /** 用例评测：任务的全部用例 */
  cases: (id: number) => http.get<CaseItem[]>(`/evals/${id}/cases`),
  /** 上传文档解析（不保存）：表格返回各工作表的行和猜测的列对应，文本返回全文和识别出的问答 */
  parseDoc: (file: File) => { const fd = new FormData(); fd.append('file', file); return http.upload<any>('/evals/cases/parse', fd) },
  /** 用模型按文档内容生成用例（不保存） */
  generateCases: (data: { modelRef: string; text: string; count: number; hint?: string; fileName?: string }) =>
    http.post<{ cases: CaseItem[]; truncated: boolean; usedChars: number; usage: any }>('/evals/cases/generate', data),
  /** 导出评测结果（Excel / CSV），筛选条件和结果列表一致 */
  resultsExportUrl: (q: Record<string, any>) => authedUrl('/evals/results/export', q),
}

/** 导出格式 */
export const EXPORT_FORMATS = [
  { value: 'xlsx', label: 'Excel（.xlsx）' },
  { value: 'csv', label: 'CSV（.csv）' },
]

/** 用隐藏的 a 标签下载（文件名取服务端给的） */
export function downloadUrl(url: string) {
  const a = document.createElement('a')
  a.href = url
  a.download = ''
  document.body.appendChild(a)
  a.click()
  a.remove()
}

/** 评测用例 */
export interface CaseItem {
  id?: number
  seq?: number
  input: string
  expected?: string | null
  criteria?: string | null
  source?: string | null
}

export const MAX_CASES = 500
export const CASE_DOC_ACCEPT = '.xlsx,.xlsm,.xls,.csv,.tsv,.pdf,.docx,.txt,.md,.markdown,.json,.jsonl'

/** 评测数据来源 */
export const SOURCE_TYPES = [
  { value: 'sessions', label: 'Agent 执行记录', desc: '评测已经发生的会话：直接读日志，或换个模型重放后再评测' },
  { value: 'dataset', label: '评测用例（上传文档）', desc: '上传 Excel / PDF / Word 等解析成用例，逐条调用 Agent 执行后按参考答案打分' },
]

export const annotationApi = {
  queue: (q: Record<string, any>) => http.get<Page<any>>('/annotations/queue', q),
  target: (mode: string, evalResultId?: number, sessionId?: string, itemId?: number) =>
    http.get<{ mine: any; all: any[] }>('/annotations/target', { mode, evalResultId, sessionId, itemId }),
  save: (data: any) => http.post<any>('/annotations', data),
  remove: (id: number) => http.del(`/annotations/${id}`),
  list: (q: Record<string, any>) => http.get<Page<any>>('/annotations', q),
  stats: (mode?: string) => http.get<any>('/annotations/stats', { mode }),
  exportUrl: (q: Record<string, any>) => authedUrl('/annotations/export', q),

  // ---------- 基于上传文档打标 ----------
  datasets: () => http.get<AnnotationDataset[]>('/annotations/datasets'),
  /** 上传文档解析（不保存），返回格式和评测用例解析一样 */
  parseDataset: (file: File) => { const fd = new FormData(); fd.append('file', file); return http.upload<any>('/annotations/datasets/parse', fd) },
  createDataset: (data: { name: string; fileName?: string; columns: DatasetColumn[]; items: DatasetItemInput[] }) =>
    http.post<AnnotationDataset>('/annotations/datasets', data),
  renameDataset: (id: number, name: string) => http.put(`/annotations/datasets/${id}`, { name }),
  removeDataset: (id: number) => http.del<{ items: number; annotations: number }>(`/annotations/datasets/${id}`),
  item: (id: number) => http.get<any>(`/annotations/items/${id}`),
  datasetExportUrl: (id: number, format: string) => authedUrl(`/annotations/datasets/${id}/export`, { format }),
}

/** 打标数据集的列：input=问题，reply=待打标的回复，expected=参考答案，extra=其他信息 */
export interface DatasetColumn { role: 'input' | 'reply' | 'expected' | 'extra'; name: string }
export interface DatasetItemInput { input?: string; reply?: string; expected?: string; extra?: string[]; source?: string }
export interface AnnotationDataset {
  id: number
  name: string
  fileName?: string
  fieldDefs: DatasetColumn[]
  itemCount: number
  annotatedCount: number
  myCount: number
  creatorId: number
  creator?: any
  createdAt: string
}
export const MAX_DATASET_ITEMS = 2000

/** 打标模式 */
export const ANNOTATION_MODES: Record<string, { label: string; tone: string }> = {
  eval: { label: '模型评测', tone: 'tag-purple' },
  session: { label: '会话', tone: 'tag-cyan' },
  dataset: { label: '上传文档', tone: 'tag-blue' },
}

export const TRIGGER_MODES = [
  { label: '手动执行', value: 'manual', desc: '在列表或详情页点击「立即执行」时评测' },
  { label: '定时执行', value: 'schedule', desc: '按 cron 周期评测筛选出的执行记录' },
  { label: '实时执行', value: 'realtime', desc: '开启后，新会话执行完成即自动评测' },
]
export const TRIGGER_LABEL: Record<string, string> = { manual: '手动', schedule: '定时', realtime: '实时', rsi: 'RSI 自迭代' }

export const RUN_STATUS: Record<string, { label: string; tone: string }> = {
  running: { label: '评测中', tone: 'tag-blue' },
  success: { label: '已完成', tone: 'tag-green' },
  partial: { label: '部分失败', tone: 'tag-orange' },
  failed: { label: '失败', tone: 'tag-red' },
  stopped: { label: '已停止', tone: '' },
}
export const RESULT_STATUS: Record<string, { label: string; tone: string }> = {
  pending: { label: '排队中', tone: '' },
  running: { label: '评测中', tone: 'tag-blue' },
  success: { label: '已评测', tone: 'tag-green' },
  failed: { label: '失败', tone: 'tag-red' },
}
export const SESSION_SOURCES = [
  { label: 'Web 会话', value: 'web' }, { label: '飞书', value: 'feishu' }, { label: 'Webhook', value: 'webhook' },
  { label: '定时任务', value: 'schedule' }, { label: 'Agent 小队', value: 'team' }, { label: '分享对话', value: 'share' },
]
export const SESSION_STATUSES = [
  { label: '已完成', value: 'completed' }, { label: '失败', value: 'failed' }, { label: '已停止', value: 'stopped' },
]

export const LABELS = [
  { value: 'good', label: '优秀', tone: 'tag-green' },
  { value: 'acceptable', label: '合格', tone: 'tag-blue' },
  { value: 'bad', label: '不合格', tone: 'tag-red' },
]
export const LABEL_MAP: Record<string, { label: string; tone: string }> = Object.fromEntries(LABELS.map((l) => [l.value, l]))
export const ISSUE_TAGS = ['答非所问', '事实错误/幻觉', '工具使用不当', '未遵循指令', '回复不完整', '格式问题', '冗长啰嗦', '安全合规风险', '拒答不当']
export const SEVERITY: Record<string, { label: string; tone: string }> = {
  high: { label: '严重', tone: 'tag-red' }, medium: { label: '一般', tone: 'tag-orange' }, low: { label: '轻微', tone: '' },
}

/** 分数颜色：≥85 绿、≥60 蓝、其余红 */
export function scoreTone(s: number | null | undefined) {
  if (s == null) return ''
  return s >= 85 ? 'good' : s >= 60 ? 'ok' : 'bad'
}
export function fmtScore(s: number | string | null | undefined) {
  if (s == null || s === '') return '—'
  const n = Number(s)
  return Number.isInteger(n) ? String(n) : n.toFixed(1)
}
