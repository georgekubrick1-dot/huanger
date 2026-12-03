/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
/** Font family names registered by the host app (Noto Sans SC per weight, LXGW WenKai TC for handwritten text). */
let fonts: {regular?: string; medium?: string; bold?: string; black?: string; handwritten?: string} = {};
/**
 * Register the loaded font family names once at app start. Pass one family for all weights, or one per weight
 * when the host loads Noto Sans SC as separate static fonts (Android needs that).
 */
export function configureV2Fonts(opts: {regular?: string; medium?: string; bold?: string; black?: string; handwritten?: string}) { fonts = {...opts}; }
export function fontFor(weight: string, handwritten: boolean): string | undefined {
  if (handwritten) return fonts.handwritten ?? fonts.bold ?? fonts.regular;
  if (weight === '900') return fonts.black ?? fonts.bold ?? fonts.regular;
  if (weight === '700') return fonts.bold ?? fonts.regular;
  if (weight === '500') return fonts.medium ?? fonts.regular;
  return fonts.regular;
}
