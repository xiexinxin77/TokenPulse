export function buildSparklineGeometry(values, width = 88, height = 26) {
  const nums = Array.isArray(values)
    ? values.map((v) => Number(v || 0)).filter((v) => Number.isFinite(v))
    : []
  if (nums.length < 2) {
    return { linePath: '', areaPath: '', hasData: false }
  }

  let min = nums[0]
  let max = nums[0]
  for (let i = 1; i < nums.length; i++) {
    if (nums[i] < min) min = nums[i]
    if (nums[i] > max) max = nums[i]
  }

  const padY = 2
  const usableH = Math.max(1, height - padY * 2)
  const span = max - min
  const stepX = width / (nums.length - 1)
  const pts = []

  for (let i = 0; i < nums.length; i++) {
    const x = Number((i * stepX).toFixed(2))
    const ratio = span > 0 ? (nums[i] - min) / span : 0.5
    const y = Number((height - padY - ratio * usableH).toFixed(2))
    pts.push([x, y])
  }

  const linePath = pts.map((p, idx) => `${idx === 0 ? 'M' : 'L'}${p[0]} ${p[1]}`).join(' ')
  const areaPath = `${linePath} L${width} ${height} L0 ${height} Z`
  return {
    linePath,
    areaPath,
    hasData: max > 0
  }
}
