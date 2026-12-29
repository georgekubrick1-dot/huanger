/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
/**
 * Generic renderer of the Figma component specs (components.generated.ts).
 * Layout follows Figma auto layout 1:1 (direction, padding, gap, alignment, hug / fill / fixed),
 * colors are theme tokens resolved for the current skin, effects use the Figma effect styles.
 */
import React from 'react';
import {Image, Platform, Pressable, Text as RNText, View, type ImageSourcePropType, type TextStyle, type ViewStyle} from 'react-native';
import Svg, {Defs, LinearGradient, Path, Rect, Stop} from 'react-native-svg';
import {useSkin} from '../skin';
import {darkTheme, effects, lightTheme, palette, themeTypography} from './theme-tokens';
import {componentLibrary, designImages} from './components.generated';
import {medalImages} from './medals.generated';
import type {SpecColor, SpecComponent, SpecNode, SpecPaint} from './spec-types';
import {XhIcon} from './icon';
import {fontFor} from './fonts';

export interface XhComponentProps {
  /** Figma variant properties by their Figma name, e.g. {'类型': '主要', '尺寸': '小'}. 「主题」 follows SkinProvider. */
  variant?: Record<string, string>;
  /** Figma text properties, e.g. {'文案': '确定'}. */
  texts?: Record<string, string>;
  /** Figma boolean properties, e.g. {'显示跳过': false}. */
  flags?: Record<string, boolean>;
  /** Image slots by layer name (content images such as 店铺照片 / 头像). */
  images?: Record<string, ImageSourcePropType>;
  /** Press handlers for the pressable parts inside (by part name), or the whole component under key 'self'. */
  onPress?: Record<string, (() => void) | undefined>;
  /** Override the design width (only for components that are fixed width in Figma). */
  width?: number;
  accessibilityLabel?: string;
}

const lib = componentLibrary as Record<string, SpecComponent>;
const hex2 = (n: number) => Math.round(Math.max(0, Math.min(1, n)) * 255).toString(16).padStart(2, '0');
function withAlpha(hex: string, a: number): string {
  const h = hex.replace('#', '');
  const base = h.slice(0, 6); const own = h.length === 8 ? parseInt(h.slice(6, 8), 16) / 255 : 1;
  const alpha = own * a;
  return alpha >= 0.999 ? '#' + base.toUpperCase() : '#' + base.toUpperCase() + hex2(alpha).toUpperCase();
}
export function resolveColor(c: SpecColor | null | undefined, extra = 1): string | undefined {
  if (!c) return undefined;
  let hex: string | undefined;
  if (c.t) hex = (c.m === 'd' ? darkTheme : lightTheme)[c.t as keyof typeof lightTheme];
  if (!hex && c.p) hex = (palette as Record<string, string>)[c.p];
  if (!hex) hex = c.h;
  if (!hex) return undefined;
  return withAlpha(hex, (c.o ?? 1) * extra);
}

export function pickVariant(spec: SpecComponent, variant: Record<string, string> | undefined, dark: boolean): string {
  const keys = Object.keys(spec.tree);
  const want: Record<string, string> = {};
  for (const [k, v] of Object.entries(spec.variants)) want[k] = variant?.[k] ?? v.default;
  if (spec.themed) want['主题'] = dark ? '深色' : '浅色';
  const score = (key: string) => key.split('|').reduce((n, kv) => { const [k, v] = kv.split('='); return n + (want[k] === v ? 1 : 0); }, 0);
  let best = keys[0]; let bs = -1;
  for (const k of keys) { const s = score(k); if (s > bs) { bs = s; best = k; } }
  if (variant) for (const [k, v] of Object.entries(variant)) {
    if (k !== '主题' && !(k in spec.variants)) throw new TypeError(`${spec.figma}: unknown variant property ${k}`);
    if (k in spec.variants && !spec.variants[k].options.includes(v)) throw new TypeError(`${spec.figma}: ${k} must be one of ${spec.variants[k].options.join(' / ')}`);
  }
  return best;
}

function shadowCss(name?: string): string | undefined {
  const e = name ? (effects as Record<string, {effects: readonly {type: string; x?: number; y?: number; blur: number; spread?: number; color?: string}[]}>)[name] : undefined;
  if (!e) return undefined;
  const parts = e.effects.filter(x => x.type === 'drop' || x.type === 'inner').map(x => {
    const hex = x.color!.replace('#', ''); const r = parseInt(hex.slice(0, 2), 16), g = parseInt(hex.slice(2, 4), 16), b = parseInt(hex.slice(4, 6), 16);
    const a = hex.length === 8 ? parseInt(hex.slice(6, 8), 16) / 255 : 1;
    return `${x.type === 'inner' ? 'inset ' : ''}${x.x}px ${x.y}px ${x.blur}px ${x.spread ?? 0}px rgba(${r}, ${g}, ${b}, ${a.toFixed(3)})`;
  }).filter(s => !s.endsWith('0.000)'));
  return parts.length ? parts.join(', ') : undefined;
}

