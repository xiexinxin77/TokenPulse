// Shared ECharts styling so every chart reads as one system:
// same font stack, tabular numerals, and a refined tooltip surface.

export const CHART_FONT = "Inter, -apple-system, BlinkMacSystemFont, 'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei', sans-serif"

export function tooltipBase(colors) {
  const c = colors || {}
  const surface = c.overlay || c.surface || '#ffffff'
  const border = c.border || '#e5e9f0'
  const text = c.text || '#111827'
  const shadow = c.shadowPop || '0 1px 2px rgba(15,23,42,.06), 0 8px 24px rgba(15,23,42,.10)'
  return {
    backgroundColor: surface,
    borderColor: border,
    borderWidth: 1,
    padding: [10, 12],
    textStyle: { color: text, fontSize: 12, fontFamily: CHART_FONT },
    extraCssText: `border-radius:10px;box-shadow:${shadow};font-variant-numeric:tabular-nums;min-width:180px;`,
    transitionDuration: 0.12
  }
}

export function tooltipRow(color, label, value, opts) {
  const o = opts || {}
  const swatch = color
    ? `<span style="display:inline-block;width:8px;height:8px;border-radius:2px;background:${color};margin-right:8px;flex-shrink:0"></span>`
    : ''
  const labelColor = o.muted || 'inherit'
  return `<div style="display:flex;align-items:center;justify-content:space-between;gap:18px;line-height:20px">`
    + `<span style="display:inline-flex;align-items:center;color:${labelColor}">${swatch}${label}</span>`
    + `<span style="font-weight:600">${value}</span></div>`
}

export function tooltipHeading(text, extra, muted) {
  return `<div style="display:flex;justify-content:space-between;gap:12px;font-weight:600;margin-bottom:6px">`
    + `<span>${text}</span>${extra ? `<span style="font-weight:500;color:${muted || 'inherit'}">${extra}</span>` : ''}</div>`
}
