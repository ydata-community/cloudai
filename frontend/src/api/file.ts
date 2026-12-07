import { http, authedUrl, Page } from './http'

export const fileApi = {
  list: (q: Record<string, any>) => http.get<Page<any>>('/files', q),
  /** 某个分类下有文件的 Agent 及文件数（none：未归属任何 Agent 的文件数） */
  agents: (category: string) => http.get<{ agents: FileAgent[]; none: number; total: number }>('/files/agents', { category }, { silent: true }),
  upload: (file: File, name?: string, source = 'manual') => {
    const fd = new FormData()
    fd.append('file', file)
    if (name) fd.append('name', name)
    fd.append('source', source)
    return http.upload<any>('/files', fd)
  },
  text: (id: string) => http.get<{ name: string; mimeType: string; content: string }>(`/files/${id}/text`),
  remove: (id: string) => http.del(`/files/${id}`),
  batchRemove: (ids: string[]) => http.post<{ deleted: number; failed: { id: string; name: string; reason: string }[] }>('/files/batch-delete', { ids }),
  url: (id: string, inline = false) => authedUrl(`/files/${id}/download`, inline ? { inline: 1 } : {}),
}

export interface FileAgent { id: string; name: string; avatar?: string; deleted?: boolean; count?: number }

export const SOURCE_TAG: Record<string, string> = { chat: '聊天附件', manual: '手动上传', agent: 'Agent 产出', summary: '对话总结' }
