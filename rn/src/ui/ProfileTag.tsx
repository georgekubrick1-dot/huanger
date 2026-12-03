import React, { useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import Svg, { G, Path } from 'react-native-svg';
import { useBiz } from '../theme';
import { DECORATIVE_FONT } from '../fonts';
import { TAG_ICON_PATHS } from './tagIcons';
import type { TagIconName, TagIconPath } from './tagIcons';
import { TAG_ART } from './tagArt';
import type { TagArtPath } from './tagArt';

/*
 * 个性标签:手绘胶囊,照设计稿「组件/基础/Tag.svg」(纸底 / 16% 淡色 / 描边 / 复描四层),
 * 深色配色照「标签真实用途与按钮材质 · 深色」。框随文字自适应:先量出标签实际宽高,再把原稿轮廓
 * 整体拉伸到这个宽高(同设计库 tag-* 素材的 preserveAspectRatio="none"),框始终正好包住图标和字。
 * 字用霞鹜文楷(与等级徽章同一套装饰字体)。
 * 图标照 Figma「组件/基础/标签 Tag」(199-313)的「全部个性标签」:设计稿给了插画的标签画彩色小插画
 * (深色换稿里的白线版),没给插画的(热干面、人文…)只有文字,不再用线条图标兜底。
 */

/** 原稿轮廓(设计稿「组件/基础/Tag.svg」,viewBox 0 0 47 18.3273) */
const VB_W = 47;
const VB_H = 18.3273;
const OUTLINE =
  'M10.2545 0.839973C18.8 0.381791 31.49 1.45088 36.7455 0.763609C44.4364 0.305428 46.1455 4.19997 46.1455 8.78179C46.3164 13.8982 43.5818 17.1818 36.7455 17.4109C28.2 17.7163 14.57 17.4109 9.4 17.5636C3.33272 17.64 0.769087 13.8218 0.854542 9.16361C0.939996 4.12361 3.67454 0.9927 10.2545 0.839973Z';
/** 同一稿内侧那几笔复描 */
const OUTLINE_SECOND =
  'M11.1091 1.90878C18.8 1.37423 31.02 2.06151 36.7455 1.67969M44.18 5.34514C47.1709 12.2179 41.8727 16.7997 35.8909 16.4942M9.4 16.4179C4.01637 16.647 1.96546 12.2942 2.30728 7.94151';
/**
 * 把原稿路径(只含绝对坐标 M/C 与 Z)整体拉到 w×h:x 按 w/VB_W、y 按 h/VB_H 各自线性缩放。
 * 与设计库 tag-paper / tag-tint / tag-outline / tag-outline-second(preserveAspectRatio="none")
 * 以及设计稿「标签真实用途与按钮材质」里各宽度标签框的画法一致:圆头随宽度一起拉,不做九宫格。
 */
export function stretchTagPath(d: string, w: number, h: number): string {
  const kx = w / VB_W;
  const ky = h / VB_H;
  let i = 0;
  return d.replace(/-?\d*\.?\d+(?:e-?\d+)?/gi, m => {
    const v = parseFloat(m);
    const out = i % 2 === 0 ? v * kx : v * ky;
    i += 1;
    return out.toFixed(2);
  });
}

/**
 * 我们目录里的叫法和设计稿「全部个性标签」不完全一样,意思相同的借用设计稿那枚插画。
 * 性别标签主页上写「女生 / 男生」,稿里男用「男」那枚。
 */
const ART_ALIAS: Record<string, string> = {
  男生: '男',
  偶尔发呆: '偶尔发疯',
  轻微社恐: '社恐人士',
  旅行特种兵: '特种兵',
  雪场常客: '雪场畅行',
  咖啡控: '咖啡仙人',
};

/** 这个标签在设计稿里的插画;没有就返回 undefined(只画字) */
export function tagArt(label: string): readonly TagArtPath[] | undefined {
  return TAG_ART[label] ?? TAG_ART[ART_ALIAS[label] ?? ''];
}

export function ProfileTag({
  label,
  testID,
}: {
  label: string;
  /** 旧调用方传的性别图标;插画按 label 取,这里不再使用 */
  icon?: TagIconName;
  testID?: string;
}) {
  const b = useBiz();
  const dark = b.isDark;
  const art = tagArt(label);
  const [size, setSize] = useState<{ w: number; h: number } | null>(null);
  const look = dark ? DARK : LIGHT;
  return (
    <View
      testID={testID}
      accessible
      accessibilityLabel={label}
      style={s.tag}
      onLayout={e => {
        const { width, height } = e.nativeEvent.layout;
        if (!size || size.w !== width || size.h !== height) {
          setSize({ w: width, h: height });
        }
      }}
    >
      {size && size.w > 0 && size.h > 0 ? (
        <View
          testID="profile-tag-frame"
          pointerEvents="none"
          style={StyleSheet.absoluteFill}
        >
          <Svg width={size.w} height={size.h}>
            <Path
              d={stretchTagPath(OUTLINE, size.w, size.h)}
              fill={look.paper}
            />
            <Path
              d={stretchTagPath(OUTLINE, size.w, size.h)}
              fill={look.tint}
              opacity={look.tintOpacity}
            />
            <G opacity={look.lineOpacity}>
              <Path
                d={stretchTagPath(OUTLINE, size.w, size.h)}
                stroke={look.line}
                strokeWidth={1.05}
                strokeLinecap="round"
                strokeLinejoin="round"
                fill="none"
              />
            </G>
            <Path
              d={stretchTagPath(OUTLINE_SECOND, size.w, size.h)}
              stroke={look.line}
              strokeWidth={0.6}
              strokeLinecap="round"
              opacity={0.15}
              fill="none"
            />
          </Svg>
        </View>
      ) : null}
      {art ? <TagArt paths={art} dark={dark} /> : null}
      <Text
        numberOfLines={1}
        allowFontScaling={false}
        style={[s.label, { color: look.ink }]}
      >
        {label}
      </Text>
    </View>
  );
}

/** 照 Figma「组件/基础/标签 Tag」:浅色奶白纸底叠 16% 淡橙、品牌橙描边 42%、#656565 字;深色 #232323 底叠 16% 暖棕、描边同为 42%、#C0C0C0 字 */
const LIGHT = {
  paper: '#FAF6F0',
  tint: '#FFE8DA',
  tintOpacity: 0.16,
  line: '#FD6715',
  lineOpacity: 0.42,
  ink: '#656565',
};
const DARK = {
  paper: '#232323',
  tint: '#4B3329',
  tintOpacity: 0.16,
  line: '#FD6715',
  lineOpacity: 0.42,
  ink: '#C0C0C0',
};

/** 设计稿小插画,12×12;深色时换成稿里深色那组的线色 / 不透明度 */
function TagArt({
  paths,
  dark,
}: {
  paths: readonly TagArtPath[];
  dark: boolean;
}) {
  return (
    <Svg
      testID="profile-tag-art"
      width={12}
      height={12}
      viewBox="0 0 12 12"
      fill="none"
    >
      {paths.map((p, i) => {
        const fill = (dark ? p.df : undefined) ?? p.f;
        const stroke = (dark ? p.ds : undefined) ?? p.s;
        const opacity = (dark ? p.do : undefined) ?? p.o ?? 1;
        return (
          <Path
            key={i}
            d={p.d}
            fill={fill ?? 'none'}
            fillOpacity={p.fo}
            stroke={stroke}
            strokeWidth={stroke ? p.w ?? 1 : undefined}
            strokeLinecap={p.cap}
            strokeLinejoin={p.join}
            opacity={opacity}
          />
        );
      })}
    </Svg>
  );
}

export function TagGlyph({
  name,
  color,
  size,
  weight = 1,
}: {
  name: TagIconName;
  color: string;
  size: number;
  /** 线宽倍数;Tag.svg 里 12 号图标线宽 0.85 */
  weight?: number;
}) {
  return (
    <Svg width={size} height={size} viewBox="0 0 24 24" fill="none">
      {(TAG_ICON_PATHS[name] as readonly TagIconPath[]).map((p, i) =>
        p.fill ? (
          <Path key={i} d={p.d} fill={color} />
        ) : (
          <Path
            key={i}
            d={p.d}
            stroke={color}
            strokeWidth={(p.w ?? 2) * weight}
            strokeLinecap={p.cap ?? 'butt'}
            fill="none"
          />
        ),
      )}
    </Svg>
  );
}

const s = StyleSheet.create({
  // 照 Tag.svg:高 18.33、左右 6、图标 12、图标与字 3(字形自带约 1 的左边距,视觉上 4)
  tag: {
    minHeight: 18.33,
    paddingTop: 1.7,
    paddingBottom: 2.6,
    paddingHorizontal: 6,
    maxWidth: '100%',
    flexDirection: 'row',
    alignItems: 'center',
    gap: 3,
  },
  label: {
    flexShrink: 1,
    fontSize: 10,
    lineHeight: 14,
    fontFamily: DECORATIVE_FONT,
    fontWeight: '700',
    includeFontPadding: false,
  },
});
