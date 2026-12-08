/**
 * 图标语言（B 档）：单一线宽 1.6 / 24 网格 / 圆头圆角 / 无填充，随 currentColor 着色。
 *
 * 不引第三方图标库的原因：本机 npm 树损坏装不了包；且这里需要的图标语义有限。
 * 自绘的好处是线宽、端点、光学尺寸全站一致——"一眼 Element 默认后台"的主因之一就是图标混用。
 *
 * 导出名沿用原 @element-plus/icons-vue 的命名，各业务文件只改 import 路径，模板无需改动。
 */
import { h, type FunctionalComponent } from 'vue'

type Attrs = Record<string, string | number>
type Node = [string, Attrs]

/** 24 网格、1em 见方：字体多大图标多大（配合 .el-icon 的 font-size 生效） */
function icon(nodes: Node[], strokeWidth = 1.6): FunctionalComponent {
  return () =>
    h(
      'svg',
      {
        xmlns: 'http://www.w3.org/2000/svg',
        viewBox: '0 0 24 24',
        width: '1em',
        height: '1em',
        fill: 'none',
        stroke: 'currentColor',
        'stroke-width': strokeWidth,
        'stroke-linecap': 'round',
        'stroke-linejoin': 'round',
        'aria-hidden': 'true',
        focusable: 'false'
      },
      nodes.map(([tag, attrs]) => h(tag, attrs))
    )
}

const circle = (cx: number, cy: number, r: number): Node => ['circle', { cx, cy, r }]
const line = (d: string): Node => ['path', { d }]
const rect = (x: number, y: number, w: number, hh: number, rx = 0): Node => [
  'rect',
  { x, y, width: w, height: hh, rx }
]

/* ================= 操作 ================= */

export const Search = icon([circle(11, 11, 8), line('m21 21-4.35-4.35')])

export const Plus = icon([line('M12 5v14'), line('M5 12h14')])

export const Check = icon([line('m20 6-11 11-5-5')])

export const Edit = icon([line('M12 20h9'), line('M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4Z')])

export const Delete = icon([
  line('M3 6h18'),
  line('M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6'),
  line('M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2')
])

export const MoreFilled = icon([circle(5, 12, 1), circle(12, 12, 1), circle(19, 12, 1)])

export const Refresh = icon([
  line('M23 4v6h-6'),
  line('M1 20v-6h6'),
  line('M3.51 9a9 9 0 0 1 14.85-3.36L23 10'),
  line('M1 14l4.64 4.36A9 9 0 0 0 20.49 15')
])

export const Upload = icon([
  line('M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4'),
  line('m17 8-5-5-5 5'),
  line('M12 3v12')
])

export const CopyDocument = icon([
  rect(9, 9, 13, 13, 2),
  line('M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1')
])

export const FullScreen = icon([
  line('M8 3H5a2 2 0 0 0-2 2v3'),
  line('M21 8V5a2 2 0 0 0-2-2h-3'),
  line('M3 16v3a2 2 0 0 0 2 2h3'),
  line('M16 21h3a2 2 0 0 0 2-2v-3')
])

/** 测试连接：两段扣合的链条，比插头/闪电更贴近"校验连通性"的语义 */
export const Link = icon([
  line('M10 13a5 5 0 0 0 7.54.54l3-3a5 5 0 0 0-7.07-7.07l-1.72 1.71'),
  line('M14 11a5 5 0 0 0-7.54-.54l-3 3a5 5 0 0 0 7.07 7.07l1.71-1.71')
])

/* ================= 状态（Filled 变体 = 同形加粗，不引入第二套语言） ================= */

export const CircleCheck = icon([
  line('M22 11.08V12a10 10 0 1 1-5.93-9.14'),
  line('m22 4-10 10.01-3-3')
])

export const CircleCheckFilled = icon(
  [line('M22 11.08V12a10 10 0 1 1-5.93-9.14'), line('m22 4-10 10.01-3-3')],
  2.4
)

export const CircleCloseFilled = icon([circle(12, 12, 10), line('m15 9-6 6'), line('m9 9 6 6')], 2.4)

