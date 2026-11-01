/**
 * 品牌像素标
 * ------------------------------------------------------------
 * 四个荧光笔黄方块 + 两个白点，构成一个"残缺的方括号"意象。
 * 用像素方块而不是路径描边，是为了和图标、边框、投影保持同一套几何语言
 * （整个站没有任何一条曲线）。
 *
 * 尺寸用 8 的倍数，像素格才落在整像素上。
 */
export function LogoMark({ size = 20 }: { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 8 8"
      shapeRendering="crispEdges"
      aria-hidden="true"
      focusable="false"
    >
      <g style={{ fill: 'var(--mark)' }}>
        <rect x="1" y="1" width="2" height="2" />
        <rect x="5" y="1" width="2" height="2" />
        <rect x="1" y="5" width="2" height="2" />
        <rect x="4" y="4" width="2" height="2" />
      </g>
      <g style={{ fill: 'var(--on-stage)' }}>
        <rect x="4" y="6" width="1" height="1" />
        <rect x="6" y="6" width="1" height="1" />
      </g>
    </svg>
  )
}
