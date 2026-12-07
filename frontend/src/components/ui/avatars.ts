/**
 * Agent 预设头像：20 个矢量小机器人，任意尺寸都清晰。
 *
 * 每个头像只用两种颜色，跟随当前配色（见 AgentAvatar.vue 里的样式）：
 *   f  前景色实心（头、天线球）     o  前景色半透明（耳朵、尾焰等次要部分）
 *   b  底色实心（面罩，看起来像镂空） l  前景色线条     lb 底色线条（画在头上的表情）
 *   r  给实心形状加圆角描边          t / k  线条变细 / 变粗
 * 画布是 64 × 64。Agent 上保存的是 preset:<序号>，所以只能在末尾追加，不要调整顺序。
 */
export interface PresetAvatar { key: string; name: string; svg: string }

/** 面罩：一条胶囊形 */
const visor = (x: number, y: number, w: number, h: number) => `<rect class="b" x="${x}" y="${y}" width="${w}" height="${h}" rx="${h / 2}"/>`
/** 一对竖着的胶囊形眼睛 */
const eyes = (cy: number, gap = 10, w = 4.4, h = 7.8, cx = 32, cls = 'f') =>
  [cx - gap / 2, cx + gap / 2].map((x) => `<rect class="${cls}" x="${x - w / 2}" y="${cy - h / 2}" width="${w}" height="${h}" rx="${w / 2}"/>`).join('')
/** 标准的头 + 面罩 + 眼睛 */
const HEAD = '<rect class="f" x="13" y="23" width="38" height="29" rx="11"/>'
const face = (cy = 37.5) => visor(18.5, cy - 7.5, 27, 15) + eyes(cy)

