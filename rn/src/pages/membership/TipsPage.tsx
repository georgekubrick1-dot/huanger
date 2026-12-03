import React, { useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import Svg, {
  Defs,
  LinearGradient,
  Rect,
  Stop,
  SvgXml,
} from 'react-native-svg';
import { bizApi, TIP_KINDS, useLoadable, usePager } from '../../api';
import type { TipItem, TipKind } from '../../api';
import { day } from '../../biz/copy';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import { LoadableView, XhIcon, XhPagedList, XhScreen, XhTag } from '../../ui';
import type { TagTone } from '../../ui';
import { TRACK_ART } from './tipArt';
import { tipForms, tipLabel } from './tipForms';
import { TipDetailContent } from './TipDetailContent';
import { isTestTip, tipTitle } from './tipPresentation';

/** 三条投稿线的展示(小程序 intelligence-station/model.ts 的 TRACKS):编号、插画、底色。 */
const TRACK_LOOK: Record<
  TipKind,
  {
    number: string;
    title: string;
    description: string;
    hint: string;
    tone: 'warm' | 'green' | 'purple';
  }
> = {
  Dining: {
    number: '01',
    title: '推荐宝藏店铺',
    description: '把私藏的好味道，分享给同城的人',
    hint: '一家店 · 一次真实体验',
    tone: 'warm',
  },
  Fun: {
    number: '02',
    title: '推荐好玩去处',
    description: '发现城市的另一面，让周末有新去处',
    hint: '一个去处 · 一种新玩法',
    tone: 'green',
  },
  Photo: {
    number: '03',
    title: '分享我的机位',
    description: '留下你的拍摄坐标，让美好被更多人看见',
    hint: '一个机位 · 一张城市灵感',
    tone: 'purple',
  },
};

/** 入口卡左边渐变的起色(115° 从这色到卡片底色 75%),同小程序 intel-entry--warm/green/purple。 */
function toneStart(
  b: ReturnType<typeof useBiz>,
  tone: 'warm' | 'green' | 'purple',
) {
  if (tone === 'warm') {
    return b.c.background.accentSoft;
  }
  if (tone === 'purple') {
    return b.c.background.imaginationSoft;
  }
  return b.isDark ? '#2B3524' : '#EAF5EE';
}

/**
 * 情报站(RN 版),视觉照线上小程序情报站首页(`account/history` 的 intelligence-station):
 * 页眉「城市发现 · 真实体验 / 你的私藏，值得被发现。」、三张带插画和编号的投稿入口卡、「我的报料记录」、计分说明。
 * 功能沿用 huanger 原有的投稿(原型无投稿,不增不删)。登记名 XhTips。
 */
export function TipsPage() {
  const b = useBiz();
  const c = b.c;
  return (
    <XhScreen title="情报站" testID="tips">
      <View testID="tips-intro" style={styles.intro}>
        <View style={styles.eyebrow}>
          <View style={[styles.dot, { backgroundColor: c.brand.primary }]} />
          <Text style={[b.type.caption, { color: c.text.muted }]}>
            城市发现 · 真实体验
          </Text>
        </View>
        <Text style={[styles.display, { color: c.text.primary }]}>
          你的私藏，
        </Text>
        <Text style={[styles.display, { color: c.brand.primary }]}>
          值得被发现。
        </Text>
        <Text style={[styles.subtitle, { color: c.text.secondary }]}>
          分享你的发现，帮助更多人探索这座城市
        </Text>
      </View>
      {TIP_KINDS.map(k => (
        <KindCard key={k.kind} kind={k.kind} />
      ))}
      <Pressable
        testID="tips-records"
        accessibilityRole="button"
        onPress={() => nav.open(bizPage.tipRecords())}
        style={styles.recordsLink}
      >
        <XhIcon name="clock" color={c.text.secondary} size={18} />
        <Text style={[styles.assist, { color: c.text.secondary }]}>
          我的报料记录
        </Text>
        <XhIcon name="chevron" color={c.text.secondary} size={14} />
      </Pressable>
      <Text style={[styles.footnote, styles.center, { color: c.text.muted }]}>
        投稿经审核并采纳到正式地点后，才会评估贡献；同一正式地点不会重复计分。
      </Text>
    </XhScreen>
  );
}

/** 投稿入口卡:左 72 插画(左下角淡编号)、名称 / 标题 / 一句话 / 提示、右箭头;底色 115° 渐变。 */
function KindCard({ kind }: { kind: TipKind }) {
  const b = useBiz();
  const c = b.c;
  const k = TIP_KINDS.find(x => x.kind === kind)!;
  const look = TRACK_LOOK[kind];
  return (
    <Pressable
      testID={`tips-new-${kind}`}
      accessibilityRole="button"
      accessibilityLabel={look.title}
      onPress={() => nav.open(bizPage.tipCompose(kind))}
      style={({ pressed }) => [
        styles.entry,
        { backgroundColor: c.surface.default },
        pressed && styles.pressed,
      ]}
    >
      <Svg style={StyleSheet.absoluteFill} preserveAspectRatio="none">
        <Defs>
          <LinearGradient id={`tone-${kind}`} x1="0" y1="0.2" x2="1" y2="0.8">
            <Stop offset="0" stopColor={toneStart(b, look.tone)} />
            <Stop offset="0.75" stopColor={c.surface.default} />
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill={`url(#tone-${kind})`} />
      </Svg>
      <View style={styles.art}>
        <SvgXml xml={TRACK_ART[kind]} width={56} height={56} />
        <Text style={[styles.artNumber, { color: c.text.muted }]}>
          {look.number}
        </Text>
      </View>
      <View style={styles.fill}>
        <Text style={[b.type.caption, { color: c.text.secondary }]}>
          {k.label}
        </Text>
        <Text style={[styles.entryTitle, { color: c.text.primary }]}>
          {look.title}
        </Text>
        <Text style={[styles.entryCopy, { color: c.text.secondary }]}>
          {look.description}
        </Text>
        <Text style={[styles.entryHint, { color: c.text.muted }]}>
          {look.hint}
        </Text>
      </View>
      <XhIcon name="chevron" color={c.text.muted} size={16} />
    </Pressable>
  );
}

/**
 * 我的报料记录(登记名 XhTipRecords),照小程序 panel=records:标题、一句说明、按投稿线筛选
 * (全部 / 干饭雷达 / 乐子侦探 / 机位猎手)、每条一张白卡(标题 + 箭头、状态、计分说明、运营说明、时间)、分页。
 */
export function TipRecordsPage() {
  const b = useBiz();
  const c = b.c;
  const [kind, setKind] = useState<TipKind | null>(null);
  const { pager, state } = usePager(
    (cursor, limit) => bizApi.myTips(kind, { cursor, limit }),
    [kind],
    undefined,
    { key: `my-tips:${kind ?? 'all'}` },
  );
  const header = (
    <View style={styles.recordsHead}>
      <Text style={[b.type.caption, { color: c.text.secondary }]}>
        这里包含待审核、已采纳和驳回记录，计分结果以每条记录展示为准。
      </Text>
      <View style={styles.chips}>
        <FilterChip
          testID="tips-kind-all"
          label="全部"
          on={kind == null}
          onPress={() => setKind(null)}
        />
        {TIP_KINDS.map(k => (
          <FilterChip
            key={k.kind}
            testID={`tips-kind-${k.kind}`}
            label={k.label}
            on={kind === k.kind}
            onPress={() => setKind(k.kind)}
          />
        ))}
      </View>
    </View>
  );
  return (
    <XhScreen title="我的报料记录" scroll={false} testID="tip-records">
      <XhPagedList
        testID="tips-list"
        pager={pager}
        state={state}
        header={header}
        keyOf={t => t.id}
        emptyText="还没有这类报料，分享你的第一个发现吧。"
        contentStyle={{ padding: b.theme.spacing.lg }}
        renderItem={({ item }) => <RecordRow tip={item} />}
      />
    </XhScreen>
  );
}

function FilterChip({
  label,
  on,
  onPress,
  testID,
}: {
  label: string;
  on: boolean;
  onPress: () => void;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityState={{ selected: on }}
      onPress={onPress}
      style={[
        styles.chip,
        {
          backgroundColor: on ? c.background.accentSoft : c.surface.default,
        },
      ]}
    >
      <Text
        style={[
          b.type.caption,
          { color: on ? c.brand.primary : c.text.secondary },
        ]}
      >
        {label}
      </Text>
    </Pressable>
  );
}

/** 一条报料记录:标题(投稿线的标题或店名)+ 箭头、橙色状态、计分说明、运营说明、提交时间。 */
function RecordRow({ tip }: { tip: TipItem }) {
  const b = useBiz();
  const c = b.c;
  const title = isTestTip(tip)
    ? tipTitle(tip)
    : tip.name ?? (tip.kind ? TRACK_LOOK[tip.kind].title : '报料');
  return (
    <Pressable
      testID={`tip-${tip.id}`}
      accessibilityRole="button"
      onPress={() => nav.open(bizPage.tip(tip.id))}
      style={({ pressed }) => [
        styles.panel,
        { backgroundColor: c.surface.default },
        pressed && styles.pressed,
      ]}
    >
      <View style={styles.rowHead}>
        <Text
          numberOfLines={1}
          style={[styles.sectionTitle, styles.fill, { color: c.text.primary }]}
        >
          {title}
        </Text>
        <XhIcon name="chevron" color={c.text.muted} size={14} />
      </View>
      <View style={styles.statusLine}>
        <StatusTag status={tip.status} />
        {tip.kind ? (
          <Text style={[b.type.caption, { color: c.text.muted }]}>
            {tipLabel(tip.kind)}
          </Text>
        ) : null}
      </View>
      <Text style={[b.type.caption, { color: c.text.secondary }]}>
        {tipForms.statusHint(tip)}
      </Text>
      {tip.reviewNote?.trim() ? (
        <Text style={[b.type.caption, { color: c.text.secondary }]}>
          {tip.reviewNote}
        </Text>
      ) : null}
      {day(tip.createdAt) ? (
        <Text style={[styles.footnote, { color: c.text.muted }]}>
          {day(tip.createdAt)}
        </Text>
      ) : null}
    </Pressable>
  );
}

/** 状态标签:采纳绿、未通过和重复灰、审核中浅橙(同 Compose `StatusTag`)。 */
export function statusTone(status: string): TagTone {
  if (status === 'ADOPTED') {
    return 'success';
  }
  return status === 'REJECTED' || status === 'DUPLICATE' ? 'neutral' : 'accent';
}

function StatusTag({ status }: { status: string }) {
  return (
    <XhTag
      testID="tip-status"
      label={tipForms.statusLabel(status)}
      tone={statusTone(status)}
    />
  );
}

/** 报料详情:投稿内容、一次审核结果与必要操作;布局见 TipDetailContent。 */
export function TipDetailPage({ id }: { id: string }) {
  const tip = useLoadable(() => bizApi.tip(id), [id], {
    key: `tip:${id}`,
  });
  return (
    <XhScreen title="报料详情" testID="tip-detail">
      <LoadableView value={tip.value} onRetry={tip.reload}>
        {t => <TipDetailContent tip={t} onRefresh={tip.reload} />}
      </LoadableView>
    </XhScreen>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  center: { textAlign: 'center' },
  pressed: { opacity: 0.85 },
  intro: { paddingTop: 8, paddingBottom: 20 },
  eyebrow: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  dot: { width: 4, height: 4, borderRadius: 2 },
  display: { fontSize: 28, lineHeight: 38, fontWeight: '700' },
  subtitle: { marginTop: 8, fontSize: 14, lineHeight: 24 },
  entry: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    paddingVertical: 16,
    paddingHorizontal: 12,
    borderRadius: 16,
    overflow: 'hidden',
  },
  art: { width: 56, height: 56 },
  artNumber: {
    position: 'absolute',
    left: 0,
    bottom: -8,
    fontSize: 12,
    lineHeight: 18,
    opacity: 0.5,
  },
  entryTitle: {
    marginVertical: 4,
    fontSize: 18,
    lineHeight: 26,
    fontWeight: '600',
  },
  entryCopy: { fontSize: 12, lineHeight: 19 },
  entryHint: { marginTop: 8, fontSize: 12, lineHeight: 18 },
  recordsLink: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
    minHeight: 44,
    padding: 8,
  },
  assist: { fontSize: 14, lineHeight: 22, fontWeight: '500' },
  footnote: { marginTop: 8, fontSize: 12, lineHeight: 19 },
  recordsHead: { gap: 8, paddingBottom: 4 },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  chip: {
    minHeight: 32,
    paddingVertical: 4,
    paddingHorizontal: 12,
    borderRadius: 999,
    justifyContent: 'center',
  },
  panel: { marginTop: 12, padding: 16, borderRadius: 16, gap: 4 },
  rowHead: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  sectionTitle: { fontSize: 18, lineHeight: 26, fontWeight: '600' },
  statusLine: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: 4,
  },
});
