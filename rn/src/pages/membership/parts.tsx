import React from 'react';
import { StyleSheet, Text, View } from 'react-native';
import type { StyleProp, TextStyle, ViewStyle } from 'react-native';
import { scene } from '../../../vendor/xianhuang/tokens';
import type { UnitItem } from '../../api';
import { day } from '../../biz/copy';
import { membershipLook } from '../../biz/membership';
import { useBiz } from '../../theme';
import type { Biz } from '../../theme';

/*
 * 会员中心几页共用的小部件,照 Compose `MembershipScreens.kt` 底部的「小部件」(老版小程序 membership-center 的版式)。
 * Compose 的 MemberColors 对照:Accent → brand.onSoft,Muted → text.muted,Warning → status.warning.onLight;
 * 会员卡的深灰渐变和金色取 xianhuang 令牌 scene.membershipCenter(装饰色,深浅一样)。
 */

/** 会员卡的颜色(scene.membershipCenter)。 */
export const CARD = {
  ink: scene.membershipCenter.cardStart,
  mid: scene.membershipCenter.cardMiddle,
  gold: scene.membershipCenter.cardGold,
};

/** 分区标题 18/27 600。 */
export function sectionTitle(b: Biz): TextStyle {
  return { ...b.type.title, fontSize: 18, lineHeight: 27 };
}

/** 正文说明:次要色 14/21。 */
export function copyText(b: Biz): TextStyle {
  return { ...b.type.body, color: b.c.text.secondary, lineHeight: 21 };
}

/** 白卡分区(圆角 20、内边 16)。 */
export function MemberSection({
  children,
  center = false,
  style,
  testID,
}: {
  children: React.ReactNode;
  center?: boolean;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <View
      testID={testID}
      style={[
        {
          backgroundColor: b.c.surface.default,
          borderRadius: b.theme.radius.xl,
          padding: b.theme.spacing.lg,
        },
        center && styles.center,
        style,
      ]}
    >
      {children}
    </View>
  );
}

/** 一条贡献(`contribution-record`):左边线名、生效/撤销、原因,右边分数(撤销是警示色)与日期。 */
export function UnitRecord({
  unit,
  trackName,
  background,
}: {
  unit: UnitItem;
  trackName: string | null;
  background: string;
}) {
  const b = useBiz();
  const c = b.c;
  const copy = copyText(b);
  const strong: TextStyle = { ...b.type.body, fontSize: 16, fontWeight: '600' };
  return (
    <View
      testID={`unit-${unit.id}`}
      style={[
        styles.unit,
        {
          backgroundColor: background,
          borderRadius: b.theme.radius.lg,
          padding: b.theme.spacing.md,
        },
      ]}
    >
      <View style={styles.unitLeft}>
        {trackName ? <Text style={strong}>{trackName}</Text> : null}
        <Text style={copy}>{membershipLook.unitKind(unit)}</Text>
        {unit.reason.trim() ? (
          <Text numberOfLines={2} style={copy}>
            {unit.reason}
          </Text>
        ) : null}
      </View>
      <View style={styles.unitRight}>
        <Text
          style={[
            strong,
            {
              color: unit.valid ? c.brand.onSoft : c.status.warning.onLight,
            },
          ]}
        >
          {membershipLook.unitPoints(unit)}
        </Text>
        {day(unit.createdAt) ? (
          <Text style={copy}>{day(unit.createdAt)}</Text>
        ) : null}
      </View>
    </View>
  );
}

/** 进度条(本级进度):浅橙轨道上的品牌色。 */
export function ProgressBar({ value }: { value: number }) {
  const b = useBiz();
  const v = Math.max(0, Math.min(1, value));
  return (
    <View
      testID="progress"
      accessibilityRole="progressbar"
      accessibilityValue={{ min: 0, max: 100, now: Math.round(v * 100) }}
      style={[styles.track, { backgroundColor: b.c.background.accentSoft }]}
    >
      <View
        style={[
          styles.bar,
          { width: `${v * 100}%`, backgroundColor: b.c.brand.primary },
        ]}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  center: { alignItems: 'center' },
  unit: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  unitLeft: { flex: 1, gap: 4 },
  unitRight: { alignItems: 'flex-end', gap: 4 },
  track: { height: 6, borderRadius: 3, overflow: 'hidden', marginTop: 8 },
  bar: { height: 6, borderRadius: 3 },
});
