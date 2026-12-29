/**
 * 设计库副本 `vendor/xianhuang/design-rn`(design-library-rn 0.3.0 @62e302a)接到 huanger 数据的适配层。
 * 设计库组件强校验 props(多出的键、空字符串、非 https 图片地址都会直接抛错),页面先经这里整理成组件要的形状,
 * 不改组件内部。见 [ADR 0012](../../../docs/decisions/0012-业务页引入设计库design-rn副本.md)。
 */

/**
 * 图片地址:设计库只收 `https://` 开头、没有空白的地址(`cards.tsx` 的 `media()`;`inputs.tsx` 的 Avatar 还要求有路径)。
 * huanger 后端给的签名地址本来就是 https、签名在 query 里,原样通过;http、相对路径、带空白的交给组件的占位图。
 */
export function libMedia(url: string | null | undefined): string | undefined {
  if (url == null) {
    return undefined;
  }
  const u = url.trim();
  return /^https:\/\/[^/\s?#]+\/\S*$/i.test(u) &&
    !/figma\.com\/api\/mcp/i.test(u)
    ? u
    : undefined;
}

/** 可选文字:空白算没有(组件把 `''` 当缺省,但空白串会画出空行)。 */
export function libText(s: string | null | undefined): string | undefined {
  return s != null && s.trim() !== '' ? s.trim() : undefined;
}

/** 字符串数组:去空白、去重、截到组件上限。 */
export function libList(
  xs: readonly (string | null | undefined)[],
  max: number,
): string[] {
  const out: string[] = [];
  for (const x of xs) {
    const t = libText(x);
    if (t && !out.includes(t)) {
      out.push(t);
    }
  }
  return out.slice(0, max);
}

/** 非负整数(人数类)。 */
export function libCount(n: number | null | undefined): number | undefined {
  return n != null && Number.isFinite(n) && n >= 0 ? Math.round(n) : undefined;
}
