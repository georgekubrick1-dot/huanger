/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import {Platform} from 'react-native';

let tagFontFamily: string | undefined;
/** Call once after the host has loaded the full licensed decorative font. No public-font override. */
export function configureTypography(options: {tagFontFamily: string}): void {
  if (Object.keys(options).some(key => key !== 'tagFontFamily') || !options.tagFontFamily?.trim()) throw new TypeError('configureTypography requires a loaded tagFontFamily');
  tagFontFamily = options.tagFontFamily;
}
export function getDecorativeFontFamily(): string | undefined { return tagFontFamily; }
export function getSystemFontFamily(): string | undefined { return Platform.OS === 'ios' ? 'PingFang SC' : undefined; }
