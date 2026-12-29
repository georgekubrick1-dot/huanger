import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { alpha, splitAlpha, useBiz } from '../theme';
import { NetImage } from './media';
import { XhIcon } from './icons';
import { XhTag } from './tags';
import type { RouteItem, SpotItem } from '../api/models';
import { SPOT_TYPE_LABEL } from '../api/models';
import * as copy from '../biz/copy';

/*
 * 业务卡片,照 Compose `BizCards.kt` / `TurnCards.kt`(老版小程序的 treasure-shop-card、home-route-card)。
 * 尺寸沿用 Compose(`XhShopCard`、`XhRouteCard`、`XhRouteDetail` 的那几档);Compose 里写死的场景色(白卡、#232323 字、
 * 米色路线卡底)一律换成 semantic,深色下跟着变。
 */

/** 双列卡尺寸(`scene.homeShop`,封面放大 1.3 倍,同 Compose)。 */
export const SHOP_CARD = {
  minHeight: 176,
  coverHeight: 76 * 1.3,
  radius: 7,
  gap: 10,
  inset: 6,
};

/** 竖向渐变(封面压暗、无封面的品牌渐变)。stops: [位置 0..1, 颜色]。 */
export function Gradient({
  stops,
  horizontal = false,
  diagonal = false,
  style,
}: {
  stops: Array<[number, string]>;
  horizontal?: boolean;
  /** 左上到右下(会员中心头图)。 */
  diagonal?: boolean;
  style?: StyleProp<ViewStyle>;
}) {
  const id = React.useId().replace(/[^a-zA-Z0-9]/g, '');
  return (
    <View pointerEvents="none" style={[StyleSheet.absoluteFill, style]}>
      <Svg width="100%" height="100%">
        <Defs>
          <LinearGradient
            id={id}
            x1="0"
            y1="0"
            x2={horizontal || diagonal ? '1' : '0'}
            y2={horizontal && !diagonal ? '0' : '1'}
          >
            {stops.map(([o, c]) => {
              const [color, opacity] = splitAlpha(c);
              return (
                <Stop
                  key={`${o}-${c}`}
                  offset={o}
                  stopColor={color}
                  stopOpacity={opacity}
                />
              );
            })}
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#${id})`} />
      </Svg>
    </View>
  );
}

/** 「¥88/人」:金额大一号、品牌色,同 Compose `Price`。 */
export function Price({
  amount,
  unit = '/人',
}: {
  amount: string;
  unit?: string;
}) {
  const b = useBiz();
  return (
    <View style={styles.price}>
      <Text style={[b.type.cardMeta, styles.yen, { color: b.c.text.accent }]}>
        ¥
      </Text>
      <Text style={[b.type.cardTitle, { color: b.c.text.accent }]}>
        {amount}
      </Text>
      <Text style={[b.type.cardMeta, styles.unit, { color: b.c.text.primary }]}>
        {unit}
      </Text>
    </View>
  );
}

/** 封面右上角的收藏心,同 Compose `FavoriteHeart`。 */
export function FavoriteHeart({
  on,
  onPress,
  testID = 'favorite-heart',
}: {
  on: boolean;
  onPress: () => void;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={on ? '取消收藏' : '收藏'}
      accessibilityState={{ selected: on }}
      onPress={onPress}
      style={styles.heartHit}
    >
      <View
        style={[
          styles.heart,
          { backgroundColor: alpha(b.c.surface.default, 0.8) },
        ]}
      >
        <XhIcon
          name="heart"
          size={14}
          color={on ? b.c.brand.primary : b.c.text.muted}
          fill={on ? b.c.brand.primary : undefined}
        />
      </View>
    </Pressable>
  );
}

