/**
 * 线上小程序首页(`subpackages/ai/xh-next-home/*` 与 `components/home-route-card`、
 * `treasure-shop-card`)的卡片与分区标题,照小程序实际 wxml/wxss 复刻成 RN(组件库 design-library-rn 62e302a 的
 * RouteCard / ShopCard / BuddyProfileCard 是同一份 Figma,但线上的 xh-next-home 是业务仓库里的定制版,
 * 以线上版为准)。没有直接引用组件库:它的卡片只收 https 永久地址、强校验 props,不接受 huanger 的签名图片地址
 * 和深色主题。尺寸 rpx÷2=dp;颜色取 `useMini()`,浅色是小程序原值,深色按语义映射。
 */
import React, { useMemo, useState } from 'react';
import {
  Image,
  Pressable,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import Svg, {
  Defs,
  FeGaussianBlur,
  Filter,
  G,
  Image as SvgImage,
  LinearGradient,
  Mask,
  Rect,
  Stop,
  SvgXml,
} from 'react-native-svg';
import { NetImage, Avatar, useCoverChain } from './media';
import { XhIcon } from './icons';
import { useMini } from './miniapp';
import { XhThemeProvider } from '../theme';

const PAPER = require('../../assets/miniapp/home_route_paper.webp');
const BUDDY = require('../../assets/miniapp/home_buddy.png');

/* 小程序 cloud-assets/home 的矢量小图,原样(只把固定黑色换成令牌色由调用方传入)。 */
const STAR = (c: string) =>
  `<svg width="11" height="12" viewBox="0 0 11 12" fill="none"><path d="M6.16365 2.72393L3.57274 0.550018V4.02828M6.16365 2.72393L10.05 1.85437L7.4591 5.33263M6.16365 2.72393L3.57274 4.02828M6.16365 2.72393L7.4591 5.33263M7.4591 5.33263L9.18637 7.94132L5.30001 7.07176M7.4591 5.33263L5.30001 7.07176M5.30001 7.07176L3.14092 10.55V6.63697M5.30001 7.07176L3.14092 6.63697M3.14092 6.63697L0.550011 5.76741L3.57274 4.02828M3.14092 6.63697L3.57274 4.02828" stroke="${c}" stroke-width="1.1" stroke-linecap="round" stroke-linejoin="round"/></svg>`;
const SHOP_ICON = (c: string) =>
  `<svg width="20.24" height="20.24" viewBox="0 0 20.24 20.24" fill="none"><path d="M2.64 7.04L4.4 2.2C4.98667 1.32 5.86667 0.88 7.04 0.88L15.84 1.32L18.48 7.04L17.6 9.68H16.72L17.16 18.48H2.64L3.08 9.68L1.32 8.8L2.64 7.04Z" fill="white" stroke="${c}" stroke-width="1.144" stroke-linejoin="round"/><path d="M3.52001 3.52004L15.84 3.34404L17.6 7.74404C17.6 10.384 14.08 10.384 14.08 8.00804C13.2 10.824 10.12 10.736 9.94401 7.74404C9.06401 10.384 6.07201 10.56 5.98401 7.74404C4.22401 10.12 1.58401 9.50404 2.11201 7.39204L3.52001 3.52004Z" fill="#FD6715" stroke="${c}" stroke-width="1.012" stroke-linejoin="round"/><path d="M5.28 18.48L5.456 13.024L9.152 13.112L8.8 18.48M12.32 12.32H14.96V15.84H12.32V12.32Z" fill="white" stroke="${c}" stroke-width="0.968" stroke-linejoin="round"/><path d="M12.584 12.584L14.696 12.76L14.608 15.4L12.672 15.312L12.584 12.584Z" fill="#FD6715"/></svg>`;
const UNDERLINE = `<svg width="75.25" height="5.05" viewBox="0 0 75.2501 5.05006" fill="none"><path d="M0.625078 3.00004C14.0796 1.10004 27.5342 2.52504 39.3069 1.57504C52.2008 0.150039 63.9736 1.57504 74.6251 0.625039M6.79175 4.42504C23.0493 3.47504 40.4281 4.90004 67.3372 3.00004" stroke="#FD6715" stroke-width="1.25" stroke-linecap="round"/></svg>`;
const ROUTE_PIN = `<svg width="14" height="20" viewBox="0 0 14 20" fill="none"><path d="M6.75 16.0502C8.58319 16.0502 10.226 16.2711 11.3955 16.6176C11.9827 16.7916 12.4252 16.9898 12.7109 17.1898C13.0093 17.3989 13.0498 17.5446 13.0498 17.6C13.0498 17.6554 13.0093 17.8011 12.7109 18.0102C12.4252 18.2102 11.9827 18.4084 11.3955 18.5824C10.226 18.9289 8.58319 19.1498 6.75 19.1498C4.91681 19.1498 3.274 18.9289 2.10449 18.5824C1.51731 18.4084 1.07476 18.2102 0.789062 18.0102C0.490652 17.8011 0.450195 17.6554 0.450195 17.6C0.450195 17.5446 0.490652 17.3989 0.789062 17.1898C1.07476 16.9898 1.51731 16.7916 2.10449 16.6176C3.274 16.2711 4.91681 16.0502 6.75 16.0502Z" stroke="#FFF6E9" stroke-width="0.9"/><path d="M6.75 0.6C3.25 0.6 0.75 3.1 0.75 6.6C0.75 10.6 6.75 17.6 6.75 17.6C6.75 17.6 12.75 10.6 12.75 6.6C12.75 3.1 10.25 0.6 6.75 0.6Z" fill="#ED7B32" stroke="white" stroke-width="1.2" stroke-linecap="round" stroke-linejoin="round"/><circle cx="6.75" cy="6.65" r="1.75" fill="#151B1C" stroke="white" stroke-width="1.2"/></svg>`;
const GROUP = `<svg width="11" height="12" viewBox="0 0 11 12" fill="none"><path d="M5.11869 0.534254C8.30248 -0.373307 9.71749 4.61828 7.59497 6.4334C9.36374 6.88718 10.425 8.7023 10.425 11.425H4.41118V6.88718C2.99617 5.52584 2.99617 1.8956 5.11869 0.534254Z" fill="#FF813E" fill-opacity="0.28" stroke="#353734" stroke-width="0.85" stroke-linecap="round" stroke-linejoin="round"/><path d="M3.98056 0.424988C5.98056 0.424988 7.09167 1.85977 7.09167 3.77281C7.09167 5.68586 5.75834 6.64238 3.98056 6.64238C2.20278 6.64238 0.869447 5.68586 0.869447 3.77281C0.869447 1.85977 2.20278 0.424988 3.98056 0.424988ZM3.98056 7.12064C6.20278 7.12064 8.425 9.03368 8.425 11.425H0.425003C0.425003 9.03368 1.75834 7.12064 3.98056 7.12064Z" fill="#FF813E" stroke="#353734" stroke-width="0.85" stroke-linecap="round" stroke-linejoin="round"/></svg>`;

export type SectionKind = 'Route' | 'Shop' | 'Buddy';

/**
 * 分区标题(xh-section-header):左边小图标 + 16/22 粗体标题 + 手绘橙色下划线,右边「查看更多 ›」10 号灰字(44 点击区)。
 */
export function MiniSectionHeader({
  kind,
  title,
  onMore,
  moreLabel = '查看更多',
  testID,
}: {
  kind: SectionKind;
  title: string;
  onMore?: () => void;
  moreLabel?: string;
  testID?: string;
}) {
  const m = useMini();
  const shop = kind !== 'Route';
  return (
    <View
      testID={testID}
      style={[styles.header, shop ? styles.headerShop : styles.headerRoute]}
    >
      <View style={[styles.titleRow, shop ? styles.gapShop : styles.gapRoute]}>
        {kind === 'Route' ? (
          <SvgXml xml={STAR(m.home.ink)} width={9.5} height={10} />
        ) : kind === 'Shop' ? (
          <SvgXml xml={SHOP_ICON(m.home.ink)} width={20.24} height={20.24} />
        ) : (
          <Image fadeDuration={0} source={BUDDY} style={styles.buddyIcon} />
        )}
        <Text
          accessibilityRole="header"
          style={[styles.headerTitle, { color: m.home.ink }]}
        >
          {title}
        </Text>
        <View
          pointerEvents="none"
          style={[
            styles.underline,
            shop ? styles.underShop : styles.underRoute,
          ]}
        >
          <SvgXml
            xml={UNDERLINE}
            width="100%"
            height="100%"
            preserveAspectRatio="none"
          />
        </View>
      </View>
      {onMore ? (
        <Pressable
          testID={testID ? `${testID}-more` : undefined}
          accessibilityRole="button"
          accessibilityLabel={`${title}${moreLabel}`}
          onPress={onMore}
          style={({ pressed }) => [styles.more, pressed && styles.pressed]}
        >
          <Text style={[styles.moreText, { color: m.home.neutral600 }]}>
            {`${moreLabel} ›`}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}

/** 卡片右上角的收藏心。 */
export type MiniFavorite = { on: boolean; busy: boolean; onPress: () => void };

/**
 * 设计库 FavoriteButton 的深色替身:44 见方的点击区,中间 24 的心;`light` 画在照片上(白描边、半透明黑底),
 * 否则画在卡面上(卡底色圆片)。收藏了是品牌色实心。
 */
function CardHeart({
  favorite: f,
  light,
  name = '',
  testID,
  style,
  surface,
}: {
  favorite: MiniFavorite;
  light: boolean;
  /** 路线卡浅色：小程序 home-history-v25-favorite-surface 图标(#E5E5E5 圆底 + 品牌色心)。 */
  surface?: { bg: string; ink: string };
  /** 覆盖默认位置(右上角 0/0)。 */
  style?: StyleProp<ViewStyle>;
  /** 读屏说「收藏 + 名字」(同设计库 FavoriteButton)。 */
  name?: string;
  testID?: string;
}) {
  const m = useMini();
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`${f.on ? '取消收藏' : '收藏'}${name}`}
      accessibilityState={{ selected: f.on, busy: f.busy }}
      disabled={f.busy}
      onPress={f.onPress}
      style={[styles.heartTouch, style, f.busy && styles.pressed]}
    >
      <View
        style={[
          styles.heartDot,
          {
            backgroundColor: surface
              ? surface.bg
              : light
              ? m.color.scrim
              : m.home.card,
          },
        ]}
      >
        <XhIcon
          name="heart"
          size={14}
          color={
            f.on
              ? m.color.brand
              : surface
              ? surface.ink
              : light
              ? m.color.inverse
              : m.home.ink
          }
          fill={f.on ? m.color.brand : undefined}
        />
      </View>
    </Pressable>
  );
}

export type MiniRoute = {
  id: string;
  title: string;
  coverUrl: string | null;
  /** 路线封面为空或加载失败时的兜底:第一个有图的地点(rules.coverOf);没有为 null。 */
  placeCoverUrl?: string | null;
  city: string;
  tags: string[];
  groupLabel: string;
  memberCount: number;
  /** 人数上限;0 = 不限(只写已报人数)。 */
  groupSize: number;
  /** 画几个同行头像(小程序 min(已报, 3),没有头像时画默认头像)。 */
  memberSlots: number;
  /** 发起人之外已加入成员的头像(按加入先后);第一个位置画发起人,不够的画默认头像。 */
  memberAvatarUrls?: string[];
  vacancy: boolean;
  departureDate: string;
  departureTime: string;
  distanceLabel: string;
  durationLabel: string;
  authorName: string;
  authorAvatarUrl: string | null;
  priceLabel: string | null;
};

/**
 * 深色路线卡(11/16 设计稿「RouteCard.svg」，发现-今日路线·深色):纸张是实心深灰 #333230 撕纸,
 * 字白色,分隔线 #E5E5E5 0.5,「?」「+」与收藏心是米白 #FAF6F0 圆底,成团胶囊白底。纸张不透明，不再垫模糊封面。
 */
const DARK_ROUTE = {
  cardBg: '#404040',
  ink: '#FFFFFF',
  muted: '#E5E5E5',
  line: '#E5E5E5',
  chip: '#FAF6F0',
  chipInk: '#232323',
  badge: '#FFFFFF',
  badgeInk: '#232323',
} as const;
const PAPER_DARK = require('../../assets/miniapp/home_route_paper_dark.webp');

/**
 * 路线卡(xh-route-card,首页版):163 高,左边整张封面 + 底部压暗 + 城市 / 标签 / 标题,右边一张手撕纸(半透明)
 * 上写成团状态、同行头像与人数、出发时间与路线长度、发起人与价格。
 * 默认照小程序浅色原稿画(小程序 darkmode:false);`tone="dark"` 照 11/16 深色稿画(发现页深色)。
 */
export function MiniRouteCard(props: MiniRouteCardProps) {
  if (props.tone === 'dark') {
    return <MiniRouteCardBody {...props} />;
  }
  return (
    <XhThemeProvider scheme="light">
      <MiniRouteCardBody {...props} />
    </XhThemeProvider>
  );
}

type MiniRouteCardProps = {
  route: MiniRoute;
  onPress: () => void;
  style?: StyleProp<ViewStyle>;
  /** 右上角收藏心(同设计库 RouteCard 的位置);不给不画。 */
  favorite?: MiniFavorite;
  /** 深色稿；不给照浅色画。 */
  tone?: 'light' | 'dark';
  /** 封面(自动重试后)仍加载失败:调用方去重取短时签名(调用方负责防抖、同一条只刷一次)。 */
  onCoverError?: (routeId: string) => void;
};

function MiniRouteCardBody({
  route: r,
  onPress,
  style,
  favorite,
  tone,
  onCoverError,
}: MiniRouteCardProps) {
  const base = useMini();
  // 路线封面 → 地点图,失败的换下一个;都不行留「暂无路线图片」占位
  const cover = useCoverChain([r.coverUrl, r.placeCoverUrl], () =>
    onCoverError?.(r.id),
  );
  const coverUrl = cover.url;
  const dark = tone === 'dark';
  // 深色稿只换卡片自己的颜色；品牌橙等仍取页面令牌。
  const m = useMemo(
    () =>
      dark
        ? {
            ...base,
            home: {
              ...base.home,
              ink: DARK_ROUTE.ink,
              neutral600: DARK_ROUTE.muted,
              neutral100: DARK_ROUTE.chip,
              card: DARK_ROUTE.badge,
              routeCardBg: DARK_ROUTE.cardBg,
              routeCardBorder: DARK_ROUTE.cardBg,
              ledgerLine: DARK_ROUTE.line,
            },
          }
        : base,
    [base, dark],
  );
  const ink = m.home.ink;
  const { width: screenWidth } = useWindowDimensions();
  const scale = screenWidth / 375;
  const styles = useMemo(
    () => ({ ...routeBaseStyles, ...scaledRouteStyles(scale) }),
    [scale],
  );
  const [cardWidth, setCardWidth] = useState(0);
  const card = (
    <Pressable
      onLayout={event =>
        setCardWidth(event.nativeEvent.layout.width - 2 * scale)
      }
      testID={`mini-route-${r.id}`}
      accessibilityRole="button"
      accessibilityLabel={`查看路线${r.title}`}
      accessibilityHint={`${r.city}，${r.groupLabel}`}
      onPress={onPress}
      style={({ pressed }) => [
        styles.route,
        {
          backgroundColor: m.home.routeCardBg,
          borderColor: m.home.routeCardBorder,
        },
        pressed && styles.pressedCard,
        favorite ? styles.fillWidth : style,
      ]}
    >
      <View style={[StyleSheet.absoluteFill, styles.routeClip]}>
        <NetImage
          url={coverUrl}
          style={StyleSheet.absoluteFill}
          testID={`mini-route-${r.id}-cover`}
          onLoadError={cover.onError}
        />
        {coverUrl ? null : (
          // 占位字只在手撕纸左边的可见区里居中(纸宽 170、right:-1 盖住右侧 169)
          <View
            pointerEvents="none"
            testID={`mini-route-${r.id}-nocover`}
            style={styles.coverHole}
          >
            <Text style={[styles.body10, { color: m.home.neutral600 }]}>
              暂无路线图片
            </Text>
          </View>
        )}
        <View pointerEvents="none" style={styles.scrim}>
          <Svg width="100%" height="100%">
            <Defs>
              <LinearGradient id={`rs${r.id}`} x1="0" y1="0" x2="0" y2="1">
                <Stop offset="0" stopColor="#000" stopOpacity={0} />
                <Stop offset="1" stopColor="#000" stopOpacity={0.65} />
              </LinearGradient>
            </Defs>
            <Rect width="100%" height="100%" fill={`url(#rs${r.id})`} />
          </Svg>
        </View>
        <View
          pointerEvents="none"
          testID={`mini-route-${r.id}-caption`}
          style={styles.caption}
        >
          <View style={styles.city}>
            <SvgXml xml={ROUTE_PIN} width={13.5 * scale} height={19 * scale} />
            <Text
              numberOfLines={1}
              style={[styles.routeCity, styles.shrink, styles.white]}
            >
              {r.city}
            </Text>
          </View>
          {r.tags.length ? (
            <Text
              testID={`mini-route-${r.id}-tags`}
              numberOfLines={1}
              style={[styles.routeTags, styles.white]}
            >
              {r.tags.join(' · ')}
            </Text>
          ) : null}
          <Text
            numberOfLines={dark ? 1 : 2}
            style={[styles.routeTitle, styles.white]}
          >
            {r.title}
          </Text>
        </View>
        {coverUrl && cardWidth > 0 && !dark ? (
          <Svg
            pointerEvents="none"
            testID={`mini-route-${r.id}-paper-glass`}
            width={cardWidth}
            height={163 * scale}
            style={StyleSheet.absoluteFill}
          >
            <Defs>
              <Mask
                id={`paper-mask-${r.id}`}
                maskType="alpha"
                maskUnits="userSpaceOnUse"
              >
                <SvgImage
                  href={PAPER}
                  x={cardWidth - 169 * scale}
                  y={-scale}
                  width={170 * scale}
                  height={163 * scale}
                  preserveAspectRatio="none"
                />
              </Mask>
              <Filter id={`paper-blur-${r.id}`}>
                <FeGaussianBlur stdDeviation={4 * scale} />
              </Filter>
            </Defs>
            <G mask={`url(#paper-mask-${r.id})`}>
              {/* backdrop-filter 模糊纸张背后的封面；先垫一张外扩 3σ 的封面，
                  模糊衰减落在卡外，撕纸线上下端不发白。 */}
              <G filter={`url(#paper-blur-${r.id})`}>
                <SvgImage
                  href={{ uri: coverUrl }}
                  x={-12 * scale}
                  y={-12 * scale}
                  width={cardWidth + 24 * scale}
                  height={185 * scale}
                  preserveAspectRatio="xMidYMid slice"
                />
                <SvgImage
                  href={{ uri: coverUrl }}
                  width={cardWidth}
                  height={161 * scale}
                  preserveAspectRatio="xMidYMid slice"
                />
              </G>
            </G>
          </Svg>
        ) : null}
        <Svg
          pointerEvents="none"
          testID={`mini-route-${r.id}-paper-art`}
          width={170 * scale}
          height={163 * scale}
          // 撕边透明像素不能交给 Android Image 的独立圆角处理。
          // 与玻璃蒙版同坐标，仅由整张卡片裁切上下端点。
          style={styles.paper}
        >
          <SvgImage
            href={dark ? PAPER_DARK : PAPER}
            width="100%"
            height="100%"
            preserveAspectRatio="none"
            opacity={dark ? 1 : 0.8}
          />
        </Svg>
        <View style={styles.body}>
          <View style={styles.status}>
            <View style={[styles.badge, { backgroundColor: m.home.card }]}>
              <SvgXml xml={GROUP} width={11 * scale} height={11 * scale} />
              <Text
                numberOfLines={1}
                style={[
                  styles.badgeText,
                  styles.shrink,
                  { color: dark ? DARK_ROUTE.badgeInk : ink },
                ]}
              >
                {r.groupLabel}
              </Text>
            </View>
          </View>
          <View
            style={[styles.participants, { borderColor: m.home.ledgerLine }]}
          >
            <View style={styles.faces}>
              {Array.from({ length: r.memberSlots }, (_, i) => (
                <Avatar
                  key={i}
                  url={
                    i === 0
                      ? r.authorAvatarUrl
                      : r.memberAvatarUrls?.[i - 1] ?? null
                  }
                  name={i === 0 ? r.authorName : ''}
                  seed={i === 0 ? r.authorName : `slot-${i}`}
                  size={15 * scale}
                />
              ))}
              {r.vacancy ? (
                <>
                  <View
                    style={[
                      styles.member,
                      { backgroundColor: m.home.neutral100 },
                    ]}
                  >
                    <Text
                      style={[
                        styles.memberSymbol,
                        {
                          color: dark ? DARK_ROUTE.chipInk : m.home.neutral600,
                        },
                      ]}
                    >
                      ?
                    </Text>
                  </View>
                  <View
                    style={[
                      styles.member,
                      { backgroundColor: m.home.neutral100 },
                    ]}
                  >
                    <Text
                      style={[
                        styles.memberSymbol,
                        {
                          color: dark ? DARK_ROUTE.chipInk : m.home.neutral600,
                        },
                      ]}
                    >
                      +
                    </Text>
                  </View>
                </>
              ) : null}
            </View>
            <Text style={[styles.routeMeta, { color: ink }]}>
              {r.groupSize > 0
                ? `${r.memberCount}/${r.groupSize}`
                : `${r.memberCount}人`}
            </Text>
          </View>
          <View style={[styles.ledger, { borderColor: m.home.ledgerLine }]}>
            <View style={styles.cell}>
              <View style={styles.cellLabel}>
                <XhIcon name="clock" size={8} color={ink} />
                <Text style={[styles.routeMeta, { color: ink }]}>出发时间</Text>
              </View>
              <Text
                numberOfLines={1}
                style={[styles.routeFact, { color: ink }]}
              >
                {r.departureDate}
              </Text>
              <Text
                numberOfLines={1}
                style={[styles.routeFact, { color: ink }]}
              >
                {r.departureTime}
              </Text>
            </View>
            <View style={[styles.distance, { borderColor: m.home.ledgerLine }]}>
              <View style={styles.cellLabel}>
                <XhIcon name="location" size={8} color={ink} />
                <Text style={[styles.routeMeta, { color: ink }]}>路线</Text>
              </View>
              <Text
                numberOfLines={1}
                style={[styles.routeFact, { color: ink }]}
              >
                {r.distanceLabel}
              </Text>
              <Text
                numberOfLines={1}
                style={[styles.routeFact, { color: ink }]}
              >
                {r.durationLabel}
              </Text>
            </View>
          </View>
          <View style={styles.host}>
            <Avatar
              url={r.authorAvatarUrl}
              name={r.authorName}
              size={30 * scale}
            />
            <View style={styles.hostCopy}>
              <Text
                numberOfLines={1}
                style={[styles.hostText, styles.labelWeight, { color: ink }]}
              >
                {r.authorName}
              </Text>
              <View style={styles.hostPlace}>
                <XhIcon name="location" size={8} color={m.home.neutral600} />
                <Text
                  numberOfLines={1}
                  style={[
                    styles.hostText,
                    styles.shrink,
                    { color: m.home.neutral600 },
                  ]}
                >
                  {r.city}
                </Text>
              </View>
            </View>
            {r.priceLabel ? (
              <Text
                numberOfLines={2}
                style={[styles.price, { color: m.color.brand }]}
              >
                {/* 价格位只有 57 宽，「¥49.50/人」会折成两行、「人」被卡片底边裁掉；卡片只写金额，详情页写全 */}
                {r.priceLabel.replace(/\/人$/, '')}
              </Text>
            ) : null}
          </View>
        </View>
      </View>
    </Pressable>
  );
  if (!favorite) {
    return card;
  }
  return (
    <View style={style}>
      {card}
      <CardHeart
        favorite={favorite}
        light={false}
        name={r.title}
        testID={`mini-route-${r.id}-favorite`}
        style={styles.routeHeart}
        surface={{
          bg: dark ? DARK_ROUTE.chip : '#E5E5E5',
          ink: m.color.brand,
        }}
      />
    </View>
  );
}

/**
 * 找晃友卡(组件库 BuddyProfileCard):深色圆角卡,44 头像、16 粗体昵称、标签、签名两行;右边原来是箭头,
 * huanger 的找晃友能关注,右边换成「关注 / 已关注」小胶囊(自己那张不画)。
 */
export function MiniBuddyCard({
  name,
  avatarUrl,
  tags,
  bio,
  onPress,
  follow,
  testID,
}: {
  name: string;
  avatarUrl: string | null;
  tags: string[];
  bio: string | null;
  onPress: () => void;
  follow?: { label: string; on: boolean; busy: boolean; onPress: () => void };
  testID?: string;
}) {
  const m = useMini();
  const card = m.home.buddyCard;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`打开${name}的主页`}
      onPress={onPress}
      style={({ pressed }) => [
        styles.buddy,
        { backgroundColor: card },
        pressed && styles.pressedCard,
      ]}
    >
      <View style={styles.buddyRow}>
        <Avatar url={avatarUrl} name={name} size={44} />
        <View style={[styles.fill, styles.gap4]}>
          <Text numberOfLines={1} style={[styles.heading16, styles.white]}>
            {name}
          </Text>
          {tags.length ? (
            <View style={styles.tags}>
              {tags.map(t => (
                <Text
                  key={t}
                  style={[
                    styles.body10,
                    styles.tag,
                    { color: m.home.tagInk, backgroundColor: m.home.tagBg },
                  ]}
                >
                  {t}
                </Text>
              ))}
            </View>
          ) : null}
        </View>
        {follow ? (
          <Pressable
            testID={testID ? `${testID}-follow` : undefined}
            accessibilityRole="button"
            accessibilityLabel={follow.label}
            disabled={follow.busy}
            onPress={follow.onPress}
            hitSlop={8}
            style={[
              styles.follow,
              follow.on
                ? { borderColor: m.home.buddyMuted }
                : {
                    backgroundColor: m.color.brand,
                    borderColor: m.color.brand,
                  },
              follow.busy && styles.pressed,
            ]}
          >
            <Text
              style={[
                styles.heading12,
                { color: follow.on ? m.home.buddyMuted : m.color.inverse },
              ]}
            >
              {follow.label}
            </Text>
          </Pressable>
        ) : (
          <XhIcon name="chevron" size={16} color={m.home.buddyMuted} />
        )}
      </View>
      {bio ? (
        <Text
          numberOfLines={2}
          style={[styles.body12, { color: m.home.buddyBio }]}
        >
          {bio}
        </Text>
      ) : null}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  fillWidth: { width: '100%' },
  heartTouch: {
    position: 'absolute',
    top: 0,
    right: 0,
    width: 44,
    height: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  heartDot: {
    width: 24,
    height: 24,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  fill: { flex: 1, minWidth: 0 },
  shrink: { flexShrink: 1, minWidth: 0 },
  gap4: { gap: 4 },
  white: { color: '#FFFFFF' },
  pressed: { opacity: 0.45 },
  pressedCard: { opacity: 0.72 },
  header: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  titleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    height: '100%',
    paddingBottom: 3,
  },
  buddyIcon: { width: 23.4, height: 20 },
  headerTitle: { fontSize: 16, lineHeight: 22, fontWeight: '700' },
  underline: { position: 'absolute', height: 4 },
  headerShop: { height: 27.8 },
  headerRoute: { height: 30.5 },
  gapShop: { gap: 5.76 },
  gapRoute: { gap: 5 },
  underShop: { left: 22, top: 23, width: 74 },
  underRoute: { left: 13.5, top: 23.5, width: 66 },
  more: {
    minHeight: 44,
    minWidth: 72,
    alignItems: 'flex-end',
    justifyContent: 'center',
  },
  moreText: { fontSize: 10, lineHeight: 14 },
  label10: { fontSize: 10, lineHeight: 14, fontWeight: '500' },
  body10: { fontSize: 10, lineHeight: 14 },
  body12: { fontSize: 12, lineHeight: 18 },
  heading12: { fontSize: 12, lineHeight: 18, fontWeight: '700' },
  heading13: { fontSize: 13, lineHeight: 20, fontWeight: '700' },
  heading16: { fontSize: 16, lineHeight: 22, fontWeight: '700' },
  // 以下路线卡尺寸照小程序 components/home-route-card(`--jy-component-home-route-card-*`),rpx÷2
  route: {
    height: 163, // height 326rpx
    borderRadius: 12, // radius 24rpx
    borderWidth: 1, // border-width 2rpx
    // 和小程序截图一致：保留细边框，不叠加原生投影。
  },
  routeClip: { borderRadius: 11, overflow: 'hidden' },
  scrim: {
    position: 'absolute',
    left: 0,
    bottom: 0,
    width: '59.1%', // scrim-width 59.1353%
    height: '58%', // scrim-height
  },
  // 半透明纸张不能遮住文字：文字区止于纸张最左缘，保留右侧留白。
  caption: {
    position: 'absolute',
    left: 0,
    top: 0,
    bottom: 0,
    right: 169, // 纸宽170、right:-1；仅收紧文字，不移动撕纸分界线。
    overflow: 'hidden',
    paddingLeft: 11,
    paddingRight: 14,
    paddingBottom: 17,
    justifyContent: 'flex-end',
    gap: 3, // copy-row-gap 6rpx
  },
  city: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 3, // copy-gap 6rpx
    marginBottom: 8, // city-gap 16rpx
  },
  routeCity: { fontSize: 8, lineHeight: 18 }, // tags-font-size 16rpx / city-height 36rpx
  routeTags: { fontSize: 8, lineHeight: 12, fontWeight: '500' }, // 16rpx / copy-tags-line-height 24rpx / 500
  routeTitle: { fontSize: 13, lineHeight: 18, fontWeight: '700' }, // title 26rpx / copy-title-line-height 36rpx
  // 没封面时占位字在封面区(cover-status width 62%)居中
  coverHole: {
    position: 'absolute',
    left: 0,
    top: 0,
    bottom: 0,
    width: '62%',
    alignItems: 'center',
    justifyContent: 'center',
  },
  paper: {
    position: 'absolute',
    right: -1,
    top: -1,
    bottom: -1,
    width: 170, // 固定原撕纸线，不能为容纳左侧文字改变纸张尺寸。
  },
  // 右侧面板:panel-width 44.9093%,内距 上 9 / 右 8 / 下 5 / 左 12.5(18/16/10/25rpx)
  body: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: 0,
    width: '44.9%',
    paddingTop: 9,
    paddingRight: 8,
    paddingBottom: 5,
    paddingLeft: 12.5,
  },
  // status-height 50rpx,右边让出收藏心 favorite-visual-size 48rpx
  status: { height: 25, paddingRight: 24, alignItems: 'flex-start' },
  badge: {
    height: 24, // badge-height 48rpx
    paddingHorizontal: 5, // badge-inset 10rpx
    borderRadius: 999,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 3, // badge-gap 6rpx
    maxWidth: '100%',
  },
  badgeText: { fontSize: 10, lineHeight: 24, fontWeight: '500' }, // badge-font-size 20rpx
  participants: {
    height: 28, // member-row-height 56rpx
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 2, // member-gap 4rpx
    borderBottomWidth: StyleSheet.hairlineWidth, // divider-width 1rpx
  },
  faces: { flexDirection: 'row', gap: 2, flexShrink: 1, overflow: 'hidden' },
  member: {
    width: 15, // member-size 30rpx
    height: 15,
    borderRadius: 7.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  memberSymbol: { fontSize: 11, lineHeight: 15 }, // member-symbol-size 22rpx
  routeMeta: { fontSize: 10, lineHeight: 12 }, // meta/count-font-size 20rpx / tags-line-height 24rpx
  routeFact: { fontSize: 12, lineHeight: 17 }, // fact-font-size 24rpx / fact-line-height 34rpx
  ledger: {
    height: 62, // ledger-height 124rpx
    paddingVertical: 5, // ledger-inset 10rpx
    flexDirection: 'row',
    borderBottomWidth: StyleSheet.hairlineWidth,
  },
  cell: { flex: 1, minWidth: 0, gap: 2 }, // ledger-gap 4rpx
  // 两格等分;小程序右格 distance-column-width 43,App 字体下「9.3km」「14.5小时」会被截断,仍用 flex:1。
  // 左边线 + ledger-column-gap 9(18rpx)
  distance: {
    flex: 1,
    minWidth: 0,
    gap: 2,
    paddingLeft: 9,
    borderLeftWidth: StyleSheet.hairlineWidth,
  },
  cellLabel: { flexDirection: 'row', alignItems: 'center', gap: 3 },
  host: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 3, // badge-gap 6rpx;头像 avatar-size 60rpx
  },
  hostCopy: { flex: 1, minWidth: 0, gap: 1 }, // host-copy-gap 2rpx
  hostText: { fontSize: 10, lineHeight: 13 }, // host/location-font-size 20rpx / host-line-height 26rpx
  hostPlace: { flexDirection: 'row', alignItems: 'center', gap: 1 },
  price: {
    maxWidth: 57,
    fontSize: 14, // price-font-size 28rpx
    lineHeight: 18, // title-line-height 36rpx
    fontWeight: '700',
    textAlign: 'right',
  },
  // 收藏心:favorite-top -2rpx、favorite-right 7rpx,44 点击区里画 24 圆
  routeHeart: { top: -1, right: 3.5 },
  medium: { fontWeight: '500' },
  labelWeight: { fontWeight: '600' }, // 小程序 label-10 Medium 的 Android 视觉等价
  tags: {
    flexDirection: 'row',
    gap: 4,
    minHeight: 18,
    alignItems: 'center',
    overflow: 'hidden',
  },
  tag: {
    paddingHorizontal: 4,
    paddingVertical: 2,
    borderRadius: 4,
    overflow: 'hidden',
  },
  buddy: { borderRadius: 12, padding: 12, gap: 8 },
  buddyRow: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  follow: {
    minWidth: 56,
    height: 28,
    paddingHorizontal: 10,
    borderRadius: 999,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
});

