import React, { useMemo } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { SvgXml } from 'react-native-svg';
import { useBiz } from '../../theme';
import type { Biz } from '../../theme';
import { TabBackdrop, tabPageColor } from '../../ui/TabBackdrop';
import type { PlanCardModel, PlanFilter, PlanIcon, StatusTone } from './cards';

/*
 * 定稿「07 · 安排」(Figma DQraXcxb3jE2SSWiaMJLzy 4188:17222,375 宽 = dp,字号 px 当 sp)时间线上的几块:
 * 暖光窗影背景、概览毛玻璃卡、日期头(大号几号 +「今天 · 11月10日」)、事项卡 ScheduleCard(4188:17178)。
 * 浅色照定稿原值;深色取 semantic(同「我的」页 design.tsx 的做法)。
 */

/** 页面颜色:浅色照定稿原值,深色取 semantic。 */
export function planLook(b: Biz) {
  const c = b.c;
  const dark = b.isDark;
  return {
    dark,
    page: tabPageColor(dark),
    ink: dark ? '#E5E5E5' : '#232323',
    sub: dark ? '#C0C0C0' : '#656565',
    line: dark ? '#555555' : '#E5E5E5',
    card: dark ? '#404040' : '#FFFFFF',
    glass: dark ? 'rgba(64,64,64,0.24)' : 'rgba(255,255,255,0.24)',
    glassBorder: dark ? '#555555' : '#FFFFFF',
    accent: dark ? '#F19665' : c.brand.primary,
    successBg: dark ? '#193C2A' : '#E7F5EB',
    successFg: dark ? '#8CDDA9' : '#23854E',
    paymentBg: dark ? '#4B3329' : '#FFE8DA',
    paymentFg: dark ? '#F19665' : c.brand.primary,
    neutralBg: c.surface.neutral,
    neutralFg: c.text.secondary,
    /** 概览卡里生效的筛选那一格的底。 */
    selectedBg: dark ? 'rgba(241,150,101,0.18)' : c.background.accentSoft,
  };
}
export type PlanLook = ReturnType<typeof planLook>;

/** 整页背景:发现、安排、晃友同一张窗影图(0.6.18.4,原来安排单用一张、按高度放大裁切)。 */
export function PlanBackdrop() {
  return <TabBackdrop testID="plan-background" />;
}

// ---------- 类别图标(定稿组件原 svg,线条色换成令牌) ----------

const ICON_XML: Record<PlanIcon, (c: string) => string> = {
  bell: c =>
    `<svg width="24" height="25" viewBox="0 0 24 25" fill="none"><path d="M12 1.5V3M9.75 21.75C11.25 23.75 12.75 23.75 14.25 21.75M3.75 18.75C3.75 17.25 7.5 15.75 7.5 11.25V9C7.5 7.80653 7.97411 6.66193 8.81802 5.81802C9.66193 4.97411 10.8065 4.5 12 4.5C13.1935 4.5 14.3381 4.97411 15.182 5.81802C16.0259 6.66193 16.5 7.80653 16.5 9V11.25C16.5 15.75 20.25 17.25 20.25 18.75H3.75Z" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" stroke="${c}"/></svg>`,
  clock: c =>
    `<svg width="24" height="24" viewBox="0 0 24 24" fill="none"><path d="M12 6V12.75L15.75 15M21.75 12C21.75 14.5859 20.7228 17.0658 18.8943 18.8943C17.0658 20.7228 14.5859 21.75 12 21.75C9.41414 21.75 6.93419 20.7228 5.10571 18.8943C3.27723 17.0658 2.25 14.5859 2.25 12C2.25 9.41414 3.27723 6.93419 5.10571 5.10571C6.93419 3.27723 9.41414 2.25 12 2.25C14.5859 2.25 17.0658 3.27723 18.8943 5.10571C20.7228 6.93419 21.75 9.41414 21.75 12Z" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" stroke="${c}"/></svg>`,
  spark: c =>
    `<svg width="24" height="24" viewBox="0 0 24 24" fill="none"><path d="M12 1.5C10.5 8.25 9 10.5 1.5 12C9 13.5 10.5 15.75 12 22.5C13.5 15.75 15.75 13.5 22.5 12C15.75 10.5 13.5 8.25 12 1.5Z" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" stroke="${c}"/></svg>`,
  ticket: c =>
    `<svg width="25" height="25" viewBox="0 0 25 25" fill="none"><path d="M2.26584 7.55281L20.3926 3.02112L21.9032 8.30809C18.1267 9.06337 18.1267 12.8398 22.6584 13.5951L24.169 18.882L5.28697 23.4137L3.77641 17.3715C7.55281 15.8609 6.79753 12.8398 3.02112 12.0845L2.26584 7.55281Z" stroke-width="1.66162" stroke-linecap="round" stroke-linejoin="round" stroke="${c}"/></svg>`,
  route: c =>
    `<svg width="27" height="25" viewBox="0 0 27 25" fill="none"><path d="M18.0288 5.47512H18.0365M15.715 18.5865C11.0875 17.8152 8.77369 13.1877 4.14615 14.7302C-0.481391 16.2727 -0.481391 23.214 5.68866 23.214H21.885C27.2838 23.214 27.2838 17.044 23.4276 17.044C21.1138 17.044 20.3425 19.3577 18.0288 18.5865M18.0288 13.1877C18.0288 13.1877 13.4012 8.56014 13.4012 5.47512C13.4012 4.24782 13.8888 3.07079 14.7566 2.20295C15.6244 1.33512 16.8015 0.847579 18.0288 0.847579C19.2561 0.847579 20.4331 1.33512 21.3009 2.20295C22.1688 3.07079 22.6563 4.24782 22.6563 5.47512C22.6563 8.56014 18.0288 13.1877 18.0288 13.1877Z" stroke-width="1.69676" stroke-linecap="round" stroke-linejoin="round" stroke="${c}"/></svg>`,
};

