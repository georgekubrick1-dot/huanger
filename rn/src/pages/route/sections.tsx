import React, { useId, useMemo, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import Svg, { Path, SvgXml } from 'react-native-svg';
import { alpha, useBiz } from '../../theme';
import type {
  RouteInfo,
  RouteItem,
  RouteNodeItem,
  RouteStopDeal,
  RoutePlanning,
  UserInfo,
} from '../../api';
import * as copy from '../../biz/copy';
import { Avatar, NetImage, Spinner, XhIcon } from '../../ui';
import type { XhIconName } from '../../ui';
import { Asset } from '../../../vendor/xianhuang/design-rn/src/primitives';
import { BadgeRow } from '../me/design';
import { Tag } from '../../../vendor/xianhuang/design-rn/src';
import { artwork } from '../../../vendor/xianhuang/design-rn/src/generated/assets';
import { getDecorativeFontFamily } from '../../../vendor/xianhuang/design-rn/src/fonts';
import { scopeSvgIds } from '../../../vendor/xianhuang/design-rn/src/svg';
import { overviewTags, stopRole } from './rules';
import { nav } from '../../nav';

/*
 * 路线详情各块,照设计稿「路线详情｜城市漫游」「路线详情｜地图展开态」(375 宽):
 * 地图铺在页面最底层,上面一张大圆角半透明面板(标题 + 手写下划线、发布时间、标签、分享 / 收藏,
 * 出发时间 / 人均费用 + 发起人的白卡,行程安排时间线);下面是同行要求、状态行和底部两个按钮。
 * 设计稿里写死的白卡、暖色描边换成 semantic,深色下跟着变。
 */

/** 白卡片:圆角 16、很淡的阴影(设计稿里出发时间 / 发起人那张卡)。 */
export function DetailCard({
  children,
  padding = 12,
  onPress,
  accessibilityHint,
  style,
  testID,
}: {
  children: React.ReactNode;
  padding?: number;
  onPress?: () => void;
  accessibilityHint?: string;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const box = [
    styles.card,
    {
      padding,
      backgroundColor: b.c.surface.default,
      borderColor: b.c.border.subtle,
      boxShadow: `0 5px 18px ${b.c.shadow.warm}`,
    },
    style,
  ];
  return onPress ? (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityHint={accessibilityHint}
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

/** 标题下面那道橙色手写线(设计库 section-underline)。 */
function Underline({ width }: { width: number }) {
  return (
    <View pointerEvents="none" style={[styles.underline, { width }]}>
      <Asset name="section-underline" width={width} height={5} fit="stretch" />
    </View>
  );
}

/** 分区标题:粗字 + 前半截下的手写橙线,右边可接一句灰字(「3 个路线节点」)。 */
export function SectionTitle({
  text,
  extra,
}: {
  text: string;
  extra?: string | null;
}) {
  const b = useBiz();
  return (
    <View style={styles.sectionTitle}>
      <View>
        <Text
          accessibilityRole="header"
          style={[styles.sectionText, { color: b.c.text.primary }]}
        >
          {text}
        </Text>
        <Underline width={36} />
      </View>
      {extra ? (
        <Text style={[styles.sectionExtra, { color: b.c.text.muted }]}>
          {extra}
        </Text>
      ) : null}
    </View>
  );
}

export function Section({
  title,
  children,
  testID,
}: {
  title: string;
  children: React.ReactNode;
  testID?: string;
}) {
  return (
    <DetailCard testID={testID}>
      <View style={styles.sectionGap}>
        <SectionTitle text={title} />
      </View>
      {children}
    </DetailCard>
  );
}

/** 底部按钮上方的状态行(ⓘ + 一句橙字)。 */
export function Notice({ text }: { text: string }) {
  const b = useBiz();
  return (
    <View testID="route-notice" style={styles.notice}>
      <XhIcon name="info" color={b.c.text.accent} size={12} />
      <Text style={[styles.noticeText, { color: b.c.text.accent }]}>
        {text}
      </Text>
    </View>
  );
}

/**
 * 小标签(「人文」「起点」「6人同行」):复用景区详情的标签外框(设计库 `Tag`:纸底 + 淡橙 + 两道手绘橙描边)。
 * 设计库只有浅色(纸底、字色写死),深色下用同一套四层外框,只把纸底换成深棕底、字换成浅字,
 * 手绘橙边原样保留。不带景区那颗勾。
 */
function Pill({ label, testID }: { label: string; testID?: string }) {
  const b = useBiz();
  return (
    <View testID={testID}>
      {b.isDark ? <DarkTag label={label} /> : <Tag label={label} />}
    </View>
  );
}

/** 设计库标签的四层外框(同 design-rn `Tag`)。 */
const TAG_LAYERS = [
  'tag-paper',
  'tag-tint',
  'tag-outline',
  'tag-outline-second',
] as const;
/** 设计库标签纸底色(浅色写死在 tag-paper 里)。 */
const TAG_PAPER = '#FAF6F0';

function DarkTag({ label }: { label: string }) {
  const b = useBiz();
  const scope = useId().replace(/[^a-zA-Z0-9_-]/g, '');
  const layers = useMemo(
    () =>
      TAG_LAYERS.map((name, i) => {
        const item = artwork[name];
        const xml = item.kind === 'svg' ? item.xml : '';
        return scopeSvgIds(
          xml.split(TAG_PAPER).join(b.c.background.accentSoft),
          `rt-${scope}-${i}`,
        );
      }),
    [b.c.background.accentSoft, scope],
  );
  const family = getDecorativeFontFamily();
  return (
    <View
      accessible
      accessibilityRole="text"
      accessibilityLabel={label}
      style={styles.tag}
    >
      <View pointerEvents="none" style={styles.tagArtwork}>
        {layers.map((xml, i) => (
          <View key={TAG_LAYERS[i]} style={StyleSheet.absoluteFill}>
            <SvgXml
              xml={xml}
              width="100%"
              height="100%"
              preserveAspectRatio="none"
            />
          </View>
        ))}
      </View>
      <Text
        numberOfLines={1}
        style={[
          styles.tagText,
          { color: b.c.text.primary },
          family ? { fontFamily: family } : null,
        ]}
      >
        {label}
      </Text>
    </View>
  );
}

/** 圆形图标按钮(分享、收藏):浅色白底带淡阴影;深色下用比面板亮的灰底,不要阴影。 */
export function RoundAction({
  icon,
  label,
  color,
  fill,
  disabled,
  onPress,
  testID,
}: {
  icon: XhIconName;
  label: string;
  color: string;
  fill?: string;
  disabled?: boolean;
  onPress: () => void;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: disabled === true }}
      disabled={disabled}
      onPress={onPress}
      hitSlop={4}
      style={[
        styles.round,
        {
          backgroundColor: b.isDark ? b.c.surface.neutral : b.c.surface.default,
          boxShadow: b.isDark ? undefined : `0 2px 8px ${b.c.shadow.warm}`,
        },
      ]}
    >
      <XhIcon name={icon} color={color} fill={fill} size={20} />
    </Pressable>
  );
}

/**
 * 面板头:标题(最多两行,前半截下手写橙线)、「11月10日 15:21 发布」与路线标签;右边分享、收藏两个圆钮。
 * 没有路线标签时用城市 / 日期 / 状态。
 */
export function Overview({
  info,
  actions,
}: {
  info: RouteInfo;
  actions?: React.ReactNode;
}) {
  const b = useBiz();
  const r = info.route;
  const published = copy.dateTime(r.publishedAt);
  return (
    <View testID="route-overview" style={styles.overview}>
      <View style={styles.headRow}>
        <View style={styles.grow}>
          <Text
            numberOfLines={2}
            style={[styles.title, { color: b.c.text.primary }]}
          >
            {r.title}
          </Text>
          <Underline width={64} />
        </View>
        {actions ? <View style={styles.headActions}>{actions}</View> : null}
      </View>
      <View style={styles.metaRow}>
        {published ? (
          <View style={styles.metaTime}>
            <XhIcon name="clock" color={b.c.text.muted} size={12} />
            <Text style={[styles.metaText, { color: b.c.text.muted }]}>
              {`${published} 发布`}
            </Text>
          </View>
        ) : null}
        {overviewTags(r).map(t => (
          <Pill key={t} label={t} />
        ))}
      </View>
    </View>
  );
}

/** 设计稿概览卡里的一格(左图标、上小字、下大字)。 */
function Fact({
  icon,
  label,
  value,
  accent = false,
  testID,
}: {
  icon: XhIconName;
  label: string;
  value: string;
  accent?: boolean;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <View testID={testID} style={styles.fact}>
      <XhIcon name={icon} color={b.c.text.primary} size={22} />
      <View style={styles.factBody}>
        <Text style={[styles.factLabel, { color: b.c.text.muted }]}>
          {label}
        </Text>
        <Text
          numberOfLines={2}
          style={[
            styles.factValue,
            { color: accent ? b.c.brand.primary : b.c.text.primary },
          ]}
        >
          {value}
        </Text>
      </View>
    </View>
  );
}

/** 「11.15日 14:00」(设计稿的出发时间写法);读不出为「待确认」。 */
export function departure(iso: string | null | undefined): string {
  const t = copy.shanghai(iso);
  if (!t) {
    return copy.TBD;
  }
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${t.month}.${t.day}日 ${pad(t.hour)}:${pad(t.minute)}`;
}

/**
 * 白卡:上半「出发时间」「人均费用」两格(中间细竖线),下半发起人(头像、名字、等级、「查看主页 ›」)。
 * 发起人还没取到时只画上半。
 */
export function InfoCard({
  route,
  price,
  user,
  onOpenUser,
}: {
  route: RouteItem;
  price: string | null;
  user: UserInfo | null;
  onOpenUser: () => void;
}) {
  const b = useBiz();
  return (
    <DetailCard padding={0} testID="route-info">
      <View style={styles.facts}>
        <Fact
          icon="route"
          label="出发时间"
          value={departure(route.departureAt)}
          testID="route-departure"
        />
        <View
          style={[styles.factSplit, { backgroundColor: b.c.border.subtle }]}
        />
        <Fact
          icon="coins"
          label="人均费用"
          value={price ?? '价格待确认'}
          accent
          testID="route-price"
        />
      </View>
      {user ? (
        <>
          <View
            style={[styles.infoHair, { backgroundColor: b.c.border.subtle }]}
          />
          <HostRow user={user} onPress={onOpenUser} />
        </>
      ) : null}
    </DetailCard>
  );
}

/** 发起人一行:头像、名字、Lv 胶囊;右边「查看主页 ›」,整行点进主页。 */
function HostRow({ user, onPress }: { user: UserInfo; onPress: () => void }) {
  const b = useBiz();
  return (
    <Pressable
      testID="route-host"
      accessibilityRole="button"
      accessibilityHint="查看发起人主页"
      onPress={onPress}
      android_ripple={{ color: alpha(b.c.text.primary, 0.08) }}
      style={styles.host}
    >
      <Avatar
        url={user.avatarUrl}
        name={user.displayName}
        seed={user.accountId}
        size={44}
        style={[styles.avatarRing, { borderColor: b.c.background.accentSoft }]}
      />
      <View style={[styles.grow, styles.hostBody]}>
        <Text
          numberOfLines={1}
          style={[styles.hostTitle, { color: b.c.text.primary }]}
        >
          {user.displayName}
        </Text>
        {/* 和个人主页同一排:总等级徽章(0 级也画,同主页)+ 发起人佩戴的勋章(主页接口的 featuredBadges) */}
        <BadgeRow
          member={null}
          fallback={user.level}
          badges={user.featuredBadges}
        />
      </View>
      <Text style={[styles.hostLink, { color: b.c.text.secondary }]}>
        查看主页
      </Text>
      <XhIcon name="chevron" color={b.c.text.muted} size={12} />
    </Pressable>
  );
}

/** 时间线点的圆心离这一站顶部多远(dot 的 marginTop 9 + 半径 3)。 */
const DOT_Y = 12;
/** 时间线那一栏宽:点居中,左边留够弯线摆动。 */
const RAIL_W = 18;
/** 弯线往左摆的幅度(设计稿「05 行程安排」:点在 x=26,线往左摆到 x≈18)。 */
const SWAY = 8;

/**
 * 时间线左边那道橙色弯虚线,照设计稿「05 行程安排｜连续时间轴」:从这一站的点出发,先直着往下,
 * 再往左摆 8 回到下一站的点(S 形)。画在当前站里,高度 = 这一站的行高(下一站的点在同一相对位置)。
 */
function CurveLine({ height }: { height: number }) {
  const b = useBiz();
  const w = RAIL_W;
  const c = w / 2;
  const h = height;
  const d =
    `M${c} 0 C${c + 1.5} ${h * 0.3} ${c - SWAY} ${h * 0.42} ${c - SWAY} ${
      h * 0.62
    }` + ` C${c - SWAY} ${h * 0.8} ${c} ${h * 0.85} ${c} ${h}`;
  return (
    <Svg
      width={w}
      height={h}
      style={[styles.curve, { top: DOT_Y, height: h }]}
      pointerEvents="none"
    >
      <Path
        d={d}
        fill="none"
        stroke={b.c.brand.primary}
        strokeOpacity={0.48}
        strokeWidth={1}
        strokeLinecap="round"
        strokeDasharray="3 3"
      />
    </Svg>
  );
}

/**
 * 时间线的一站:左边橙点 + 虚线;上面「起点 / 途经 / 终点」胶囊、「第 1 站」、右边「预计 09:30 抵达」灰胶囊;
 * 下面白卡(左图、右边名字和一行说明、›)。说明优先用备注,其次交通 / 停留 / 地址。
 */
export function StopRow({
  index,
  total,
  node,
  leg,
  payNote = null,
  onPress,
  onDeal,
}: {
  index: number;
  total: number;
  node: RouteNodeItem;
  leg: string | null;
  /** 代买路线里这一站谁付:「发起人代买」/「到店各自付」。 */
  payNote?: string | null;
  /** 点开这一站:景点、酒店进详情页,店铺和自定义地点弹站点详情卡(同小程序 showNode)。 */
  onPress?: () => void;
  /** 点这一站的团购:回对话让晃儿下单(不在这里跳美团)。 */
  onDeal?: () => void;
}) {
  const b = useBiz();
  const Box = onPress ? Pressable : View;
  const arrive = copy.clock(node.startAt);
  const sub = [
    node.note?.trim() || null,
    node.address?.trim() || null,
    node.durationMin != null && node.durationMin > 0
      ? `停留${node.durationMin}分钟`
      : null,
  ].find(x => x != null);
  const last = index === total;
  const [rowH, setRowH] = useState(0);
  return (
    <View
      testID={`route-stop-${index}`}
      style={styles.stopWrap}
      onLayout={e => setRowH(e.nativeEvent.layout.height)}
    >
      <View style={styles.rail}>
        {!last && rowH > 0 ? <CurveLine height={rowH} /> : null}
        <View
          style={[
            styles.dot,
            {
              backgroundColor: b.c.brand.primary,
              borderColor: b.c.background.accentSoft,
            },
          ]}
        />
      </View>
      <View style={styles.grow}>
        <View style={styles.stopHead}>
          <Pill label={stopRole(index - 1, total)} />
          <Text style={[styles.stopNo, { color: b.c.text.secondary }]}>
            {`第 ${index} 站`}
          </Text>
          {leg ? (
            <Text
              numberOfLines={1}
              style={[styles.legText, styles.shrink, { color: b.c.text.muted }]}
            >
              {leg}
            </Text>
          ) : null}
          <View style={styles.grow} />
          <View
            style={[
              styles.eta,
              { backgroundColor: alpha(b.c.text.primary, 0.06) },
            ]}
          >
            <XhIcon name="clock" color={b.c.text.secondary} size={12} />
            <Text style={[styles.etaText, { color: b.c.text.secondary }]}>
              {arrive ? `预计 ${arrive} 抵达` : `抵达时间${copy.TBD}`}
            </Text>
          </View>
        </View>
        <Box
          testID={onPress ? `route-stop-open-${index}` : undefined}
          accessibilityRole={onPress ? 'button' : undefined}
          onPress={onPress}
          style={[
            styles.stop,
            {
              backgroundColor: b.c.surface.default,
              borderColor: b.c.border.subtle,
              boxShadow: b.isDark ? undefined : `0 2px 10px ${b.c.shadow.warm}`,
            },
          ]}
        >
          <View style={styles.stopImage}>
            {node.coverUrl ? (
              <NetImage
                url={node.coverUrl}
                radius={12}
                accessibilityLabel={node.title}
                style={StyleSheet.absoluteFill}
              />
            ) : (
              <View
                style={[
                  StyleSheet.absoluteFill,
                  styles.centered,
                  styles.stopFallback,
                  { backgroundColor: b.c.background.accentSoft },
                ]}
              >
                <XhIcon name="location" color={b.c.brand.primary} size={24} />
              </View>
            )}
          </View>
          <View style={[styles.grow, styles.stopBody]}>
            <Text
              numberOfLines={2}
              style={[styles.stopTitle, { color: b.c.text.primary }]}
            >
              {node.title}
            </Text>
            {sub ? (
              <View style={styles.stopInfo}>
                <XhIcon name="location" color={b.c.text.muted} size={13} />
                <Text
                  numberOfLines={1}
                  style={[styles.stopSub, { color: b.c.text.muted }]}
                >
                  {sub}
                </Text>
              </View>
            ) : null}
            {payNote ? (
              <Text
                testID={`route-stop-pay-${index}`}
                style={[styles.legText, { color: b.c.brand.onSoft }]}
              >
                {payNote}
              </Text>
            ) : null}
          </View>
          {onPress ? (
            <XhIcon name="chevron" color={b.c.text.muted} size={14} />
          ) : null}
        </Box>
        {node.deal ? (
          <StopDeal index={index} deal={node.deal} onPress={onDeal} />
        ) : null}
      </View>
    </View>
  );
}

/**
 * 店铺站点推荐的团购:名字、价格,右边「发起人已付款 / 发起人未付款」。
 * 点开回对话交给晃儿下单(onPress);没给 onPress 时退回打开后端给的美团联盟链接。
 */
function StopDeal({
  index,
  deal,
  onPress,
}: {
  index: number;
  deal: RouteStopDeal;
  onPress?: () => void;
}) {
  const b = useBiz();
  const price = [
    deal.price != null ? `¥${deal.price}` : null,
    deal.originalPrice != null ? `原价¥${deal.originalPrice}` : null,
  ]
    .filter(x => x != null)
    .join(' · ');
  return (
    <Pressable
      testID={`route-stop-deal-${index}`}
      accessibilityRole="button"
      accessibilityHint="交给晃儿下单"
      onPress={onPress ?? (() => nav.external(deal.webUrl, deal.appUrl))}
      style={[
        styles.stopDeal,
        { backgroundColor: alpha(b.c.brand.primary, 0.06) },
      ]}
    >
      <Text style={[styles.stopDealTag, { color: b.c.brand.primary }]}>
        团购
      </Text>
      <View style={styles.grow}>
        <Text
          numberOfLines={1}
          style={[styles.stopSub, { color: b.c.text.primary }]}
        >
          {deal.title}
        </Text>
        {price ? (
          <Text style={[styles.legText, { color: b.c.text.muted }]}>
            {price}
          </Text>
        ) : null}
      </View>
      <Text
        testID={`route-stop-deal-paid-${index}`}
        style={[
          styles.legText,
          { color: deal.paid ? b.c.brand.primary : b.c.text.muted },
        ]}
      >
        {deal.paid ? '发起人已付款' : '发起人未付款'}
      </Text>
    </Pressable>
  );
}

/**
 * 同行要求:左边浅底方块里的两个人图标,右边「同行要求 / 报名前请确认」;下面引号块写发起人的原话,
 * 再下面一行人数、审核、截止、名额(后端给了的才写)。
 */
export function Requirements({
  items,
  other,
}: {
  items: string[];
  other: string | null;
}) {
  const b = useBiz();
  return (
    <View testID="route-requirements" style={styles.reqs}>
      <View style={styles.reqHead}>
        <View
          style={[
            styles.reqIcon,
            { backgroundColor: alpha(b.c.brand.primary, 0.06) },
          ]}
        >
          <XhIcon name="group" color={b.c.text.primary} size={24} />
        </View>
        <View>
          <Text style={[styles.reqTitle, { color: b.c.text.primary }]}>
            同行要求
          </Text>
          <Text style={[styles.reqSub, { color: b.c.text.secondary }]}>
            报名前请确认
          </Text>
        </View>
      </View>
      {other?.trim() ? (
        <View
          style={[
            styles.quote,
            {
              backgroundColor: alpha(b.c.brand.primary, 0.04),
              borderColor: alpha(b.c.brand.primary, 0.12),
            },
          ]}
        >
          <Text
            style={[
              styles.quoteMark,
              { color: alpha(b.c.brand.primary, 0.18) },
            ]}
          >
            “
          </Text>
          <Text style={[styles.quoteText, { color: b.c.text.secondary }]}>
            {other}
          </Text>
        </View>
      ) : null}
      {items.length ? (
        <View style={styles.reqRow}>
          {items.map(t => (
            <Pill key={t} label={t} />
          ))}
        </View>
      ) : null}
    </View>
  );
}

/** 路线介绍:一段话,放在面板里行程安排前面。 */
export function Description({ text }: { text: string }) {
  const b = useBiz();
  return (
    <View testID="route-description" style={styles.desc}>
      <SectionTitle text="路线介绍" />
      <Text style={[styles.text13, { color: b.c.text.secondary }]}>{text}</Text>
    </View>
  );
}

/** 费用说明(只有定了金额才有):各自付 / 代买 AA 的一句话,放在概览卡下面。 */
export function PriceCard({ label, note }: { label: string; note: string }) {
  const b = useBiz();
  return (
    <View testID="route-price-note" style={styles.priceRow}>
      <Text style={[styles.priceTag, { color: b.c.text.accent }]}>{label}</Text>
      <Text style={[styles.text12, styles.grow, { color: b.c.text.muted }]}>
        {note}
      </Text>
    </View>
  );
}

/** 集合说明(需求 28):只给发起人与成员;发起人有 edit_meeting_note 时可改。 */
export function MeetingNote({
  text,
  onEdit,
}: {
  text: string | null;
  onEdit?: () => void;
}) {
  const b = useBiz();
  return (
    <DetailCard testID="route-meeting-note">
      <View style={styles.rowBetween}>
        <SectionTitle text="集合说明" />
        {onEdit ? (
          <Pressable
            testID="route-meeting-note-edit"
            accessibilityRole="button"
            onPress={onEdit}
            style={styles.linkHit}
          >
            <Text style={[styles.text12, { color: b.c.brand.primary }]}>
              {text?.trim() ? '修改' : '写集合说明'}
            </Text>
          </Pressable>
        ) : null}
      </View>
      <Text style={[styles.text12, { color: b.c.text.primary }]}>
        {text?.trim()
          ? text
          : '还没写。可以写带什么、怎么找到大家，只有成员能看到。'}
      </Text>
    </DetailCard>
  );
}

/** 代买拼单卡(需求 29):每人金额、成团进度、状态、规则,和「我的转账」一行与按钮。 */
export function SplitCard({
  lines,
  myTransfer,
  onClaim,
  busy = false,
}: {
  lines: string[];
  myTransfer: string | null;
  onClaim?: () => void;
  busy?: boolean;
}) {
  const b = useBiz();
  return (
    <Section title="代买拼单" testID="route-split">
      <View style={styles.reqs}>
        <View style={styles.reqRow}>
          {lines.map(t => (
            <View
              key={t}
              style={[styles.req, { borderColor: b.c.border.subtle }]}
            >
              <Text style={[styles.reqText, { color: b.c.text.primary }]}>
                {t}
              </Text>
            </View>
          ))}
        </View>
        <Text style={[styles.text12, { color: b.c.text.secondary }]}>
          {copy.SPLIT_RULE}
        </Text>
        {myTransfer ? (
          <Text
            testID="route-my-transfer"
            style={[styles.text12, { color: b.c.text.primary }]}
          >
            {`我的转账：${myTransfer}`}
          </Text>
        ) : null}
        {onClaim ? (
          <ActionButton
            testID="route-claim-transfer"
            label="我已转账"
            kind="primary"
            flex={0}
            busy={busy}
            onPress={onClaim}
          />
        ) : null}
      </View>
    </Section>
  );
}

/** 安排依据(功能网址「为什么这样安排」):发起人对晃儿说的要求,逐条对照。只有发起人看得到。 */
export function PlanningCard({ planning }: { planning: RoutePlanning }) {
  const b = useBiz();
  const rows = [
    planning.userWords ? ['你说的', planning.userWords] : null,
    planning.wishes ? ['想要', planning.wishes] : null,
    planning.partySize != null ? ['人数', `${planning.partySize}人`] : null,
    planning.timeWindow ? ['时间', planning.timeWindow] : null,
    planning.budgetYuan != null
      ? ['预算', `每人约¥${planning.budgetYuan}`]
      : null,
    planning.defaults.length
      ? ['晃儿默认', planning.defaults.join('；')]
      : null,
  ].filter((x): x is [string, string] => x != null);
  return (
    <Section title="安排依据" testID="route-planning">
      <View style={styles.reqs}>
        {rows.map(([k, v]) => (
          <View key={k} style={styles.planRow}>
            <XhIcon name="check" color={b.c.brand.primary} size={12} />
            <Text style={[styles.planKey, { color: b.c.text.muted }]}>{k}</Text>
            <Text
              style={[styles.text12, styles.grow, { color: b.c.text.primary }]}
            >
              {v}
            </Text>
          </View>
        ))}
      </View>
    </Section>
  );
}

type ActionKind = 'primary' | 'quiet' | 'danger' | 'outline';

/** 底部按钮配色,取自「12 · 路线详情城市漫游」浅/深两张设计稿。 */
const ACTION_LIGHT = {
  fill: '#FFDDC8',
  fillEdge: '#FFDDC8',
  edge: '#FFDDC8',
  text: '#714020',
};
const ACTION_DARK = {
  fill: '#4B3329',
  fillEdge: '#795B49',
  edge: '#795B49',
  text: '#E5E5E5',
};

/**
 * 底部按钮(设计稿「复制行程 / 重新查询」):36 高、8 圆角、14 号常规字。
 * 主按钮实心浅橙底(深色:深棕底 + 棕细边);outline / quiet 透明底、浅橙细边(深色:棕细边);
 * 两种字色相同,浅色深棕字、深色浅灰字。危险是浅红底红字。可带左边图标。
 */
export function ActionButton({
  label,
  onPress,
  kind,
  busy = false,
  flex,
  icon,
  testID,
}: {
  label: string;
  onPress: () => void;
  kind: ActionKind;
  busy?: boolean;
  flex: number;
  icon?: XhIconName;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  const look = b.isDark ? ACTION_DARK : ACTION_LIGHT;
  const [bg, fg, edge] =
    kind === 'primary'
      ? [look.fill, look.text, look.fillEdge]
      : kind === 'danger'
      ? [
          alpha(c.status.danger.onLight, 0.08),
          c.status.danger.onLight,
          alpha(c.status.danger.onLight, 0.32),
        ]
      : ['transparent', look.text, look.edge];
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled: busy, busy }}
      disabled={busy}
      onPress={onPress}
      android_ripple={{ color: alpha(fg, 0.16) }}
      style={[styles.action, { flex, backgroundColor: bg, borderColor: edge }]}
    >
      {busy ? (
        <Spinner size="small" />
      ) : (
        <View style={styles.actionInner}>
          {icon ? <XhIcon name={icon} color={fg} size={16} /> : null}
          <Text style={[styles.actionText, { color: fg }]}>{label}</Text>
        </View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  stopDeal: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: 6,
    paddingHorizontal: 10,
    paddingVertical: 8,
    borderRadius: 10,
  },
  stopDealTag: { fontSize: 12, fontWeight: '600' },
  card: { borderRadius: 16, borderWidth: 0.5, overflow: 'hidden' },
  grow: { flex: 1 },
  shrink: { flexShrink: 1 },
  centered: { alignItems: 'center', justifyContent: 'center' },
  underline: { marginTop: 1, marginLeft: -2, height: 5 },
  sectionTitle: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    gap: 6,
  },
  sectionGap: { marginBottom: 10 },
  sectionText: { fontSize: 18, lineHeight: 24, fontWeight: '700' },
  sectionExtra: { fontSize: 12, lineHeight: 18, paddingBottom: 6 },
  notice: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
    paddingBottom: 8,
  },
  noticeText: { fontSize: 11, lineHeight: 16 },
  text10: { fontSize: 10, lineHeight: 12 },
  text11: { fontSize: 11, lineHeight: 16 },
  text12: { fontSize: 12, lineHeight: 18 },
  text13: { fontSize: 13, lineHeight: 20 },
  // 同 design-rn Tag 的 tag / tagArtwork / tagText
  tag: {
    alignSelf: 'flex-start',
    maxWidth: '100%',
    minHeight: 18,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    paddingTop: 1.7,
    paddingBottom: 2.3,
    paddingHorizontal: 6,
    overflow: 'visible',
  },
  tagArtwork: {
    position: 'absolute',
    top: 0,
    right: 0,
    bottom: -0.33,
    left: 0,
  },
  tagText: {
    fontSize: 10,
    lineHeight: 14,
    fontWeight: '700',
    textAlign: 'center',
    includeFontPadding: false,
    flexShrink: 1,
  },
  round: {
    width: 34,
    height: 34,
    borderRadius: 17,
    alignItems: 'center',
    justifyContent: 'center',
  },
  overview: { gap: 10 },
  headRow: { flexDirection: 'row', alignItems: 'flex-start', gap: 8 },
  headActions: { flexDirection: 'row', gap: 8, paddingTop: 2 },
  title: { fontSize: 18, lineHeight: 25, fontWeight: '700' },
  metaRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: 8,
  },
  metaTime: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  metaText: { fontSize: 12, lineHeight: 18 },
  facts: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 14,
    paddingVertical: 12,
  },
  fact: { flex: 1, flexDirection: 'row', alignItems: 'center', gap: 10 },
  factBody: { flex: 1, gap: 2 },
  factLabel: { fontSize: 11, lineHeight: 15 },
  factValue: { fontSize: 15, lineHeight: 20, fontWeight: '600' },
  factSplit: { width: StyleSheet.hairlineWidth, height: 26, marginRight: 12 },
  infoHair: { height: StyleSheet.hairlineWidth, marginHorizontal: 14 },
  host: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    paddingHorizontal: 14,
    paddingVertical: 12,
  },
  hostBody: { gap: 4 },
  avatarRing: { borderWidth: 1.5 },
  hostTitle: { fontSize: 15, lineHeight: 20, fontWeight: '600' },
  hostLink: { fontSize: 12, lineHeight: 18 },
  stopWrap: { flexDirection: 'row', gap: 2 },
  rail: { width: RAIL_W, alignItems: 'center', overflow: 'visible' },
  curve: { position: 'absolute', left: 0, overflow: 'visible' },
  // 设计稿:r 2.75 橙点 + 1.5 浅橙描边
  dot: {
    width: 7,
    height: 7,
    borderRadius: 3.5,
    borderWidth: 1.5,
    marginTop: DOT_Y - 3.5,
  },
  stopHead: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    minHeight: 24,
    marginBottom: 6,
  },
  stopNo: { fontSize: 12, lineHeight: 18 },
  legText: { fontSize: 10, lineHeight: 14 },
  eta: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    borderRadius: 12,
    paddingHorizontal: 8,
    paddingVertical: 3,
  },
  etaText: { fontSize: 11, lineHeight: 15 },
  stop: {
    flexDirection: 'row',
    alignItems: 'center',
    borderRadius: 14,
    borderWidth: 0.5,
    padding: 3,
    paddingRight: 10,
    gap: 10,
    marginBottom: 14,
  },
  stopImage: { width: 112, height: 60 },
  stopFallback: { borderRadius: 12 },
  stopBody: { gap: 4, paddingVertical: 4 },
  stopTitle: { fontSize: 15, lineHeight: 20, fontWeight: '700' },
  stopInfo: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  stopSub: { flexShrink: 1, fontSize: 11, lineHeight: 15 },
  reqs: { gap: 12 },
  reqHead: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  reqIcon: {
    width: 40,
    height: 40,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  reqTitle: { fontSize: 17, lineHeight: 22, fontWeight: '700' },
  reqSub: { fontSize: 12, lineHeight: 17 },
  quote: {
    borderRadius: 14,
    borderWidth: 0.8,
    paddingHorizontal: 14,
    paddingTop: 10,
    paddingBottom: 12,
    flexDirection: 'row',
    gap: 6,
  },
  quoteMark: { fontSize: 34, lineHeight: 34, fontWeight: '800' },
  quoteText: { flex: 1, fontSize: 13, lineHeight: 20, paddingTop: 6 },
  desc: { gap: 8 },
  rowBetween: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'flex-start',
  },
  linkHit: { paddingHorizontal: 4, paddingBottom: 8 },
  reqRow: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  req: {
    minHeight: 31,
    borderRadius: 7,
    borderWidth: 0.5,
    paddingHorizontal: 8,
    paddingVertical: 4,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
  },
  reqText: { fontSize: 10, lineHeight: 14 },
  priceRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    paddingHorizontal: 2,
  },
  priceTag: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  planRow: { flexDirection: 'row', alignItems: 'flex-start', gap: 6 },
  planKey: { fontSize: 12, lineHeight: 18, width: 56 },
  action: {
    height: 36,
    borderRadius: 8,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  actionInner: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  actionText: { fontSize: 14, lineHeight: 20, fontWeight: '400' },
});
