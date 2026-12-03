/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, {createContext, useContext} from 'react';
import {Pressable as RNPressable, StyleSheet, Text as RNText, TextInput as RNTextInput, View as RNView, type PressableProps, type StyleProp, type TextInputProps, type TextProps, type ViewProps} from 'react-native';

/** App skin. Every component follows it; light is the default. */
export type Skin = 'light' | 'dark';

/**
 * Dark values of the shared theme tokens (Figma collection 「闲晃 / 主题色」, mode 深色).
 * Keys are the light design values the components are drawn with.
 * Aligned with the Figma dark pages (抽屉 4043:3302, 首页推荐 4174:1420 / 4258:1391) on 2026-11-11.
 */
export const skinPalette = Object.freeze({
  background: Object.freeze({'#FFFFFF': '#404040', '#FAF6F0': '#232323', '#FFE8DA': '#4B3329', '#E5E5E5': '#4A4A4A'} as Record<string, string>),
  border: Object.freeze({'#E5E5E5': '#555555', '#C0C0C0': '#555555', '#232323': '#E5E5E5'} as Record<string, string>),
  text: Object.freeze({'#232323': '#E5E5E5', '#656565': '#C0C0C0', '#909090': '#C0C0C0', '#C0C0C0': '#656565'} as Record<string, string>),
});

const SkinContext = createContext<Skin>('light');

export function SkinProvider({skin, children}: {skin: Skin; children: React.ReactNode}) {
  if (skin !== 'light' && skin !== 'dark') throw new TypeError('SkinProvider.skin must be light or dark');
  return <SkinContext.Provider value={skin}>{children}</SkinContext.Provider>;
}
export function useSkin(): Skin { return useContext(SkinContext); }

const pick = (table: Record<string, string>, value: unknown) => typeof value === 'string' ? table[value.toUpperCase()] ?? value : value;
const borderKeys = ['borderColor', 'borderTopColor', 'borderBottomColor', 'borderLeftColor', 'borderRightColor'] as const;

/** Maps a light style to the given skin. Brand, send, danger and photo overlays are unchanged. */
export function skinStyle<T>(style: StyleProp<T>, skin: Skin): StyleProp<T> {
  if (skin === 'light' || !style) return style;
  const flat = StyleSheet.flatten(style) as Record<string, unknown> | undefined;
  if (!flat) return style;
  const next: Record<string, unknown> = {...flat};
  if ('backgroundColor' in next) next.backgroundColor = pick(skinPalette.background, next.backgroundColor);
  for (const key of borderKeys) if (key in next) next[key] = pick(skinPalette.border, next[key]);
  if ('color' in next) next.color = pick(skinPalette.text, next.color);
  return next as StyleProp<T>;
}

export function View(props: ViewProps) { const skin = useSkin(); return <RNView {...props} style={skinStyle(props.style, skin)}/>; }
export function Text(props: TextProps) { const skin = useSkin(); return <RNText {...props} style={skinStyle(props.style, skin)}/>; }
export const TextInput = React.forwardRef<RNTextInput, TextInputProps>(function SkinTextInput(props, ref) {
  const skin = useSkin();
  return <RNTextInput {...props} ref={ref} style={skinStyle(props.style, skin)} placeholderTextColor={skin === 'dark' ? pick(skinPalette.text, props.placeholderTextColor) as string | undefined : props.placeholderTextColor}/>;
});
export type TextInput = RNTextInput;
export function Pressable(props: PressableProps) {
  const skin = useSkin();
  const style = typeof props.style === 'function' ? (state: Parameters<Extract<PressableProps['style'], Function>>[0]) => skinStyle((props.style as Function)(state), skin) : skinStyle(props.style, skin);
  return <RNPressable {...props} style={style as PressableProps['style']}/>;
}