function CategoryIcon({ name, color }: { name: PlanIcon; color: string }) {
  const xml = useMemo(() => ICON_XML[name](color), [name, color]);
  return (
    <View testID={`plan-icon-${name}`}>
      <SvgXml xml={xml} width={14} height={14} />
    </View>
  );
}

// ---------- 概览卡 ----------

/**
 * 顶上的毛玻璃概览卡(0.6.17 改成三个筛选):「X个后续安排」「X个待处理」「X个以往安排」。
 * 点一个按它筛选时间线、那一格高亮(强调色淡底 + 强调色字);再点一次取消,回到默认视图。
 */
export function PlanOverviewCard({
  items,
  active,
  onPress,
}: {
  items: Array<{ key: PlanFilter; count: number; label: string }>;
  active: PlanFilter | null;
  onPress: (f: PlanFilter) => void;
}) {
  const b = useBiz();
  const L = planLook(b);
  return (
    <View
      testID="plan-overview"
      style={[
        styles.overview,
        { backgroundColor: L.glass, borderColor: L.glassBorder },
      ]}
    >
      {items.map((it, i) => (
        <React.Fragment key={it.key}>
          {i > 0 ? (
            <View
              style={[styles.overviewDivider, { backgroundColor: L.line }]}
            />
          ) : null}
          <OverviewCell
            testID={`plan-overview-${it.key}`}
            count={it.count}
            label={it.label}
            selected={active === it.key}
            look={L}
            onPress={() => onPress(it.key)}
          />
        </React.Fragment>
      ))}
    </View>
  );
}

function OverviewCell({
  count,
  label,
  selected,
  look: L,
  onPress,
  testID,
}: {
  count: number;
  label: string;
  selected: boolean;
  look: PlanLook;
  onPress: () => void;
  testID: string;
}) {
  // 「12个后续安排」:数字放大一行,其余文字一行(数字在句中哪里由文案决定,拆不开时整句一行)
  const n = String(count);
  const at = label.indexOf(n);
  const rest =
    at >= 0 ? (label.slice(0, at) + label.slice(at + n.length)).trim() : label;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[
        styles.overviewCell,
        selected
          ? [styles.overviewSelected, { backgroundColor: L.selectedBg }]
          : null,
      ]}
    >
      <Text
        testID={`${testID}-count`}
        style={[styles.overviewValue, { color: selected ? L.accent : L.ink }]}
      >
        {at >= 0 ? n : ''}
      </Text>
      <Text
        numberOfLines={1}
        style={[styles.overviewLabel, { color: selected ? L.accent : L.sub }]}
      >
        {rest}
      </Text>
    </Pressable>
  );
}

// ---------- 日期头 ----------

/** 日期头:左边几号(28/36 Black),右边「今天 · 11月10日」;待定、已过去这类没有大数字。 */
export function PlanDayHeader({
  day,
  label,
}: {
  day: number | null;
  label: string;
}) {
  const b = useBiz();
  const L = planLook(b);
  return (
    <View
      accessibilityRole="header"
      accessibilityLabel={label}
      style={styles.dayHeader}
    >
      {day != null ? (
        <Text style={[styles.dayNumber, { color: L.ink }]}>{day}</Text>
      ) : null}
      <Text
        style={[
          day != null ? styles.dayLabel : styles.dayLabelOnly,
          { color: day != null ? L.sub : L.ink },
        ]}
      >
        {label}
      </Text>
    </View>
  );
}

