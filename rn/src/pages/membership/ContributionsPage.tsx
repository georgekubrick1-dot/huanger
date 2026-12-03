import React from 'react';
import { StyleSheet, View } from 'react-native';
import { bizApi, useLoadable, usePager } from '../../api';
import { MEMBERSHIP_CACHE, membershipLook } from '../../biz/membership';
import { useBiz } from '../../theme';
import { XhPagedList, XhScreen } from '../../ui';
import { UnitRecord } from './parts';

/**
 * 贡献记录(RN 版),照 Compose `ContributionsScreen`(`contribution-history`):`track` 不为空只看这条线;
 * 每条左边线名(会员数据取到后换成名字,取不到写 code)、生效/撤销、原因,右边分数与日期;到底「已显示全部贡献记录」。
 * 登记名 XhContributions,属性 `track`。
 */
export function ContributionsPage({ track }: { track?: string | null }) {
  const b = useBiz();
  const t = track || null;
  const info = useLoadable(() => bizApi.membership(), [], MEMBERSHIP_CACHE);
  const names = info.value.kind === 'ready' ? info.value.value : null;
  const { pager, state } = usePager(
    (cursor, limit) => bizApi.membershipUnits(t, { cursor, limit }),
    [t],
    undefined,
    { key: `units-all:${t ?? ''}` },
  );
  return (
    <XhScreen
      title={t ? '该勋章贡献记录' : '全部贡献记录'}
      scroll={false}
      testID="contributions"
    >
      <XhPagedList
        testID="units-list"
        pager={pager}
        state={state}
        keyOf={u => u.id}
        emptyText="还没有贡献记录"
        endText="已显示全部贡献记录"
        contentStyle={{ padding: b.theme.spacing.lg }}
        renderItem={({ item }) => (
          <View style={styles.item}>
            <UnitRecord
              unit={item}
              trackName={
                names
                  ? membershipLook.nameOf(names, item.trackCode)
                  : item.trackCode
              }
              background={b.c.surface.default}
            />
          </View>
        )}
      />
    </XhScreen>
  );
}

const styles = StyleSheet.create({ item: { paddingBottom: 8 } });