export const Warning = icon([
  line('m10.29 3.86-8.47 14.14A2 2 0 0 0 3.53 21h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z'),
  line('M12 9v4'),
  line('M12 17h.01')
])

export const WarningFilled = icon(
  [
    line('m10.29 3.86-8.47 14.14A2 2 0 0 0 3.53 21h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z'),
    line('M12 9v4'),
    line('M12 17h.01')
  ],
  2.4
)

export const InfoFilled = icon([circle(12, 12, 10), line('M12 16v-4'), line('M12 8h.01')])

export const Loading = icon([
  line('M12 2v4'),
  line('M12 18v4'),
  line('m4.93 4.93 2.83 2.83'),
  line('m16.24 16.24 2.83 2.83'),
  line('M2 12h4'),
  line('M18 12h4'),
  line('m4.93 19.07 2.83-2.83'),
  line('m16.24 7.76 2.83-2.83')
])

export const Clock = icon([circle(12, 12, 10), line('M12 6v6l4 2')])

export const Timer = icon([circle(12, 13, 8), line('M12 9v4l2 2'), line('M9 2h6')])

export const CaretTop = icon([line('m18 15-6-6-6 6')])

export const CaretBottom = icon([line('m6 9 6 6 6-6')])

export const ArrowDown = icon([line('m6 9 6 6 6-6')])

/* ================= 导航 / 对象 ================= */

export const Box = icon([
  line('M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16Z'),
  line('m3.3 7 8.7 5 8.7-5'),
  line('M12 22V12')
])

export const Cpu = icon([
  rect(4, 4, 16, 16, 2),
  rect(9, 9, 6, 6, 1),
  line('M9 2v2'),
  line('M15 2v2'),
  line('M9 20v2'),
  line('M15 20v2'),
  line('M2 9h2'),
  line('M2 15h2'),
  line('M20 9h2'),
  line('M20 15h2')
])

export const Aim = icon([
  circle(12, 12, 10),
  line('M22 12h-4'),
  line('M6 12H2'),
  line('M12 6V2'),
  line('M12 22v-4')
])

export const Odometer = icon([
  line('M12 14l3.5-3.5'),
  line('M3.34 19a10 10 0 1 1 17.32 0')
])

export const Setting = icon([
  line('M4 21v-7'),
  line('M4 10V3'),
  line('M12 21v-9'),
  line('M12 8V3'),
  line('M20 21v-5'),
  line('M20 12V3'),
  line('M1 14h6'),
  line('M9 8h6'),
  line('M17 16h6')
])

export const Fold = icon([rect(3, 3, 18, 18, 2), line('M9 3v18'), line('m16 15-3-3 3-3')])

export const Expand = icon([rect(3, 3, 18, 18, 2), line('M9 3v18'), line('m14 9 3 3-3 3')])

export const Folder = icon([
  line('M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2Z')
])

/** 审计/日志：写字板而非显示器，语义更准 */
export const Monitor = icon([
  line('M16 4h2a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2h2'),
  rect(8, 2, 8, 4, 1)
])

export const User = icon([
  line('M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2'),
  circle(12, 7, 4)
])

export const UserFilled = icon([circle(12, 8, 5), line('M20 21a8 8 0 0 0-16 0')])

export const Lock = icon([rect(3, 11, 18, 11, 2), line('M7 11V7a5 5 0 0 1 10 0v4')])

export const Moon = icon([line('M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79Z')])

export const Sunny = icon([
  circle(12, 12, 4),
  line('M12 2v2'),
  line('M12 20v2'),
  line('m4.93 4.93 1.41 1.41'),
  line('m17.66 17.66 1.41 1.41'),
  line('M2 12h2'),
  line('M20 12h2'),
  line('m6.34 17.66-1.41 1.41'),
  line('m19.07 4.93-1.41 1.41')
])

export const DataLine = icon([line('M22 12h-4l-3 9L9 3l-3 9H2')])

export const Collection = icon([
  line('m12 2 9 5-9 5-9-5 9-5Z'),
  line('m3 12 9 5 9-5'),
  line('m3 17 9 5 9-5')
])
