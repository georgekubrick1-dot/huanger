/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React from 'react';
import {Image} from 'react-native';
import {medalImages} from './medals.generated';

export type MedalCategory = '干饭雷达' | '乐子侦探' | '机位猎手' | '种草官' | '吃货' | '局头' | '闲晃 x 天' | '本地推荐官' | '摄影馆' | '闲晃总等级' | '开路人' | '修路人';
export type MedalLevel = 'L1' | 'L2' | 'L3' | 'L4' | 'L5' | 'L6' | 'L7';
const IDENTITY: MedalCategory[] = ['本地推荐官', '摄影馆'];
function key(kind: 'large' | 'small', category: MedalCategory, level: MedalLevel | undefined, lit: boolean) {
  const lv = IDENTITY.includes(category) ? '无' : level;
  if (!lv) throw new TypeError(`${category} needs a level L1–L7`);
  const k = `${kind}|${category}|${lv}|${lit ? 'on' : 'off'}`;
  const src = medalImages[k] ?? (kind === 'small' ? medalImages[`${kind}|${category}|${lv}|on`] : undefined);
  if (src == null) throw new TypeError(`No medal artwork for ${k}`);
  return src;
}
/** Figma 「勋章-小图·个人主页」: 24×24 (闲晃总等级 26×26), white rim included, same in both skins. Fixed size, no size prop. */
export function MedalSmall({category, level, accessibilityLabel}: {category: MedalCategory; level?: MedalLevel; accessibilityLabel?: string}) {
  const s = category === '闲晃总等级' ? 26 : 24;
  return <Image source={key('small', category, level, true)} style={{width: s, height: s}} accessibilityLabel={accessibilityLabel ?? `${category}${level ?? ''}`} />;
}
/** Figma 「勋章-大图·会员权益」: membership page artwork, 208×208 as on the 会员权益 page, lit or unlit. No size prop by design. */
export function MedalLarge({category, level, lit = true, accessibilityLabel}: {category: MedalCategory; level?: MedalLevel; lit?: boolean; accessibilityLabel?: string}) {
  return <Image source={key('large', category, level, lit)} style={{width: 208, height: 208}} accessibilityLabel={accessibilityLabel ?? `${category}${level ?? ''}`} />;
}
