/**
 * 商城描述安全渲染（只认换行标签，其余一律转义）。
 *
 * 背景：应用说明来自云端 apps.json（外源数据），直接 v-html 渲染等于把
 * <script> / onerror 送进带 ToolboxBridge 的 WebView。这里做白名单式处理：
 *   - 只把 <br> / <br/> / <br /> 当作换行
 *   - 其余 & < > " ' 全部转义成实体
 *   - 换行统一转成 <br>
 * 我们自己写的说明只用 <br> 分段，所以渲染结果与改动前一致。
 */
export function safeHtml(src) {
  if (src === null || src === undefined) return '';
  return String(src)
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/\n/g, '<br>');
}

export default safeHtml;