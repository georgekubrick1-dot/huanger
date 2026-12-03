import React, { useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { bizApi, errorText, useLoadable } from '../../api';
import type { MembershipInfo, TrackInfo } from '../../api';
import { day } from '../../biz/copy';
import { MEMBERSHIP_PLACEHOLDER } from '../../biz/placeholders';
import {
  CERTIFICATIONS,
  MEMBERSHIP_CACHE,
  ROUTE_RESET_NOTE,
  isRouteLine,
  levelLabel,
  membershipLook,
} from '../../biz/membership';
import { bizPage, nav } from '../../nav';
import {
  EmptyState,
  LoadableView,
  MedalImage,
  Spinner,
  XhScreen,
} from '../../ui';
import {
  SkinProvider,
  V2Button,
  V2Tab,
  V2Tag,
  V2Text,
  useV2Skin,
  v2Radius,
  v2Space,
  v2Type,
} from '../../ui/designV2';
import { runMemberAction } from './MembershipPage';
import { UnitRecord } from './parts';

type DetailTab = 'Current' | 'History';
const DETAIL_TABS = [
  { value: 'Current' as const, label: '当前状态' },
  { value: 'History' as const, label: '历史记录' },
];

/** 勋章大图 208;图一律用 App 自带的 L1～L10(assets/membership,见 medalAssetPath)。 */
const LARGE = 208;

/**
 * 勋章详情(RN 版),照 Compose `BadgeDetailScreen`:成长线是「当前状态 | 历史记录」两页(大图、预览等级、门槛、
 * 本级进度、佩戴、等级一览左右滑预览、下一步去处 / 成长足迹、该勋章最近贡献);认证是一张卡(有效 / 未申请)。
 * 认不出的 code 是一句空态。登记名 XhBadge,属性 `code`。
 * 外观按设计库 2.0(`@xianhuang/design-rn/v2`):按钮 Button、切换 Tab(一级)、状态标签 Tag;勋章图用 App 自带的 MedalImage(本版 L1～L10),
 * 不用设计库 MedalLarge 自带的 L1～L7 图;
 * 颜色取 2.0 主题色(lightTheme / darkTheme),文字用 Figma 文字样式;设计库没有的块(进度条、等级格子)按同一套令牌画。
 */
export function BadgePage({ code }: { code: string }) {
  const { skin, c } = useV2Skin();
  const info = useLoadable(() => bizApi.membership(), [], MEMBERSHIP_CACHE);
  const title = CERTIFICATIONS.find(x => x.code === code)?.name ?? '勋章详情';
  return (
    <SkinProvider skin={skin}>
      <XhScreen
        title={title}
        testID="badge"
        background={c.bgPage}
        contentStyle={{ gap: v2Space['12'] }}
      >
        <LoadableView
          value={info.value}
          onRetry={info.reload}
          placeholder={<BadgeBody m={MEMBERSHIP_PLACEHOLDER} code={code} />}
        >
          {m => <BadgeBody m={m} code={code} />}
        </LoadableView>
      </XhScreen>
    </SkinProvider>
  );
}

function BadgeBody({ m, code }: { m: MembershipInfo; code: string }) {
  const track = m.tracks.find(t => t.code === code);
  if (track) {
    return <TrackDetail m={m} t={track} />;
  }
  if (
    membershipLook.isCertification(code) ||
    m.certifications.some(x => x.code === code)
  ) {
    return <CertDetail m={m} code={code} />;
  }
  return <EmptyState text="该勋章暂不可查看，请返回会员中心" />;
}

/** 勋章大图:一律用 App 自带的 MedalImage(medalAssetPath,L1～L10,MAX_ART_LEVEL=10),208。 */
function BadgeArt({
  code,
  level,
  lit,
  testID,
}: {
  code: string;
  level: number | null;
  lit: boolean;
  testID?: string;
}) {
  return (
    <View testID={testID}>
      <MedalImage code={code} level={level} lit={lit} size={LARGE} />
    </View>
  );
}

/** 白卡分区:2.0 卡片底、圆角 16、内边 16。 */
function Card({
  children,
  center = false,
  testID,
}: {
  children: React.ReactNode;
  center?: boolean;
  testID?: string;
}) {
  const { c } = useV2Skin();
  return (
    <View
      testID={testID}
      style={[
        styles.card,
        { backgroundColor: c.bgCard },
        center && styles.center,
      ]}
    >
      {children}
    </View>
  );
}

/** 「当前状态 | 历史记录」:设计库 Tab 一级 · 常规44。 */
function DetailTabs({
  value,
  onChange,
}: {
  value: DetailTab;
  onChange: (v: DetailTab) => void;
}) {
  return (
    <View style={styles.tabs} accessibilityRole="tablist">
      {DETAIL_TABS.map(it => (
        <View key={it.value} testID={`badge-tab-${it.value}`}>
          <V2Tab
            层级="一级"
            尺寸="常规44"
            选中={it.value === value ? '是' : '否'}
            标签文案={it.label}
            accessibilityLabel={it.label}
            onPress={() => onChange(it.value)}
          />
        </View>
      ))}
    </View>
  );
}

/** 进度条:浅橙轨道(bgTag)上的品牌色。 */
function ProgressBar({ value }: { value: number }) {
  const { c } = useV2Skin();
  const v = Math.max(0, Math.min(1, value));
  return (
    <View
      testID="progress"
      accessibilityRole="progressbar"
      accessibilityValue={{ min: 0, max: 100, now: Math.round(v * 100) }}
      style={[styles.track, { backgroundColor: c.bgTag }]}
    >
      <View
        style={[
          styles.bar,
          { width: `${v * 100}%`, backgroundColor: c.brandPrimary },
        ]}
      />
    </View>
  );
}

/** 预览等级的状态:已解锁用设计库 Tag(待付款样式:浅橙底品牌字),未解锁同尺寸的灰底。 */
function PreviewState({ text, unlocked }: { text: string; unlocked: boolean }) {
  const { c } = useV2Skin();
  if (unlocked) {
    return (
      <View testID="badge-preview-state">
        <V2Tag 类型="待付款" 状态文案={text} />
      </View>
    );
  }
  return (
    <Text
      testID="badge-preview-state"
      style={[
        v2Type('title12'),
        styles.chip,
        { backgroundColor: c.bgDisabled, color: c.textSecondary },
      ]}
    >
      {text}
    </Text>
  );
}

function TrackDetail({ m, t }: { m: MembershipInfo; t: TrackInfo }) {
  const [tab, setTab] = useState<DetailTab>('Current');
  const [preview, setPreview] = useState(
    Math.min(membershipLook.maxLevel(t), Math.max(1, t.level)),
  );
  const worn = m.featured.includes(t.code);
  if (tab === 'History') {
    return (
      <>
        <DetailTabs value={tab} onChange={setTab} />
        <Attainments t={t} />
        <Card>
          <RecentUnits code={t.code} />
        </Card>
      </>
    );
  }
  const unlocked = preview <= t.level;
  const step = membershipLook.stepProgress(t);
  const next = membershipLook.nextStep(t.code);
  const canWear = t.level > 0;
  return (
    <>
      <DetailTabs value={tab} onChange={setTab} />
      <View style={styles.hero}>
        <BadgeArt code={t.code} level={preview} lit testID="badge-art" />
        <PreviewState
          text={membershipLook.previewState(t, preview)}
          unlocked={unlocked}
        />
        <View style={styles.titleRow}>
          <V2Text variant="title18">{t.name}</V2Text>
          <V2Text variant="title18" color="brandPrimary">
            {preview === t.level
              ? membershipLook.levelText(t)
              : levelLabel(preview)}
          </V2Text>
        </View>
        {!t.active ? (
          <V2Text variant="body12" color="textTertiary">
            这条成长线已下线，历史等级保留、仍可佩戴
          </V2Text>
        ) : null}
        {isRouteLine(t.code) ? (
          <V2Text
            testID="badge-reset-note"
            variant="body12"
            color="textTertiary"
          >
            {ROUTE_RESET_NOTE}
          </V2Text>
        ) : null}
      </View>
      <Card>
        <V2Text variant="body15Medium">
          {membershipLook.nextLevelText(t)}
        </V2Text>
        {step ? (
          <>
            <ProgressBar value={step[0] / step[1]} />
            <V2Text variant="body12" color="textTertiary" style={styles.mt4}>
              {`本级进度 ${step[0]}/${step[1]}`}
            </V2Text>
          </>
        ) : null}
      </Card>
      <View style={styles.gap8}>
        <View testID="badge-wear">
          <V2Button
            类型={next ? '次要' : '主要'}
            尺寸="大"
            状态={canWear ? '可点击' : '不可点击'}
            文案={worn ? '已佩戴 · 管理佩戴' : '去佩戴'}
            onPress={canWear ? () => nav.open(bizPage.badgeWear()) : undefined}
          />
        </View>
      </View>
      <View style={styles.gap8}>
        <View style={styles.row}>
          <V2Text variant="title16" style={styles.fill}>
            等级一览
          </V2Text>
        </View>
        <ScrollView
          horizontal
          showsHorizontalScrollIndicator={false}
          contentContainerStyle={styles.levels}
        >
          {Array.from(
            { length: membershipLook.maxLevel(t) },
            (_, i) => i + 1,
          ).map(lv => (
            <LevelChip
              key={lv}
              t={t}
              lv={lv}
              selected={lv === preview}
              onPress={() => setPreview(lv)}
            />
          ))}
        </ScrollView>
      </View>
      {next ? (
        <View testID="badge-next">
          <V2Button
            类型="主要"
            尺寸="大"
            状态="可点击"
            文案={next.label}
            onPress={() =>
              'tip' in next
                ? nav.open(bizPage.tipCompose(next.tip))
                : runMemberAction(next.action)
            }
          />
        </View>
      ) : null}
    </>
  );
}

/**
 * 等级一览的一格(`achievement-level`):设计库没有这个组件,按 2.0 令牌画——卡片底、圆角 12,
 * 选中是浅橙底(bgTag)+ 品牌色描边。格子里 44 的小勋章设计库也没有(小图只有 24 且只有点亮态),用 App 自带的图。
 */
function LevelChip({
  t,
  lv,
  selected,
  onPress,
}: {
  t: TrackInfo;
  lv: number;
  selected: boolean;
  onPress: () => void;
}) {
  const { c } = useV2Skin();
  const unlocked = lv <= t.level;
  return (
    <Pressable
      testID={`badge-level-${lv}`}
      accessibilityRole="button"
      accessibilityLabel={`预览等级${lv}`}
      accessibilityState={{ selected }}
      onPress={onPress}
      style={[
        styles.levelChip,
        {
          backgroundColor: selected ? c.bgTag : c.bgCard,
          borderColor: selected ? c.brandPrimary : c.bgCard,
        },
      ]}
    >
      <MedalImage code={t.code} level={lv} lit={unlocked} size={44} />
      <V2Text variant="title13">{levelLabel(lv)}</V2Text>
      <V2Text
        variant="body11"
        color={unlocked ? 'brandPrimary' : 'textTertiary'}
      >
        {lv === t.level ? '当前' : unlocked ? '已解锁' : '未解锁'}
      </V2Text>
    </Pressable>
  );
}

/** 历史记录:已达成的等级(按门槛与最近升级时间推)。 */
function Attainments({ t }: { t: TrackInfo }) {
  const { c } = useV2Skin();
  const q = membershipLook.quantity(t.code);
  const levels = Array.from(
    { length: Math.max(0, t.level) },
    (_, i) => t.level - i,
  );
  return (
    <Card testID="badge-attainments">
      <View style={styles.row}>
        <V2Text variant="title16" style={styles.fill}>
          成长足迹
        </V2Text>
        <V2Text variant="body12" color="textTertiary">
          {`${t.level} 个等级已达成`}
        </V2Text>
      </View>
      {t.level <= 0 ? (
        <V2Text color="textSecondary" style={styles.mt12}>
          还没有等级达成记录，每一次贡献都值得期待
        </V2Text>
      ) : null}
      {levels.map(lv => {
        const th = membershipLook.threshold(t, lv);
        const at = lv === t.level ? day(t.maxLevelAt) : null;
        return (
          <View key={lv}>
            <View
              style={[
                styles.hair,
                styles.mt16,
                { backgroundColor: c.borderDefault },
              ]}
            />
            <View style={[styles.attain, styles.mt16]}>
              <View style={[styles.attainArt, { backgroundColor: c.bgTag }]}>
                <MedalImage code={t.code} level={lv} lit size={52} />
              </View>
              <View style={[styles.fill, styles.gap4]}>
                <View style={[styles.row, styles.gap8]}>
                  <V2Text variant="title14">{`${t.name} ${levelLabel(
                    lv,
                  )}`}</V2Text>
                  {lv === t.level ? (
                    <V2Tag 类型="待付款" 状态文案="当前" />
                  ) : null}
                </View>
                {th != null ? (
                  <V2Text color="textSecondary">{`等级要求：累计 ${th} ${q.unit}${q.subject}`}</V2Text>
                ) : null}
                {at ? (
                  <V2Text color="textSecondary">{`达成：${at}`}</V2Text>
                ) : null}
              </View>
            </View>
          </View>
        );
      })}
    </Card>
  );
}

/** 「该勋章最近贡献」:取一页的前 5 条,右上「全部」进完整列表。 */
function RecentUnits({ code }: { code: string }) {
  const { c } = useV2Skin();
  const recent = useLoadable(
    () => bizApi.membershipUnits(code, { limit: 5 }).then(p => p.items),
    [code],
    { key: `units:${code}` },
  );
  return (
    <View style={styles.gap8}>
      <View style={styles.row}>
        <V2Text variant="title16" style={styles.fill}>
          该勋章最近贡献
        </V2Text>
        <View testID="badge-units-all">
          <V2Button
            类型="文字"
            尺寸="小"
            状态="可点击"
            文案="全部"
            accessibilityLabel="查看该勋章全部贡献记录"
            onPress={() => nav.open(bizPage.contributions(code))}
          />
        </View>
      </View>
      {recent.value.kind === 'loading' ? (
        <View style={styles.recentLoading}>
          <Spinner size="small" />
        </View>
      ) : recent.value.kind === 'failed' ? (
        <V2Text color="textSecondary">{errorText(recent.value.error)}</V2Text>
      ) : recent.value.value.length === 0 ? (
        <V2Text color="textSecondary">还没有贡献记录</V2Text>
      ) : (
        recent.value.value.map(u => (
          <UnitRecord
            key={u.id}
            unit={u}
            trackName={null}
            background={c.bgPage}
          />
        ))
      )}
    </View>
  );
}

function CertDetail({ m, code }: { m: MembershipInfo; code: string }) {
  const cert =
    m.certifications.find(x => x.code === code) ??
    CERTIFICATIONS.find(x => x.code === code)!;
  const valid = m.certifications.some(x => x.code === code);
  return (
    <Card center testID="badge-cert">
      <BadgeArt code={code} level={null} lit={valid} />
      <V2Text variant="title18" style={styles.mt8}>
        {cert.name}
      </V2Text>
      <V2Text variant="body15Medium" color="brandPrimary">
        {valid ? '有效认证' : '未申请'}
      </V2Text>
      <V2Text color="textSecondary" style={styles.mt8}>
        认证独立审核，不累计成长分。
      </V2Text>
      {valid ? (
        <View testID="badge-wear" style={[styles.mt12, styles.stretch]}>
          <V2Button
            类型="主要"
            尺寸="大"
            状态="可点击"
            文案={m.featured.includes(code) ? '已佩戴 · 管理佩戴' : '管理佩戴'}
            onPress={() => nav.open(bizPage.badgeWear())}
          />
        </View>
      ) : (
        <V2Text
          variant="body12"
          color="textTertiary"
          style={[styles.mt8, styles.centerText]}
        >
          认证由运营审核开通，暂不支持在 App 里申请。
        </V2Text>
      )}
    </Card>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  row: { flexDirection: 'row', alignItems: 'center' },
  center: { alignItems: 'center' },
  gap4: { gap: 4 },
  gap8: { gap: 8 },
  mt4: { marginTop: 4 },
  mt8: { marginTop: 8 },
  mt12: { marginTop: 12 },
  mt16: { marginTop: 16 },
  centerText: { textAlign: 'center' },
  stretch: { alignSelf: 'stretch' },
  card: { borderRadius: v2Radius['16'], padding: v2Space['16'] },
  tabs: { flexDirection: 'row', gap: v2Space['8'] },
  hero: { alignItems: 'center', gap: 8, paddingVertical: 4 },
  chip: {
    borderRadius: v2Radius['999'],
    overflow: 'hidden',
    paddingHorizontal: 8,
    paddingVertical: 4,
  },
  titleRow: { flexDirection: 'row', alignItems: 'flex-end', gap: 8 },
  track: { height: 6, borderRadius: 3, overflow: 'hidden', marginTop: 8 },
  bar: { height: 6, borderRadius: 3 },
  levels: { gap: 8, paddingVertical: 4 },
  levelChip: {
    width: 76,
    borderWidth: 1,
    borderRadius: v2Radius['12'],
    alignItems: 'center',
    gap: 4,
    paddingVertical: 8,
    paddingHorizontal: 4,
  },
  hair: { height: StyleSheet.hairlineWidth },
  attain: { flexDirection: 'row', gap: 12 },
  attainArt: {
    width: 56,
    height: 56,
    borderRadius: v2Radius['12'],
    alignItems: 'center',
    justifyContent: 'center',
  },
  recentLoading: { height: 72, alignItems: 'center', justifyContent: 'center' },
});