const routeBaseStyles = styles;

// 首页 home-typography=true 实际进入 xh-next-home/route-card；数值为 rpx/2 的基准值。
function scaledRouteStyles(scale: number) {
  const home = {
    ...styles,
    caption: {
      ...styles.caption,
      left: 12,
      top: undefined,
      right: 169,
      width: undefined,
      paddingLeft: 0,
      paddingRight: 10,
      paddingBottom: 0,
      bottom: 5.5,
      gap: 2.5,
    },
    city: { ...styles.city, gap: 4, marginBottom: 6 },
    routeCity: { fontSize: 10, lineHeight: 14, fontWeight: '600' as const }, // label-10 Medium；Android 中文 500 会回落成常规
    routeTags: { fontSize: 10, lineHeight: 14 },
    routeTitle: { ...styles.routeTitle, fontSize: 12, lineHeight: 18 },
    body: {
      ...styles.body,
      top: 9,
      right: 10.5,
      bottom: undefined,
      width: 139.5,
      paddingTop: 0,
      paddingRight: 0,
      paddingBottom: 0,
      paddingLeft: 0,
    },
    status: { ...styles.status, height: 24, paddingLeft: 8 },
    badge: { ...styles.badge, paddingHorizontal: 7, gap: 4 },
    participants: {
      ...styles.participants,
      height: 27.5,
      borderBottomWidth: 0,
    },
    faces: { ...styles.faces, paddingLeft: 7.5 },
    ledger: {
      ...styles.ledger,
      height: 59,
      paddingVertical: 2,
      borderTopWidth: 1,
      borderBottomWidth: 1,
    },
    cell: { ...styles.cell, gap: 0 },
    distance: {
      ...styles.distance,
      // 小程序 .home .distance{flex:0 0 86rpx} 为 content-box：86 + 18 内边距 + 2 分隔线 = 106rpx。
      // 常规值与小程序同宽；「14.5小时」等长值只撑宽右列，不截断。
      flex: 0,
      flexShrink: 0,
      minWidth: 53,
      paddingLeft: 9, // padding-left 18rpx
      gap: 0,
      borderLeftWidth: 1,
    },
    routeMeta: {
      ...styles.routeMeta,
      fontSize: 10,
      lineHeight: 14,
      // label-10 是 Medium；Android CJK 没有 500 档会退回常规体，用 600 才和小程序视觉一致
      fontWeight: '600' as const,
    },
    routeFact: { ...styles.routeFact, fontSize: 12, lineHeight: 18 },
    hostText: { ...styles.hostText, lineHeight: 14 },
    host: { ...styles.host, flex: undefined, gap: 4, paddingTop: 2 },
    price: { ...styles.price, lineHeight: 20 },
    routeHeart: { top: -1.5, right: 1.25 },
  };
  const keys = [
    'route',
    'routeClip',
    'caption',
    'city',
    'routeCity',
    'routeTags',
    'routeTitle',
    'paper',
    'body',
    'status',
    'badge',
    'badgeText',
    'participants',
    'faces',
    'member',
    'memberSymbol',
    'routeMeta',
    'routeFact',
    'ledger',
    'cell',
    'distance',
    'cellLabel',
    'host',
    'hostCopy',
    'hostText',
    'hostPlace',
    'price',
    'routeHeart',
  ] as const;
  const dimensions =
    /^(width|height|top|right|bottom|left|maxWidth|minWidth|fontSize|lineHeight|gap|padding.*|margin.*|border.*Width|border.*Radius)$/;
  for (const key of keys) {
    const value = home[key] as Record<string, unknown>;
    (home as Record<string, unknown>)[key] = Object.fromEntries(
      Object.entries(value).map(([property, amount]) => [
        property,
        typeof amount === 'number' && dimensions.test(property)
          ? amount * scale
          : amount,
      ]),
    );
  }
  return home;
}
