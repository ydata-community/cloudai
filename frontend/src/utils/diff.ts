/** 行级文本对比（LCS），用于展示提示词改动 */
export interface DiffLine {
  type: 'same' | 'add' | 'del'
  text: string
  /** 旧文本行号（del / same） */
  a?: number
  /** 新文本行号（add / same） */
  b?: number
}

export function lineDiff(oldText: string, newText: string): DiffLine[] {
  const a = (oldText || '').replace(/\r\n/g, '\n').split('\n')
  const b = (newText || '').replace(/\r\n/g, '\n').split('\n')
  // 先去掉相同的头尾，缩小 LCS 规模
  let head = 0
  while (head < a.length && head < b.length && a[head] === b[head]) head++
  let tail = 0
  while (tail < a.length - head && tail < b.length - head && a[a.length - 1 - tail] === b[b.length - 1 - tail]) tail++
  const am = a.slice(head, a.length - tail)
  const bm = b.slice(head, b.length - tail)

  const out: DiffLine[] = []
  for (let i = 0; i < head; i++) out.push({ type: 'same', text: a[i], a: i + 1, b: i + 1 })

  const n = am.length
  const m = bm.length
  if (n * m > 4_000_000) {
    // 文本过大：不做逐行匹配，中间整体视为替换
    am.forEach((t, i) => out.push({ type: 'del', text: t, a: head + i + 1 }))
    bm.forEach((t, j) => out.push({ type: 'add', text: t, b: head + j + 1 }))
  } else {
    const w = m + 1
    const dp = new Uint32Array((n + 1) * w)
    for (let i = n - 1; i >= 0; i--) {
      for (let j = m - 1; j >= 0; j--) {
        dp[i * w + j] = am[i] === bm[j] ? dp[(i + 1) * w + j + 1] + 1 : Math.max(dp[(i + 1) * w + j], dp[i * w + j + 1])
      }
    }
    let i = 0
    let j = 0
    while (i < n && j < m) {
      if (am[i] === bm[j]) {
        out.push({ type: 'same', text: am[i], a: head + i + 1, b: head + j + 1 })
        i++
        j++
      } else if (dp[(i + 1) * w + j] >= dp[i * w + j + 1]) {
        out.push({ type: 'del', text: am[i], a: head + i + 1 })
        i++
      } else {
        out.push({ type: 'add', text: bm[j], b: head + j + 1 })
        j++
      }
    }
    for (; i < n; i++) out.push({ type: 'del', text: am[i], a: head + i + 1 })
    for (; j < m; j++) out.push({ type: 'add', text: bm[j], b: head + j + 1 })
  }

  for (let k = 0; k < tail; k++) {
    const ai = a.length - tail + k
    const bi = b.length - tail + k
    out.push({ type: 'same', text: a[ai], a: ai + 1, b: bi + 1 })
  }
  return out
}

export function diffStat(lines: DiffLine[]) {
  let add = 0
  let del = 0
  for (const l of lines) {
    if (l.type === 'add') add++
    else if (l.type === 'del') del++
  }
  return { add, del }
}