function textStyle(n: SpecNode): TextStyle {
  if (n.st) {
    const t = (themeTypography as Record<string, {fontSize: number; lineHeight: number | null; fontWeight: string; handwritten: boolean}>)[n.st];
    return {fontSize: t.fontSize, lineHeight: t.lineHeight ?? undefined, fontWeight: t.fontWeight as TextStyle['fontWeight'], fontFamily: fontFor(t.fontWeight, t.handwritten), includeFontPadding: false} as TextStyle;
  }
  const [fs, fw, lh] = n.font ?? [13, 'Regular', null];
  // mixed-style text (segments carry their own styles): the line box is the Figma text height
  if (n.seg && fs == null) return {fontSize: 13, lineHeight: n.h, fontFamily: fontFor('400', false), includeFontPadding: false} as TextStyle;
  const w = fw === 'Bold' ? '700' : fw === 'Medium' ? '500' : fw === 'Black' ? '900' : '400';
  return {fontSize: fs ?? 13, lineHeight: lh ?? undefined, fontWeight: w, fontFamily: fontFor(w, false), includeFontPadding: false} as TextStyle;
}

const JUST: Record<string, ViewStyle['justifyContent']> = {M: 'flex-start', C: 'center', X: 'flex-end', S: 'space-between'};
const ALIGN: Record<string, ViewStyle['alignItems']> = {M: 'flex-start', C: 'center', X: 'flex-end', B: 'baseline'};

interface Ctx { props: XhComponentProps; uid: string }
let gid = 0;
void gid;

function Gradient({paint, r, w, h}: {paint: Extract<SpecPaint, {grad: unknown}>; r?: number | number[]; w: number; h: number}) {
  const id = React.useMemo(() => 'g' + (++gid), []);
  const [x1, y1, x2, y2] = paint.grad;
  const rr = typeof r === 'number' ? Math.min(r, w / 2, h / 2) : 0;
  return <Svg style={{position: 'absolute', left: 0, top: 0, right: 0, bottom: 0}} width="100%" height="100%" pointerEvents="none">
    <Defs><LinearGradient id={id} x1={x1} y1={y1} x2={x2} y2={y2}>
      {paint.stops.map((s, i) => <Stop key={i} offset={s.at} stopColor={resolveColor(s, 1)?.slice(0, 7)} stopOpacity={s.a * (s.o ?? 1) * (paint.o ?? 1)} />)}
    </LinearGradient></Defs>
    <Rect x={0} y={0} width="100%" height="100%" rx={rr} ry={rr} fill={`url(#${id})`} />
  </Svg>;
}

function Vector({n}: {n: SpecNode}) {
  return <Svg width={n.w} height={n.h} viewBox={`0 0 ${n.w} ${n.h}`} pointerEvents="none">
    {n.paths!.map((p, i) => {
      const paint = p.p as SpecColor;
      return <Path key={i} d={p.d} fill={'grad' in p.p || 'img' in p.p ? '#00000000' : resolveColor(paint, p.o ?? 1)} fillRule={p.e ? 'evenodd' : 'nonzero'} transform={`matrix(${p.m.join(' ')})`} />;
    })}
  </Svg>;
}

function place(n: SpecNode, parent: SpecNode | null, s: ViewStyle) {
  if (!parent) return;
  const free = !parent.lay || n.abs;
  if (free) {
    s.position = 'absolute';
    const [h, v] = n.cons ?? ['MIN', 'MIN'];
    const pw = parent.w, ph = parent.h, x = n.x ?? 0, y = n.y ?? 0;
    if (h === 'STRETCH') { s.left = x; s.right = pw - x - n.w; } else if (h === 'MAX') { s.right = pw - x - n.w; s.width = n.w; } else if (h === 'CENTER') { s.left = x; s.width = n.w; } else if (h === 'SCALE') { s.left = `${x / pw * 100}%`; s.width = `${n.w / pw * 100}%`; } else { s.left = x; s.width = n.w; }
    if (v === 'STRETCH') { s.top = y; s.bottom = ph - y - n.h; } else if (v === 'MAX') { s.bottom = ph - y - n.h; s.height = n.h; } else if (v === 'CENTER') { s.top = y; s.height = n.h; } else if (v === 'SCALE') { s.top = `${y / ph * 100}%`; s.height = `${n.h / ph * 100}%`; } else { s.top = y; s.height = n.h; }
    return;
  }
  const row = parent.lay === 'H';
  const main = row ? n.sh : n.sv, cross = row ? n.sv : n.sh;
  if (main === 'f') { s.flexGrow = 1; s.flexShrink = 1; s.flexBasis = 0; } else if (main === 'x') { if (row) s.width = n.w; else s.height = n.h; s.flexShrink = 0; } else s.flexShrink = 0;
  if (cross === 'f') s.alignSelf = 'stretch'; else if (cross === 'x') { if (row) s.height = n.h; else s.width = n.w; }
}

