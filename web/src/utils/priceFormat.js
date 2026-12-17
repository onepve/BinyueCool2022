// 油价有的地方是三位小数（如 7.585），有的是两位（如 7.58）。
// 两位能完整表示时按两位显示（7.60），有第三位才显示三位（7.585）。
export function fmtOilPrice(v) {
  if (v === null || v === undefined || v === '') return '';
  const n = Number(v);
  if (!Number.isFinite(n)) return '';
  const s = n.toFixed(3);
  return s.endsWith('0') ? n.toFixed(2) : s;
}
