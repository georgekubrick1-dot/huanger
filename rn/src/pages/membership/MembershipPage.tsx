import React, { useEffect, useState } from 'react';
import {
  Image,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { LayoutChangeEvent } from 'react-native';
import Svg, { Path, Rect } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { NavigationButton } from '../../../vendor/xianhuang/design-rn/src';
import { bizApi, ready, useLoadable } from '../../api';
import type { MembershipInfo, TrackInfo } from '../../api';
import {
  MEDAL_GROUP_LABEL,
  MEMBER_ACTIONS,
  ROUTE_RESET_NOTE,
  levelLabel,
  membershipLook,
  MEMBERSHIP_CACHE,
  totalEmptyText,
} from '../../biz/membership';
import type { Medal, MemberAction } from '../../biz/membership';
import { MEMBERSHIP_PLACEHOLDER } from '../../biz/placeholders';
import { host } from '../../bridge/host';
import { bizPage, nav } from '../../nav';
import { alpha, useBiz } from '../../theme';
import {
  ErrorState,
  Gradient,
  GhostState,
  MedalImage,
  XhBottomSheet,
  XhIcon,
} from '../../ui';
import { MemberButton } from './memberButtons';
import { MemberIcon, memberLook, thousands } from './memberLook';
import type { MemberLook } from './memberLook';

/** 推荐行动交给宿主(同 Compose `BizHost` 的 memberAction:投稿进情报站,分享路书进路书页,办事回晃儿)。 */
export function runMemberAction(a: MemberAction): void {
  host.memberAction(a);
}

const ACTION_ICON: Record<MemberAction, 'radio' | 'map' | 'spark'> = {
  SubmitTip: 'radio',
  ShareRoutebook: 'map',
  AskHuanger: 'spark',
};

/**
 * 会员中心(RN 版),照 2026-11-13 定稿(深色 / 浅色两张「源 Tokens」稿):沉浸式橙色渐变头图(棋盘格、
 * 「每次出发，都算数。」、晃儿插画)、折角会员卡(总等级、总积分、到下一级的进度)、推荐行动、我的勋章
 * (贡献 / 行为 / 认证三组,组名小牌子压在卡片上沿,三列)、底部菜单(我的投稿、贡献流水)。
 * 定稿没画开路人勋章,按现有排布保留在贡献组第一位。
 * 数据 /v1/membership/me。登记名 XhMembership。
 *
 * 进勋章详情等下一层时宿主不停掉这张页面,返回时原样露出(位置、数据不变),并把 `resumed` 加一:
 * 这时在后台悄悄重取一次,取到了就地换数据(不显示加载中、不回顶部),取失败保留原来的。
 */
export function MembershipPage({ resumed = 0 }: { resumed?: number }) {
  const b = useBiz();
  const L = memberLook(b);
  const insets = useSafeAreaInsets();
  const info = useLoadable(() => bizApi.membership(), [], MEMBERSHIP_CACHE);
  const { set: setInfo } = info;
  useEffect(() => {
    if (!resumed) return;
    let alive = true;
    bizApi.membership().then(
      m => alive && setInfo(ready(m)),
      () => {},
    );
    return () => {
      alive = false;
    };
  }, [resumed, setInfo]);
  const [rules, setRules] = useState(false);
  const total = info.value.kind === 'ready' ? info.value.value.total : null;
  return (
    <View
      testID="membership"
      style={[styles.fill, { backgroundColor: L.page }]}
    >
      <ScrollView
        testID="membership-scroll"
        style={styles.fill}
        contentContainerStyle={{ paddingBottom: 24 + insets.bottom }}
      >
        <Hero L={L} top={insets.top} onRules={() => setRules(true)} />
        {info.value.kind === 'loading' ? (
          // 第一次进来(没有缓存):按真内容的样子占位,数据到了不跳
          <GhostState testID="membership-ghost">
            <Body m={MEMBERSHIP_PLACEHOLDER} L={L} />
          </GhostState>
        ) : info.value.kind === 'failed' ? (
          <ErrorState
            error={info.value.error}
            onRetry={info.reload}
            style={styles.state}
          />
        ) : (
          <Body m={info.value.value} L={L} />
        )}
      </ScrollView>
      <RulesSheet
        open={rules}
        onClose={() => setRules(false)}
        total={total}
        L={L}
      />
    </View>
  );
}

/** 头图:渐变 316 高,上面 3 行棋盘格,顶栏(返回、标题、成长规则)、标语与插画。 */
function Hero({
  L,
  top,
  onRules,
}: {
  L: MemberLook;
  top: number;
  onRules: () => void;
}) {
  return (
    <View testID="membership-hero" style={{ height: HERO_H + top }}>
      <Gradient
        stops={[
          [0, L.heroStart],
          [0.65, L.heroMiddle],
          [1, L.heroEnd],
        ]}
        diagonal
      />
      <Checker top={top} opacity={L.checker} />
      <View style={{ height: top }} />
      <View style={styles.topBar}>
        {/* 标题 flex:1 铺满整条顶栏;返回键必须排在它后面,否则被标题盖住点不到 */}
        <Text
          accessibilityRole="header"
          style={[styles.topTitle, { color: L.ink }]}
        >
          会员中心
        </Text>
        <View testID="membership-back" style={styles.topLeft}>
          <NavigationButton label="返回" icon="back" onPress={nav.back} />
        </View>
        <View style={styles.topRight}>
          <MemberButton
            testID="membership-rules"
            variant="text"
            label="成长规则"
            onPress={onRules}
          />
        </View>
      </View>
      <Image
        fadeDuration={0}
        testID="membership-hero-art"
        source={{
          uri: `asset:/membership/${L.dark ? 'hero-dark' : 'hero-light'}.webp`,
        }}
        resizeMode="contain"
        style={[
          styles.heroArt,
          L.dark ? styles.heroArtDark : styles.heroArtLight,
          { top: top + (L.dark ? HERO_ART_DARK_TOP : HERO_ART_LIGHT_TOP) },
        ]}
      />
      <View style={styles.slogan}>
        <Text style={[styles.sloganText, { color: L.ink }]}>
          {'每次出发，\n都算数。'}
        </Text>
        <Svg
          width={130}
          height={16}
          viewBox="20 177 130 16"
          style={styles.sloganLine}
        >
          <Path
            d="M21.2503 189.25C51.2503 181.25 91.2503 179.25 121.25 183.25C133.25 185.25 141.25 187.25 147.25 191.25"
            stroke={L.accentText === '#9D5A1C' ? L.iconAccent : L.accentText}
            strokeWidth={2.5}
            strokeLinecap="round"
            fill="none"
          />
        </Svg>
        <Text style={[styles.sloganSub, { color: L.ink }]}>
          把你的热爱，晃成闪闪发光的勋章
        </Text>
      </View>
    </View>
  );
}

/**
 * 头图尺寸照定稿(375 宽,状态栏 44 以下):渐变 272 高,顶栏 44,标语文字从 102 开始,
 * 会员卡上沿在顶栏下 136(定稿 y=224),所以卡片压进渐变 272 - 180 = 92。
 */
const HERO_H = 272;
const CARD_TOP = 180;
const HERO_ART_LIGHT_TOP = 44.4;
const HERO_ART_DARK_TOP = 34.6;
const CELL = 42;

function Checker({ top, opacity }: { top: number; opacity: number }) {
  const rows = Math.ceil((top + 126) / CELL);
  const cells: React.ReactNode[] = [];
  for (let r = 0; r < rows; r++) {
    for (let col = r % 2; col < 10; col += 2) {
      cells.push(
        <Rect
          key={`${r}-${col}`}
          x={col * CELL}
          y={r * CELL}
          width={CELL}
          height={CELL}
          fill="white"
          fillOpacity={opacity}
        />,
      );
    }
  }
  return (
    <View pointerEvents="none" style={StyleSheet.absoluteFill}>
      <Svg width="100%" height={rows * CELL}>
        {cells}
      </Svg>
    </View>
  );
}

function Body({ m, L }: { m: MembershipInfo; L: MemberLook }) {
  return (
    <View style={styles.body}>
      <MemberCard total={m.total} L={L} />
      <Text style={[styles.section, styles.sectionGap, { color: L.ink }]}>
        推荐行动
      </Text>
      <ActionsCard L={L} />
      <MedalWall m={m} L={L} />
      <MenuCard L={L} />
    </View>
  );
}

/** 折角会员卡:右上角折起 28,左边总等级,右边总积分,下面到下一级的进度。 */
function MemberCard({ total, L }: { total: TrackInfo; L: MemberLook }) {
  const [size, setSize] = useState<{ w: number; h: number } | null>(null);
  const onLayout = (e: LayoutChangeEvent) => {
    const { width, height } = e.nativeEvent.layout;
    setSize({ w: width, h: height });
  };
  const step = membershipLook.stepProgress(total);
  const progress = step ? step[0] / step[1] : total.nextGap == null ? 1 : 0;
  const nextLevel = total.nextGap == null ? null : total.level + 1;
  return (
    <View testID="member-card" onLayout={onLayout} style={styles.card}>
      {size ? <CardShape w={size.w} h={size.h} L={L} /> : null}
      <View style={styles.cardTop}>
        <View style={styles.fill}>
          <Text style={[styles.cardName, { color: L.ink }]}>闲晃会员</Text>
          <View style={styles.levelRow}>
            <Text style={[styles.bigNumber, { color: L.ink }]}>
              {levelLabel(total.level)}
            </Text>
            <Text
              style={[
                styles.pill,
                { backgroundColor: L.pillBg, color: L.pillText },
              ]}
            >
              总等级
            </Text>
          </View>
        </View>
        <View style={styles.pointsCol}>
          <Text style={[styles.pointsLabel, { color: L.secondary }]}>
            总积分
          </Text>
          <Text style={[styles.bigNumber, { color: L.ink }]}>
            {thousands(total.points)}
          </Text>
        </View>
      </View>
      <View style={styles.barRow}>
        <Text style={[styles.barLabel, { color: L.ink }]}>
          {levelLabel(total.level)}
        </Text>
        <View
          testID="progress"
          accessibilityRole="progressbar"
          accessibilityValue={{
            min: 0,
            max: 100,
            now: Math.round(progress * 100),
          }}
          style={[styles.bar, { backgroundColor: L.barTrack }]}
        >
          <View
            style={[
              styles.barFill,
              {
                width: `${Math.max(0, Math.min(1, progress)) * 100}%`,
                backgroundColor: L.barFill,
              },
            ]}
          />
        </View>
        <Text style={[styles.barLabel, { color: L.ink }]}>
          {nextLevel == null ? '满级' : levelLabel(nextLevel)}
        </Text>
      </View>
      <Text style={[styles.gapText, { color: L.secondary }]}>
        {totalGapText(total)}
      </Text>
      {totalEmptyText(total) ? (
        <Text
          testID="member-card-empty"
          style={[styles.gapText, { color: L.secondary }]}
        >
          {`${totalEmptyText(total)}\n${ROUTE_RESET_NOTE}`}
        </Text>
      ) : null}
    </View>
  );
}

/** 「距 L4 还差 1,020 分」。 */
export function totalGapText(t: TrackInfo): string {
  if (t.nextGap == null) {
    return membershipLook.totalProgress(t);
  }
  return `距 ${levelLabel(t.level + 1)} 还差 ${thousands(
    Math.max(0, t.nextGap),
  )} 分`;
}

const EAR = 28;
const R = 16;

function CardShape({ w, h, L }: { w: number; h: number; L: MemberLook }) {
  const body = `M${R} 0H${w - EAR}L${w} ${EAR}V${h - R}Q${w} ${h} ${
    w - R
  } ${h}H${R}Q0 ${h} 0 ${h - R}V${R}Q0 0 ${R} 0Z`;
  const ear = `M${w - EAR} 0L${w} ${EAR}H${w - 19}C${w - 25} ${EAR} ${
    w - EAR
  } ${EAR - 4} ${w - EAR} ${EAR - 10}V0Z`;
  return (
    <View pointerEvents="none" style={StyleSheet.absoluteFill}>
      <Svg width={w} height={h}>
        <Path d={body} fill={L.card} stroke={L.cardBorder} strokeWidth={1} />
        <Path d={ear} fill={L.cardEar} stroke={L.cardBorder} strokeWidth={1} />
      </Svg>
    </View>
  );
}

/** 推荐行动:一张卡三行,左边图标 + 标题 + 说明,右边小按钮,行间细线。 */
function ActionsCard({ L }: { L: MemberLook }) {
  const keys = Object.keys(MEMBER_ACTIONS) as MemberAction[];
  return (
    <View
      testID="member-actions"
      style={[styles.panel, styles.actions, { backgroundColor: L.card }]}
    >
      {keys.map((a, i) => {
        const x = MEMBER_ACTIONS[a];
        return (
          <View key={a}>
            {i > 0 ? (
              <View style={[styles.hair, { backgroundColor: L.divider }]} />
            ) : null}
            <View style={styles.actionRow}>
              <View style={styles.actionText}>
                <View style={styles.iconTitle}>
                  <MemberIcon name={ACTION_ICON[a]} look={L} />
                  <Text style={[styles.actionTitle, { color: L.ink }]}>
                    {x.title}
                  </Text>
                </View>
                <Text style={[styles.actionDesc, { color: L.secondary }]}>
                  {x.description}
                </Text>
              </View>
              <MemberButton
                testID={`member-action-${a}`}
                variant="secondary"
                size="sm"
                label={x.button}
                accessibilityLabel={`${x.title}，${x.button}`}
                onPress={() => runMemberAction(a)}
              />
            </View>
          </View>
        );
      })}
    </View>
  );
}

/** 我的勋章:三组卡片,组名是压在卡片上沿的小牌子,三列。 */
function MedalWall({ m, L }: { m: MembershipInfo; L: MemberLook }) {
  return (
    <View>
      <View style={[styles.wallHead, styles.sectionGap]}>
        <Text style={[styles.section, styles.fill, { color: L.ink }]}>
          我的勋章
        </Text>
        <MemberButton
          testID="membership-wear"
          variant="text"
          label="管理佩戴"
          onPress={() => nav.open(bizPage.badgeWear())}
        />
      </View>
      {membershipLook.wall(m).map(([group, medals]) => (
        <View key={group} testID={`wall-${group}`} style={styles.groupBox}>
          <View
            style={[styles.panel, styles.group, { backgroundColor: L.card }]}
          >
            {medals.length === 0 ? (
              <Text style={[styles.empty, { color: L.secondary }]}>
                暂无勋章
              </Text>
            ) : null}
            {chunk(medals, 3).map(row => (
              <View key={row.map(x => x.code).join()} style={styles.medalRow}>
                {row.map(md => (
                  <MedalTile key={md.code} md={md} L={L} />
                ))}
                {Array.from({ length: 3 - row.length }, (_, i) => (
                  <View key={`pad-${i}`} style={styles.fill} />
                ))}
              </View>
            ))}
          </View>
          <View style={[styles.groupLabel, { backgroundColor: L.card }]}>
            <Text style={[styles.groupLabelText, { color: L.secondary }]}>
              {MEDAL_GROUP_LABEL[group]}
            </Text>
          </View>
        </View>
      ))}
    </View>
  );
}

/** 勋章按压态延迟,和安卓 ScrollView 判定滑动的时长相当。 */
const MEDAL_PRESS_DELAY_MS = 130;

function MedalTile({ md, L }: { md: Medal; L: MemberLook }) {
  return (
    <Pressable
      testID={`medal-${md.code}`}
      accessibilityRole="button"
      accessibilityLabel={`${md.name}，${md.status}，查看详情`}
      onPress={() => nav.open(bizPage.badge(md.code))}
      // 手指按下先等一会儿再亮按压态:滑动页面时手指扫过勋章不出现灰色热区,真点才有反馈
      unstable_pressDelay={MEDAL_PRESS_DELAY_MS}
      android_ripple={{ color: alpha(L.ink, 0.08) }}
      style={styles.tile}
    >
      <MedalImage
        code={md.code}
        level={md.level == null ? null : Math.max(1, md.level)}
        lit={md.lit}
        size={96}
      />
      <Text
        numberOfLines={1}
        style={[styles.medalName, { color: md.lit ? L.ink : L.secondary }]}
      >
        {md.name}
      </Text>
      <Text
        style={[styles.medalStatus, { color: md.lit ? L.level : L.secondary }]}
      >
        {md.status}
      </Text>
    </Pressable>
  );
}

/** 底部菜单:我的投稿、贡献流水(全部贡献记录)。 */
function MenuCard({ L }: { L: MemberLook }) {
  const rows: Array<{
    testID: string;
    label: string;
    icon: 'radio' | 'map';
    page: string;
  }> = [
    {
      testID: 'membership-tips',
      label: '我的投稿',
      icon: 'radio',
      page: bizPage.tipRecords(),
    },
    {
      testID: 'membership-units',
      label: '贡献流水',
      icon: 'map',
      page: bizPage.contributions(null),
    },
  ];
  return (
    <View style={[styles.panel, styles.menu, { backgroundColor: L.card }]}>
      {rows.map(r => (
        <Pressable
          key={r.testID}
          testID={r.testID}
          accessibilityRole="button"
          onPress={() => nav.open(r.page)}
          android_ripple={{ color: alpha(L.ink, 0.08) }}
          style={styles.menuRow}
        >
          <MemberIcon name={r.icon} look={L} />
          <Text style={[styles.menuText, { color: L.ink }]}>{r.label}</Text>
          <XhIcon name="chevron" color={L.chevron} size={14} />
        </Pressable>
      ))}
    </View>
  );
}

/** 成长规则:总积分怎么来、每一级要多少分(门槛取自 /me 的 thresholds)。 */
function RulesSheet({
  open,
  onClose,
  total,
  L,
}: {
  open: boolean;
  onClose: () => void;
  total: TrackInfo | null;
  L: MemberLook;
}) {
  const b = useBiz();
  const copy = { ...b.type.body, color: b.c.text.secondary, lineHeight: 21 };
  return (
    <XhBottomSheet
      open={open}
      onClose={onClose}
      title="成长规则"
      testID="rules-sheet"
    >
      <Text style={copy}>
        投稿情报被采纳、发布路书、坚持活跃等行为会点亮并升级对应勋章，同时累计总积分；总积分达到下列分数即升到对应的总等级，等级只升不降。
      </Text>
      {(total?.thresholds ?? []).map((th, i) => (
        <View key={th} style={styles.ruleRow}>
          <Text style={[b.type.body, styles.ruleLevel]}>
            {levelLabel(i + 1)}
          </Text>
          <Text
            style={[
              b.type.body,
              {
                color:
                  total && total.level >= i + 1 ? L.level : b.c.text.secondary,
              },
            ]}
          >
            {`${thousands(th)} 分`}
          </Text>
        </View>
      ))}
    </XhBottomSheet>
  );
}

export function chunk<T>(list: readonly T[], n: number): T[][] {
  const out: T[][] = [];
  for (let i = 0; i < list.length; i += n) {
    out.push(list.slice(i, i + n));
  }
  return out;
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  state: { minHeight: 240 },
  topBar: { height: 44, flexDirection: 'row', alignItems: 'center' },
  topLeft: {
    position: 'absolute',
    left: 10,
    top: 0,
    bottom: 0,
    justifyContent: 'center',
  },
  topTitle: {
    flex: 1,
    textAlign: 'center',
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '700',
  },
  topRight: {
    position: 'absolute',
    right: 16,
    top: 0,
    bottom: 0,
    justifyContent: 'center',
  },
  heroArt: { position: 'absolute' },
  heroArtLight: { right: 18, width: 132, height: 135.3 },
  heroArtDark: { right: 8.2, width: 151.6, height: 154.8 },
  slogan: { paddingLeft: 20, paddingTop: 14 },
  sloganLine: { marginTop: 5 },
  sloganText: {
    fontSize: 30,
    lineHeight: 35,
    fontWeight: '900',
    letterSpacing: 1,
  },
  sloganSub: { fontSize: 11, lineHeight: 16, marginTop: 2 },
  body: { paddingHorizontal: 16, marginTop: CARD_TOP - HERO_H },
  card: {
    paddingHorizontal: 16,
    paddingTop: 16,
    paddingBottom: 17,
  },
  cardTop: { flexDirection: 'row' },
  cardName: { fontSize: 18, lineHeight: 24, fontWeight: '700' },
  levelRow: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  bigNumber: {
    fontSize: 34,
    lineHeight: 40,
    fontWeight: '800',
    includeFontPadding: false,
  },
  pill: {
    fontSize: 10,
    lineHeight: 20,
    height: 20,
    paddingHorizontal: 8,
    borderRadius: 10,
    overflow: 'hidden',
    fontWeight: '600',
  },
  pointsCol: { width: 120, paddingTop: 2 },
  pointsLabel: { fontSize: 12, lineHeight: 17 },
  barRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 11,
    marginTop: 14,
    marginRight: 34,
  },
  barLabel: { fontSize: 12, lineHeight: 14, fontWeight: '700' },
  bar: { flex: 1, height: 10, borderRadius: 5, overflow: 'hidden' },
  barFill: { height: 10, borderRadius: 5 },
  gapText: { fontSize: 12, lineHeight: 17, marginTop: 10 },
  section: { fontSize: 18, lineHeight: 26, fontWeight: '700' },
  sectionGap: { marginTop: 15, marginBottom: 11 },
  panel: { borderRadius: 16 },
  actions: { paddingHorizontal: 16 },
  hair: { height: 1 },
  actionRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    paddingVertical: 16,
  },
  actionText: { flex: 1, gap: 6 },
  iconTitle: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  actionTitle: { fontSize: 14, lineHeight: 20, fontWeight: '700' },
  actionDesc: { fontSize: 12, lineHeight: 20 },
  wallHead: { flexDirection: 'row', alignItems: 'center' },
  groupBox: { paddingTop: 16, marginBottom: 12 },
  group: {
    paddingTop: 30,
    paddingBottom: 16,
    paddingHorizontal: 6,
    gap: 16,
  },
  groupLabel: {
    position: 'absolute',
    top: 0,
    alignSelf: 'center',
    width: 120,
    height: 36,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
    elevation: 3,
    shadowColor: '#000000',
    shadowOpacity: 0.16,
    shadowRadius: 4,
    shadowOffset: { width: 0, height: 1.5 },
  },
  groupLabelText: { fontSize: 16, lineHeight: 22, fontWeight: '700' },
  empty: { fontSize: 14, textAlign: 'center' },
  medalRow: { flexDirection: 'row' },
  tile: { flex: 1, alignItems: 'center', paddingVertical: 2, borderRadius: 12 },
  medalName: {
    fontSize: 14,
    lineHeight: 20,
    fontWeight: '700',
    marginTop: 8,
    textAlign: 'center',
  },
  medalStatus: { fontSize: 12, lineHeight: 17, marginTop: 4 },
  menu: { marginTop: 16, paddingVertical: 4 },
  menuRow: {
    height: 48,
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 18,
    gap: 10,
  },
  menuText: { flex: 1, fontSize: 14, lineHeight: 20 },
  ruleRow: { flexDirection: 'row', justifyContent: 'space-between' },
  ruleLevel: { fontWeight: '700' },
});