function CardShell({
  onPress,
  label,
  children,
  style,
  testID,
}: {
  onPress?: () => void;
  label?: string;
  children: React.ReactNode;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const box = [
    styles.shell,
    {
      backgroundColor: b.c.surface.default,
      borderColor: b.c.border.subtle,
    },
    style,
  ];
  return onPress ? (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={label}
      onPress={onPress}
      android_ripple={{ color: alpha(b.c.text.primary, 0.08) }}
      style={box}
    >
      {children}
    </Pressable>
  ) : (
    <View testID={testID} style={box}>
      {children}
    </View>
  );
}

/** 景区 / 酒店的双列卡,同 Compose `SpotCard`。 */
export function SpotCard({
  spot,
  onPress,
  style,
  testID = 'spot-card',
}: {
  spot: SpotItem;
  onPress: () => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const line = copy.spotLine(spot);
  const r = copy.rating(spot.rating);
  return (
    <CardShell
      onPress={onPress}
      label={spot.name}
      style={style}
      testID={testID}
    >
      <NetImage
        url={spot.coverUrl}
        style={{ height: SHOP_CARD.coverHeight }}
        fallback="暂无图片"
        accessibilityLabel={spot.name}
      />
      <View style={[styles.body, { padding: SHOP_CARD.inset + 2 }]}>
        <Text numberOfLines={1} style={b.type.cardTitle}>
          {spot.name}
        </Text>
        <View style={styles.tags}>
          <XhTag label={SPOT_TYPE_LABEL[spot.type]} />
          {spot.isFree ? <XhTag label="免费" /> : null}
        </View>
        {line ? (
          <Text numberOfLines={1} style={b.type.cardMeta}>
            {line}
          </Text>
        ) : null}
        {r ? (
          <Text
            style={[b.type.cardMeta, { color: b.c.text.primary }]}
          >{`${r} 分`}</Text>
        ) : null}
      </View>
    </CardShell>
  );
}

function Fact({
  label,
  value,
  testID,
}: {
  label: string;
  value: string;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <View testID={testID}>
      <Text numberOfLines={1} style={b.type.cardMeta}>
        {label}
      </Text>
      <Text
        numberOfLines={1}
        style={[b.type.caption, styles.semibold, { color: b.c.text.primary }]}
      >
        {value}
      </Text>
    </View>
  );
}

/**
 * 路线卡:左边 62% 封面(下半截压暗写城市和标题),右边信息板(招募状态、日期、名额),同 Compose `RouteCard`。
 * 草稿([draft])没定日期写「未定日期」,名额换成地点数。
 */
export function RouteCard({
  route,
  onPress,
  badge,
  draft = false,
  onPublish,
  style,
  testID = 'route-card',
}: {
  route: RouteItem;
  onPress: () => void;
  badge?: string | null;
  draft?: boolean;
  /** 草稿卡上的「发布到闲晃找搭子」(只发到闲晃自己的今日路线);不给就不显示。 */
  onPublish?: () => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  // 拼单已成团/未成团时角标直接写它,比「已满员」更有用
  const split = copy.splitStatus(route.splitStatus);
  const status =
    badge ??
    (split && route.splitStatus !== 'COLLECTING' ? split : null) ??
    copy.recruitment(route.recruitmentStatus);
  const date = route.date ?? (draft ? copy.NO_DATE : null);
  const shade = c.surface.chrome;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`查看路线${route.title}`}
      onPress={onPress}
      style={[
        styles.route,
        {
          backgroundColor: c.background.page,
          borderColor: c.border.subtle,
          borderRadius: b.theme.radius.md,
        },
        style,
      ]}
    >
      <View style={styles.routeMedia}>
        <NetImage url={route.coverUrl} style={StyleSheet.absoluteFill} />
        <Gradient
          stops={[
            [0, alpha(shade, 0)],
            [0.42, alpha(shade, 0.18)],
            [1, alpha(shade, 0.78)],
          ]}
        />
        <View style={styles.routeCaption}>
          {route.cityName ? (
            <Text style={[b.type.cardMeta, { color: c.text.inverse }]}>
              {route.cityName}
            </Text>
          ) : null}
          <Text
            numberOfLines={2}
            style={[b.type.body, styles.routeTitle, { color: c.text.inverse }]}
          >
            {route.title}
          </Text>
        </View>
      </View>
      <View style={[styles.routePanel, { backgroundColor: c.surface.default }]}>
        {status ? (
          <View
            style={[
              styles.statusPill,
              { backgroundColor: c.background.accentSoft },
            ]}
          >
            <Text
              style={[
                b.type.cardMeta,
                styles.semibold,
                { color: c.text.accent },
              ]}
            >
              {status}
            </Text>
          </View>
        ) : null}
        <View style={styles.grow} />
        {date ? <Fact label="日期" value={date} /> : null}
        <View style={[styles.hair, { backgroundColor: c.border.subtle }]} />
        {draft ? (
          <Fact label="地点" value={`${route.nodes.length} 个`} />
        ) : (
          // 拼单路线:「拼单 ¥99/人」写进标签行,名额照旧(卡片高度固定,另起一行会被截掉)
          <Fact
            label={copy.splitPrice(route) ?? '名额'}
            value={copy.seats(route)}
            testID={copy.splitPrice(route) ? `${testID}-split` : undefined}
          />
        )}
        {onPublish ? (
          <Pressable
            testID={`${testID}-publish`}
            accessibilityRole="button"
            accessibilityLabel={copy.PUBLISH_TO_XIANHUANG}
            onPress={onPublish}
            hitSlop={6}
            style={[
              styles.statusPill,
              {
                backgroundColor: c.background.accentSoft,
                marginTop: b.theme.spacing.xs,
              },
            ]}
          >
            <Text
              numberOfLines={1}
              style={[
                b.type.cardMeta,
                styles.semibold,
                { color: c.text.accent },
              ]}
            >
              {copy.PUBLISH_TO_XIANHUANG}
            </Text>
          </Pressable>
        ) : null}
      </View>
    </Pressable>
  );
}

/** 对话里工具结果的一张卡(双列里的一格):封面、类型徽标、标题、一行副信息,同 Compose `ResultCard`。 */
export function ResultCard({
  title,
  subtitle,
  imageUrl,
  badge,
  onPress,
  style,
  testID = 'result-card',
}: {
  title: string;
  subtitle?: string | null;
  imageUrl?: string | null;
  badge?: string | null;
  /** 不跳转的(地点、天气)不给。 */
  onPress?: () => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <CardShell
      onPress={onPress}
      label={`查看${title}`}
      style={style}
      testID={testID}
    >
      {imageUrl ? (
        <View style={styles.resultCover}>
          <NetImage
            url={imageUrl}
            style={StyleSheet.absoluteFill}
            accessibilityLabel={title}
          />
          {badge ? (
            <View style={styles.badgeSlot}>
              <XhTag label={badge} />
            </View>
          ) : null}
        </View>
      ) : null}
      <View style={[styles.body, styles.resultBody]}>
        {!imageUrl && badge ? <XhTag label={badge} /> : null}
        <Text numberOfLines={2} style={b.type.cardTitle}>
          {title}
        </Text>
        {subtitle?.trim() ? (
          <Text numberOfLines={2} style={b.type.cardMeta}>
            {subtitle}
          </Text>
        ) : null}
      </View>
    </CardShell>
  );
}

/**
 * 「查看路线详情」大卡:左边封面(没有图是品牌渐变),右边标题和状态徽标、城市日期地点数,下面「查看路线详情 ›」,
 * 同 Compose `RouteResultCard`(对话里的路线卡,路线管理、行程里也可用)。
 */
export function RouteResultCard({
  title,
  imageUrl,
  cityName,
  date,
  stopCount,
  status,
  recruitmentStatus,
  onPress,
  style,
  testID = 'route-result-card',
}: {
  title: string;
  imageUrl?: string | null;
  cityName?: string | null;
  date?: string | null;
  stopCount?: number | null;
  status?: string | null;
  recruitmentStatus?: string | null;
  onPress?: () => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  const label = copy.routeStatus(status, recruitmentStatus);
  return (
    <CardShell
      onPress={onPress}
      label="查看路线详情"
      style={[styles.routeResult, { borderRadius: b.theme.radius.md }, style]}
      testID={testID}
    >
      <View style={styles.routeResultTop}>
        <View style={styles.routeResultCover}>
          {imageUrl ? (
            <NetImage
              url={imageUrl}
              style={StyleSheet.absoluteFill}
              accessibilityLabel={title}
            />
          ) : (
            <View style={[StyleSheet.absoluteFill, styles.coverFallback]}>
              <Gradient
                horizontal
                stops={[
                  [0, c.brand.primarySoft],
                  [0.5, c.brand.primary],
                  [1, c.brand.strong],
                ]}
              />
              <XhIcon
                name="route"
                size={26}
                color={alpha(c.text.inverse, 0.8)}
              />
            </View>
          )}
        </View>
        <View style={[styles.grow, styles.gap4]}>
          <View style={styles.titleRow}>
            <Text
              numberOfLines={2}
              style={[b.type.body, styles.bold, styles.grow]}
            >
              {title}
            </Text>
            {label ? (
              <XhTag
                label={label}
                tone={label === copy.DRAFT ? 'accent' : 'neutral'}
                large
              />
            ) : null}
          </View>
          <Text numberOfLines={1} style={[b.type.caption, styles.small]}>
            {copy.routeCardLine(cityName, date, stopCount)}
          </Text>
        </View>
      </View>
      <View style={[styles.hair, { backgroundColor: c.border.subtle }]} />
      <View style={styles.more}>
        <Text
          style={[
            b.type.caption,
            styles.grow,
            styles.semibold,
            { color: c.brand.onSoft },
          ]}
        >
          查看路线详情
        </Text>
        <XhIcon name="chevron" size={12} color={c.brand.onSoft} />
      </View>
    </CardShell>
  );
}

const styles = StyleSheet.create({
  shell: {
    borderRadius: SHOP_CARD.radius,
    borderWidth: 0.6,
    overflow: 'hidden',
  },
  body: {
    paddingHorizontal: SHOP_CARD.inset,
    paddingTop: 6,
    paddingBottom: 7,
    gap: 5,
  },
  resultBody: {
    paddingHorizontal: SHOP_CARD.inset + 2,
    paddingVertical: 7,
    gap: 3,
  },
  tags: { flexDirection: 'row', gap: 4, flexWrap: 'wrap' },
  priceRow: { flexDirection: 'row', alignItems: 'flex-end', gap: 6 },
  price: { flexDirection: 'row', alignItems: 'flex-end' },
  yen: { fontSize: 9, fontWeight: '700' },
  unit: { fontSize: 9, fontWeight: '500' },
  heartSlot: { position: 'absolute', top: 0, right: 0 },
  heartHit: { width: 44, height: 44, alignItems: 'flex-end' },
  heart: {
    marginTop: 6,
    marginRight: 6,
    width: 24,
    height: 24,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  badgeSlot: { position: 'absolute', top: 6, left: 6 },
  route: {
    flexDirection: 'row',
    height: 163 * 0.8,
    borderWidth: 1,
    overflow: 'hidden',
  },
  routeMedia: { flex: 62 },
  routeCaption: {
    position: 'absolute',
    left: 11,
    right: 14,
    bottom: 12,
    gap: 3,
  },
  routeTitle: { fontWeight: '700', lineHeight: 18 },
  routePanel: {
    flex: 38,
    paddingHorizontal: 10,
    paddingVertical: 9,
    gap: 6,
  },
  statusPill: {
    alignSelf: 'flex-start',
    borderRadius: 12,
    paddingHorizontal: 8,
    paddingVertical: 3,
  },
  grow: { flex: 1 },
  hair: { height: StyleSheet.hairlineWidth, alignSelf: 'stretch' },
  routeResult: { padding: 10, gap: 8 },
  routeResultTop: { flexDirection: 'row', gap: 10 },
  routeResultCover: {
    width: 96,
    height: 72,
    borderRadius: 8,
    overflow: 'hidden',
  },
  coverFallback: { alignItems: 'center', justifyContent: 'center' },
  gap4: { gap: 4 },
  titleRow: { flexDirection: 'row', alignItems: 'flex-start', gap: 6 },
  bold: { fontWeight: '700', fontSize: 15, lineHeight: 22 },
  small: { fontSize: 11, lineHeight: 17 },
  more: { flexDirection: 'row', alignItems: 'center' },
  semibold: { fontWeight: '600' },
  resultCover: { height: 76 },
});
