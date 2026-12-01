/** 评价指标分字典 → 雷达图入参（空值/非法值归 0，保持多边形形状） */
export function toMetricRecord(
  src: Record<string, number> | null | undefined
): Record<string, number> {
  const out: Record<string, number> = {}
  if (!src) return out
  for (const [key, value] of Object.entries(src)) {
    out[key] = Number(value) || 0
  }
  return out
}