function render(n: SpecNode, parent: SpecNode | null, ctx: Ctx, key: number | string): React.ReactNode {
  const {props} = ctx;
  if (n.show && props.flags?.[n.show] === false) return null;
  const s: ViewStyle = {};
  place(n, parent, s);
  if (!parent) { if (n.sh !== 'h') s.width = props.width ?? n.w; if (n.sv === 'x') s.height = n.h; }
  if (n.op != null) s.opacity = n.op;
  if (n.minw) s.minWidth = n.minw; if (n.maxw) s.maxWidth = n.maxw; if (n.minh) s.minHeight = n.minh;

  if (n.k === 'icon') return <View key={key} style={[s, {alignItems: 'center', justifyContent: 'center'}]} pointerEvents="none"><XhIcon name={n.icon as never} size={n.w} /></View>;
  if (n.k === 'medal') {
    const lv = /等级=(L\d)/.exec(n.variant ?? '')?.[1] ?? '无';
    const src = medalImages[`small|${n.medal}|${lv}|on`];
    return <Image key={key} source={src} style={[s as object, {width: n.w, height: n.h}]} accessibilityIgnoresInvertColors />;
  }
  if (n.k === 'vec') return <View key={key} style={[s, {width: n.w, height: n.h}]} pointerEvents="none"><Vector n={n} /></View>;
  if (n.k === 'text') {
    const value = (n.tp && props.texts?.[n.tp]) ?? n.text ?? '';
    const ts: TextStyle = {...textStyle(n), color: resolveColor(n.c as SpecColor), textAlign: n.ta === 'C' ? 'center' : n.ta === 'R' ? 'right' : n.ta === 'J' ? 'justify' : 'left'};
    if (n.ar === 'wh' && parent?.lay) { delete s.width; }
    const segs = n.seg && value === n.text ? n.seg : null;
    if (n.seg && s.height == null && !s.flexGrow) s.height = n.h; // mixed sizes inside one line would otherwise grow the box
    return <RNText key={key} style={[s as TextStyle, ts]} numberOfLines={n.lines}>
      {segs ? segs.map(([a, b, st, c], i) => <RNText key={i} style={{...(st ? textStyle({...n, st}) : {}), lineHeight: undefined, color: resolveColor(c)}}>{value.slice(a, b)}</RNText>) : value}
    </RNText>;
  }
  // box
  if (n.lay) {
    s.flexDirection = n.lay === 'H' ? 'row' : 'column';
    const [pt, pr, pb, pl] = n.p!;
    const sw = n.sil && n.stroke && n.sa !== 'C' ? (Array.isArray(n.sw) ? n.sw : [n.sw ?? 0, n.sw ?? 0, n.sw ?? 0, n.sw ?? 0]) as number[] : [0, 0, 0, 0];
    s.paddingTop = pt + sw[0]; s.paddingRight = pr + sw[1]; s.paddingBottom = pb + sw[2]; s.paddingLeft = pl + sw[3];
    if (n.gap === 'auto') s.justifyContent = 'space-between'; else { s.gap = n.gap; s.justifyContent = JUST[n.pa ?? 'M']; }
    s.alignItems = ALIGN[n.ca ?? 'M'];
    if (n.wrap != null) { s.flexWrap = 'wrap'; s.rowGap = n.wrap; }
  } else if (!parent || n.c) { if (s.width == null && !s.flexGrow && s.alignSelf !== 'stretch') s.width = n.w; if (s.height == null && !s.flexGrow) s.height = n.h; }
  if (typeof n.r === 'number') s.borderRadius = n.r >= 999 ? Math.min(n.w, n.h) / 2 : n.r;
  else if (Array.isArray(n.r)) { [s.borderTopLeftRadius, s.borderTopRightRadius, s.borderBottomRightRadius, s.borderBottomLeftRadius] = n.r; }
  if (n.clip) s.overflow = 'hidden';
  let gradient: React.ReactNode = null; let image: React.ReactNode = null; let border: React.ReactNode = null;
  for (const f of n.fill ?? []) {
    if ('grad' in f) gradient = <Gradient key="grad" paint={f} r={n.r} w={n.w} h={n.h} />;
    else if ('img' in f) {
      const src = (n.img && props.images?.[n.img]) ?? (f.img ? (designImages as Record<string, ImageSourcePropType>)[f.img] : undefined);
      if (src) image = <Image key="img" source={src} resizeMode={f.fit === 'fit' ? 'contain' : 'cover'} style={{position: 'absolute', left: 0, top: 0, right: 0, bottom: 0, borderRadius: s.borderRadius, width: '100%', height: '100%'}} />;
    } else { const c = resolveColor(f); if (c) s.backgroundColor = c; }
  }
  if (n.stroke && !('grad' in n.stroke) && !('img' in n.stroke)) {
    const c = resolveColor(n.stroke as SpecColor);
    if (c && !(c.length === 9 && c.endsWith('00'))) {
      // Figma strokes do not take layout space: draw them as an overlay (inside / center / outside)
      const b: ViewStyle = {position: 'absolute', borderColor: c, borderStyle: n.dash ? 'dashed' : 'solid'};
      const sw = Array.isArray(n.sw) ? Math.max(...n.sw) : (n.sw ?? 1);
      const inset = n.sa === 'O' ? -sw : n.sa === 'C' ? -sw / 2 : 0;
      Object.assign(b, {left: inset, top: inset, right: inset, bottom: inset});
      if (Array.isArray(n.sw)) { [b.borderTopWidth, b.borderRightWidth, b.borderBottomWidth, b.borderLeftWidth] = n.sw; } else b.borderWidth = n.sw;
      if (typeof s.borderRadius === 'number') b.borderRadius = s.borderRadius - inset;
      for (const k of ['borderTopLeftRadius', 'borderTopRightRadius', 'borderBottomRightRadius', 'borderBottomLeftRadius'] as const) if (typeof s[k] === 'number') b[k] = (s[k] as number) - inset;
      border = <View key="stroke" pointerEvents="none" style={b} />;
    }
  }
  if (n.mask && 'grad' in n.mask && Platform.OS === 'web') {
    // web preview: real alpha mask. Native: content is clipped without the fade (no built-in mask in RN core).
    const [x1, y1, x2, y2] = n.mask.grad; const deg = Math.round(Math.atan2(x2 - x1, -(y2 - y1)) * 180 / Math.PI);
    const css = `linear-gradient(${deg}deg, ${n.mask.stops.map(st => `rgba(0,0,0,${st.a}) ${Math.round(st.at * 100)}%`).join(', ')})`;
    Object.assign(s, {maskImage: css, WebkitMaskImage: css});
  }
  const shadow = shadowCss(n.fx);
  if (shadow) (s as ViewStyle & {boxShadow?: string}).boxShadow = shadow;
  const kids = Array.isArray(n.c) ? (n.c as SpecNode[]).map((c, i) => render(c, n, ctx, i)) : null;
  const press = n.act ? props.onPress?.[n.act] : undefined;
  if (press) return <Pressable key={key} accessibilityRole="button" onPress={press} style={s}>{image}{gradient}{kids}{border}</Pressable>;
  return <View key={key} style={s}>{image}{gradient}{kids}{border}</View>;
}

/** Render any Figma 「02 · Components」 component by its code name, e.g. `<XhComponent name="Button" variant={{类型: '主要'}} texts={{文案: '确定'}} />`. */
export function XhComponent({name, ...props}: XhComponentProps & {name: string}) {
  const spec = lib[name];
  if (!spec) throw new TypeError(`XhComponent: unknown component ${name}`);
  const dark = useSkin() === 'dark';
  for (const k of Object.keys(props.texts ?? {})) if (!(k in spec.text)) throw new TypeError(`${name}: unknown text property ${k}`);
  for (const k of Object.keys(props.flags ?? {})) if (!(k in spec.bool)) throw new TypeError(`${name}: unknown boolean property ${k}`);
  const vk = pickVariant(spec, props.variant, dark);
  const ctx = {props: {...props, flags: {...spec.bool, ...props.flags}}, uid: name} as Ctx;
  const tree = render(spec.tree[vk], null, ctx, 'root');
  const self = props.onPress?.self;
  if (self) return <Pressable accessibilityRole="button" accessibilityLabel={props.accessibilityLabel} onPress={self}>{tree}</Pressable>;
  return <>{tree}</>;
}
