/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React from 'react';
import {SvgXml} from 'react-native-svg';
import {useSkin} from '../skin';
import {iconLibrary, type IconName} from './icons.generated';

export interface XhIconProps { name: IconName; size?: number; accessibilityLabel?: string }
/** Icon from 「03 · Icons 图标库」 by library name (e.g. `memory-28`); light / dark artwork follows the skin. */
export function XhIcon({name, size, accessibilityLabel}: XhIconProps) {
  const skin = useSkin();
  const item = iconLibrary[name] as {width: number; height: number; light?: string; dark?: string};
  if (!item) throw new TypeError(`XhIcon: unknown icon ${String(name)}`);
  const xml = (skin === 'dark' ? item.dark : item.light) ?? item.light ?? item.dark!;
  const w = size ?? item.width; const h = size ? size * item.height / item.width : item.height;
  return <SvgXml xml={xml} width={w} height={h} accessible={!!accessibilityLabel} accessibilityLabel={accessibilityLabel} />;
}
