import React, { useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { bizApi, errorText, useLoadable } from '../../api';
import type { MembershipInfo } from '../../api';
import {
  MAX_FEATURED,
  MEMBERSHIP_CACHE,
  membershipLook,
} from '../../biz/membership';
import { writeCached } from '../../api/loadCache';
import type { Medal } from '../../biz/membership';
import { nav } from '../../nav';
import { useBiz } from '../../theme';
import {
  LoadableView,
  MedalImage,
  XhBottomBar,
  XhIcon,
  XhScreen,
  toast,
} from '../../ui';
import { chunk } from './MembershipPage';
import { MemberButton } from './memberButtons';
import { MemberSection, copyText, sectionTitle } from './parts';

/**
 * 管理佩戴(RN 版),照 Compose `BadgeWearScreen` + `MembershipState.setFeatured`:三列,能戴的在前、灰的不能选,
 * 按选择顺序展示、最多 3 枚;手动选过时有「恢复默认（按等级自动选）」;底部「确定」保存,成功提示「佩戴已更新」并返回。
 * 登记名 XhBadgeWear。
 */
export function BadgeWearPage() {
  const info = useLoadable(() => bizApi.membership(), [], MEMBERSHIP_CACHE);
  if (info.value.kind !== 'ready') {
    return (
      <XhScreen title="编辑徽章" testID="badge-wear" scroll={false}>
        <LoadableView value={info.value} onRetry={info.reload}>
          {() => null}
        </LoadableView>
      </XhScreen>
    );
  }
  // 先摆的是缓存时,新数据的佩戴不一样就按新的重来(表单只在开头认一次佩戴)
  return (
    <WearForm key={info.value.value.featured.join()} m={info.value.value} />
  );
}

/** 保存佩戴;codes 为 null 回到默认。超过上限不发(同 MembershipState.setFeatured)。成功返回 true。 */
export async function saveFeatured(codes: string[] | null): Promise<boolean> {
  if (codes != null && codes.length > MAX_FEATURED) {
    toast(`最多佩戴 ${MAX_FEATURED} 枚`);
    return false;
  }
  try {
    const m = await bizApi.setFeaturedBadges(codes);
    // 会员数据缓存换成新的:回会员中心、「我的」、再进这页都直接是新佩戴
    writeCached(MEMBERSHIP_CACHE.key, m, MEMBERSHIP_CACHE.persist);
    toast('佩戴已更新');
    return true;
  } catch (e) {
    toast(errorText(e));
    return false;
  }
}

function WearForm({ m }: { m: MembershipInfo }) {
  const b = useBiz();
  const c = b.c;
  const wearable = membershipLook.wearable(m);
  const [chosen, setChosen] = useState(() =>
    m.featured.filter(x => wearable.includes(x)),
  );
  const [saving, setSaving] = useState(false);
  const save = async (codes: string[] | null) => {
    if (saving) {
      return;
    }
    setSaving(true);
    const ok = await saveFeatured(codes);
    setSaving(false);
    if (ok) {
      nav.back();
    }
  };
  const copy = copyText(b);
  return (
    <XhScreen
      title="编辑徽章"
      testID="badge-wear"
      bottom={
        <XhBottomBar>
          <MemberButton
            testID="wear-save"
            label="确定"
            busy={saving}
            onPress={() => save(chosen)}
            style={styles.save}
          />
        </XhBottomBar>
      }
    >
      <Text style={copy}>
        {`最多选择 ${MAX_FEATURED} 枚展示。仅支持佩戴已激活的徽章，灰色徽章未激活。`}
      </Text>
      <MemberSection>
        <View style={styles.row}>
          <Text style={[sectionTitle(b), styles.fill]}>全部徽章</Text>
          <Text
            testID="wear-count"
            style={[b.type.body, styles.medium, { color: c.brand.onSoft }]}
          >
            {`已选 ${chosen.length}/${MAX_FEATURED}`}
          </Text>
        </View>
        <Text style={[copy, styles.hint]}>
          按选择顺序展示，再次点击可取消。
        </Text>
        {chunk(membershipLook.wearOptions(m), 3).map(row => (
          <View key={row.map(x => x.code).join()} style={styles.optionRow}>
            {row.map(md => (
              <WearOption
                key={md.code}
                md={md}
                order={chosen.indexOf(md.code) + 1}
                onPress={() =>
                  setChosen(x =>
                    membershipLook.toggle(x, md.code, MAX_FEATURED),
                  )
                }
              />
            ))}
            {Array.from({ length: 3 - row.length }, (_, i) => (
              <View key={`pad-${i}`} style={styles.fill} />
            ))}
          </View>
        ))}
      </MemberSection>
      {m.featuredManual ? (
        <MemberButton
          testID="wear-default"
          variant="text"
          chevron={false}
          label="恢复默认（按等级自动选）"
          disabled={saving}
          onPress={() => save(null)}
          style={styles.reset}
        />
      ) : null}
    </XhScreen>
  );
}

function WearOption({
  md,
  order,
  onPress,
}: {
  md: Medal;
  order: number;
  onPress: () => void;
}) {
  const b = useBiz();
  const c = b.c;
  const selected = order > 0;
  return (
    <Pressable
      testID={`wear-${md.code}`}
      accessibilityRole="checkbox"
      accessibilityLabel={
        selected ? `取消展示${md.name}` : `选择展示${md.name}`
      }
      accessibilityState={{ checked: selected, disabled: !md.lit }}
      disabled={!md.lit}
      onPress={onPress}
      style={[
        styles.option,
        {
          borderRadius: b.theme.radius.md,
          backgroundColor: selected
            ? c.background.accentSoft
            : c.background.page,
        },
        !md.lit && styles.locked,
      ]}
    >
      <MedalImage
        code={md.code}
        level={md.level == null ? null : Math.max(1, md.level)}
        lit={md.lit}
        size={56}
      />
      <Text
        numberOfLines={2}
        style={[b.type.body, styles.medium, styles.centerText, styles.name]}
      >
        {md.name}
      </Text>
      <Text style={[b.type.caption, { color: c.text.muted }]}>{md.status}</Text>
      <View style={styles.pickRow}>
        <View
          style={[
            styles.check,
            {
              backgroundColor: selected ? c.brand.primary : c.background.page,
              borderColor: selected ? c.brand.primary : c.text.muted,
            },
          ]}
        >
          {selected ? (
            <XhIcon name="check" color={c.text.inverse} size={10} />
          ) : null}
        </View>
        <Text
          style={[
            b.type.caption,
            styles.medium,
            { color: selected ? c.brand.onSoft : c.text.secondary },
          ]}
        >
          {!md.lit ? '未激活' : selected ? `已选 ${order}` : '选择'}
        </Text>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  row: { flexDirection: 'row', alignItems: 'center' },
  medium: { fontWeight: '500' },
  centerText: { textAlign: 'center' },
  hint: { marginTop: 8, marginBottom: 12 },
  optionRow: { flexDirection: 'row', gap: 8, marginBottom: 8 },
  option: {
    flex: 1,
    alignItems: 'center',
    gap: 4,
    paddingVertical: 12,
    paddingHorizontal: 4,
  },
  name: { minHeight: 36 },
  pickRow: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  check: {
    width: 14,
    height: 14,
    borderRadius: 7,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
  locked: { opacity: 0.6 },
  reset: { alignSelf: 'center' },
  save: { flex: 1 },
});