export const PRESET_AVATARS: PresetAvatar[] = [
  {
    key: 'assistant', name: '小助手',
    svg: '<path class="l" d="M32 23v-7"/><circle class="f" cx="32" cy="12.5" r="3.6"/>'
      + '<rect class="o" x="7.5" y="32" width="4" height="11" rx="2"/><rect class="o" x="52.5" y="32" width="4" height="11" rx="2"/>'
      + HEAD + face(),
  },
  {
    key: 'coder', name: '程序员',
    svg: '<path class="l" d="M23 22v-6M41 22v-6"/><circle class="f" cx="23" cy="14" r="2.6"/><circle class="f" cx="41" cy="14" r="2.6"/>'
      + '<rect class="f" x="12" y="22" width="40" height="30" rx="8"/><rect class="b" x="17" y="28" width="30" height="18" rx="5"/>'
      + '<path class="l t" d="M26.5 33l-4.5 4 4.5 4M37.5 33l4.5 4-4.5 4M34 31.5l-4 11"/>',
  },
  {
    key: 'idea', name: '灵感家',
    svg: '<path class="l" d="M32 16v-6M19.5 20.5l-4-5M44.5 20.5l4-5"/><circle class="f" cx="32" cy="38" r="16.5"/>'
      + visor(19.5, 31, 25, 14) + eyes(38),
  },
  {
    key: 'explorer', name: '探索者',
    svg: '<path class="l" d="M24 26l-5.500-10M40 26l5.500-10"/><circle class="f" cx="18" cy="14" r="3.2"/><circle class="f" cx="46" cy="14" r="3.2"/>'
      + '<ellipse class="f" cx="32" cy="39" rx="20" ry="14.5"/>'
      + '<circle class="b" cx="24" cy="39" r="6.6"/><circle class="b" cx="40" cy="39" r="6.6"/>'
      + '<circle class="f" cx="25.2" cy="39" r="2.6"/><circle class="f" cx="38.8" cy="39" r="2.6"/>',
  },
  {
    key: 'support', name: '客服',
    svg: '<path class="l t" d="M11.500 33a20.500 20.500 0 0 1 41 0"/>'
      + '<rect class="f" x="8" y="31" width="7" height="14" rx="3.5"/><rect class="f" x="49" y="31" width="7" height="14" rx="3.500"/>'
      + '<path class="l t" d="M11.500 45q0 10.500 11.500 10.500"/><circle class="f" cx="25" cy="55.5" r="2.8"/>'
      + '<rect class="f" x="18.500" y="20.500" width="27" height="28.500" rx="11"/>'
      + '<path class="lb" d="M23.500 33.500q2.500-3.600 5 0M35.500 33.500q2.500-3.600 5 0M26.500 39.500q5.500 4.800 11 0"/>',
  },
  {
    key: 'engineer', name: '工程师',
    svg: '<path class="f" d="M15 27a17 15 0 0 1 34 0z"/><rect class="f" x="9.5" y="25" width="45" height="5" rx="2.5"/><path class="lb" d="M32 14v10"/>'
      + '<rect class="f" x="15" y="33" width="34" height="20" rx="9"/>'
      + visor(20, 37, 24, 11) + eyes(42.5, 9, 3.8, 6),
  },
  {
    key: 'analyst', name: '分析师',
    svg: '<rect class="o" x="23" y="15" width="4.4" height="6" rx="1.6"/><rect class="f" x="29.8" y="10" width="4.4" height="11" rx="1.6"/><rect class="o" x="36.6" y="13" width="4.4" height="8" rx="1.6"/>'
      + HEAD
      + '<circle class="b" cx="24.5" cy="37.5" r="6.8"/><circle class="b" cx="39.5" cy="37.5" r="6.8"/><path class="lb" d="M30.500 37.500h3M17.700 37.500H13M46.300 37.500H51"/>'
      + eyes(37.5, 15, 3.6, 6),
  },
  {
    key: 'cat', name: '小猫',
    svg: '<path class="f r" d="M15.500 31V15.500l12 8.500zM48.500 31V15.500l-12 8.500z"/><rect class="f" x="13" y="23" width="38" height="29" rx="12"/>' + face(38),
  },
  {
    key: 'guard', name: '守卫',
    svg: '<path class="f r" d="M32 10l18 6v13c0 12-7.500 20-18 25-10.500-5-18-13-18-25V16z"/>'
      + visor(20, 22, 24, 13) + eyes(28.5, 9, 4, 7)
      + '<path class="lb" d="M27 42l3.600 3.600 6.800-7.400"/>',
  },
  {
    key: 'data', name: '数据师',
    svg: '<path class="f" d="M15 19v27a17 6.500 0 0 0 34 0V19z"/><ellipse class="f" cx="32" cy="19" rx="17" ry="6.5"/>'
      + '<path class="lb t" d="M15 20.500a17 6.500 0 0 0 34 0"/>'
      + visor(20, 31, 24, 13) + eyes(37.5, 9, 4, 7),
  },
  {
    key: 'cloud', name: '小云',
    svg: '<path class="f" d="M19 51a10 10 0 0 1-1.600-19.900A13 13 0 0 1 42.600 27 12.500 12.500 0 0 1 46 51z"/>'
      + visor(21, 35, 22, 12) + eyes(41, 8.6, 3.8, 6.4),
  },
  {
    key: 'translator', name: '翻译官',
    svg: '<path class="f r" d="M22 13h20a10 10 0 0 1 10 10v13a10 10 0 0 1-10 10H31l-9 8v-8a10 10 0 0 1-10-10V23a10 10 0 0 1 10-10z"/>'
      + eyes(27.5, 12, 4.4, 8, 32, 'b') + '<path class="lb" d="M27 37.500q5 3.600 10 0"/>',
  },
  {
    key: 'mentor', name: '导师',
    svg: '<path class="f r" d="M32 9l21 8.500-21 8.500-21-8.500z"/><path class="l t" d="M49.500 19v8.500"/><circle class="f" cx="49.5" cy="29.5" r="2.4"/>'
      + '<rect class="f" x="15" y="30" width="34" height="23" rx="10"/>'
      + visor(20, 35, 24, 12) + eyes(41, 9, 3.8, 6.4),
  },
  {
    key: 'ghost', name: '幽灵',
    svg: '<path class="f r" d="M14 53V30a18 18 0 0 1 36 0v23l-6-5-6 5-6-5-6 5-6-5z"/>' + visor(19, 25, 26, 14.5) + eyes(32.2, 10, 4.4, 7.6),
  },
  {
    key: 'tester', name: '测试员',
    svg: '<path class="l" d="M26 25q-2-9-9.500-10M38 25q2-9 9.500-10"/>'
      + '<path class="l" d="M17.500 34l-8.500-3.500M16 41H7M18.500 47.500l-8 4.500M46.500 34l8.500-3.500M48 41h9M45.500 47.500l8 4.500"/>'
      + '<circle class="f" cx="32" cy="39" r="15.5"/>'
      + visor(21, 32.5, 22, 13) + eyes(39, 8.6, 4, 7),
  },
  {
    key: 'rocket', name: '火箭',
    svg: '<path class="o" d="M21 36l-9.500 10v7l9.500-4zM43 36l9.500 10v7L43 49z"/><path class="o" d="M27 51h10l-5 8z"/>'
      + '<path class="f r" d="M32 7c8.500 7 12 16.500 12 27v15H20V34c0-10.500 3.500-20 12-27z"/>'
      + '<circle class="b" cx="32" cy="29" r="8"/>' + eyes(29, 6.4, 3, 5.6)
      + '<path class="lb t" d="M26 43h12"/>',
  },
  {
    key: 'searcher', name: '搜索家',
    svg: '<path class="l k" d="M42 43l10.500 10.500"/><circle class="f" cx="28" cy="29" r="18"/>'
      + visor(15.5, 22, 25, 14) + eyes(29, 9.6, 4.2, 7.4, 28),
  },
  {
    key: 'anchor', name: '播报员',
    svg: '<path class="l" d="M32 22l-8.500-10.500M32 22l8.500-10.500M20 50v4.500M44 50v4.500"/>'
      + '<rect class="f" x="10" y="21" width="44" height="30" rx="8"/><rect class="b" x="15" y="26" width="27" height="20" rx="6"/>'
      + eyes(36, 9.6, 4.2, 7.4, 28.5)
      + '<circle class="b" cx="47.5" cy="31" r="2.3"/><circle class="b" cx="47.5" cy="38.5" r="2.3"/>',
  },
  {
    key: 'scientist', name: '科学家',
    svg: '<ellipse class="l t" cx="32" cy="34" rx="25" ry="9.5" transform="rotate(-24 32 34)"/>'
      + '<circle class="f" cx="54.8" cy="23.8" r="3.2"/><circle class="o" cx="9.2" cy="44.2" r="3.2"/>'
      + '<circle class="f" cx="32" cy="34" r="14.5"/>'
      + visor(21.5, 27.5, 21, 13) + eyes(34, 8.4, 3.8, 6.8),
  },
  {
    key: 'captain', name: '队长',
    svg: '<path class="f r" d="M17 23V10.500l8 7 7-9.500 7 9.500 8-7V23z"/><rect class="f" x="13" y="27" width="38" height="26" rx="11"/>'
      + visor(18.5, 32.5, 27, 14) + eyes(39.5),
  },
]