// ---------- 事项卡 ----------

function toneColors(L: PlanLook, tone: StatusTone) {
  switch (tone) {
    case 'success':
      return { bg: L.successBg, fg: L.successFg };
    case 'payment':
      return { bg: L.paymentBg, fg: L.paymentFg };
    case 'neutral':
      return { bg: L.neutralBg, fg: L.neutralFg };
  }
}

/** 事项卡(ScheduleCard 4188:17178):时间列 50 宽 | 1×30 分隔 | 类别 + 状态胶囊、标题、说明。 */
export function PlanEntryCard({
  time,
  card,
  onPress,
  testID,
}: {
  time: string;
  card: PlanCardModel;
  onPress: () => void;
  testID: string;
}) {
  const b = useBiz();
  const L = planLook(b);
  const tone = card.status ? toneColors(L, card.status.tone) : null;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`${time} ${card.category} ${card.title}`}
      onPress={onPress}
      style={[styles.card, { backgroundColor: L.card }]}
    >
      <View style={styles.timeCol}>
        <Text
          testID={`${testID}-time`}
          style={[
            time.includes('\n') ? styles.timeTwoLines : styles.time,
            { color: L.ink },
          ]}
        >
          {time}
        </Text>
        {card.needsYou ? (
          <View style={[styles.dot6, { backgroundColor: L.accent }]} />
        ) : null}
      </View>
      <View style={[styles.timeDivider, { backgroundColor: L.line }]} />
      <View style={styles.content}>
        <View style={styles.firstRow}>
          <View style={styles.category}>
            <CategoryIcon name={card.icon} color={L.sub} />
            <View style={[styles.dot4, { backgroundColor: L.accent }]} />
            <Text
              numberOfLines={1}
              style={[styles.categoryText, { color: L.sub }]}
            >
              {card.category}
            </Text>
          </View>
          {card.status && tone ? (
            <View
              testID={`${testID}-status`}
              style={[styles.status, { backgroundColor: tone.bg }]}
            >
              <Text
                numberOfLines={1}
                style={[styles.statusText, { color: tone.fg }]}
              >
                {card.status.label}
              </Text>
            </View>
          ) : null}
        </View>
        <Text
          testID={`${testID}-title`}
          numberOfLines={2}
          style={[styles.title, { color: card.muted ? L.sub : L.ink }]}
        >
          {card.title}
        </Text>
        {card.desc ? (
          <Text style={[styles.desc, { color: L.sub }]}>{card.desc}</Text>
        ) : null}
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  overview: {
    height: 70,
    borderRadius: 16,
    borderWidth: 1,
    flexDirection: 'row',
    alignItems: 'center',
  },
  overviewCell: {
    flex: 1,
    alignSelf: 'stretch',
    alignItems: 'center',
    justifyContent: 'center',
    marginHorizontal: 4,
    marginVertical: 4,
    borderRadius: 12,
    paddingHorizontal: 2,
  },
  overviewSelected: { borderRadius: 12 },
  overviewDivider: { width: 1, height: 38 },
  overviewValue: { fontSize: 20, lineHeight: 28, fontWeight: '600' },
  overviewLabel: { fontSize: 13, lineHeight: 20, fontWeight: '600' },
  // 列表里卡与卡间隔 12;日期头上面多 4,分组之间就是定稿的 16
  dayHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    paddingHorizontal: 8,
    marginTop: 4,
  },
  dayNumber: { fontSize: 28, lineHeight: 36, fontWeight: '900' },
  dayLabel: { fontSize: 13, lineHeight: 20, fontWeight: '600' },
  dayLabelOnly: { fontSize: 16, lineHeight: 22, fontWeight: '600' },
  card: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    paddingVertical: 12,
    paddingHorizontal: 16,
    borderRadius: 16,
  },
  timeCol: { width: 50, flexDirection: 'row', alignItems: 'center', gap: 4 },
  time: { fontSize: 16, lineHeight: 22, fontWeight: '600' },
  timeTwoLines: { fontSize: 13, lineHeight: 18, fontWeight: '600' },
  timeDivider: { width: 1, height: 30 },
  content: { flex: 1, gap: 4 },
  firstRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  category: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    flexShrink: 1,
  },
  categoryText: {
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '600',
    flexShrink: 1,
  },
  dot4: { width: 4, height: 4, borderRadius: 2 },
  dot6: { width: 6, height: 6, borderRadius: 3 },
  status: { paddingVertical: 4, paddingHorizontal: 8, borderRadius: 999 },
  statusText: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  title: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  desc: { fontSize: 12, lineHeight: 18 },
});
