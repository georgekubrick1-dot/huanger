import React from 'react';
import { StyleSheet, View } from 'react-native';
import { bizApi, usePager } from '../../api';
import { bizPage, nav } from '../../nav';
import { XhPagedList, XhScreen } from '../../ui';
import { DiscoverRouteCard, useRouteCoverRefresh } from '../discover/libCards';

/** 本人路线列表：走登录态接口，包含草稿、私人路线和已发布路线。 */
export function MyRoutesPage() {
  const { pager, state } = usePager(
    (cursor, limit) => bizApi.myRoutes({ cursor, limit }),
    [],
    undefined,
    { key: 'my-routes', persist: true },
  );
  const onCoverError = useRouteCoverRefresh(pager);
  return (
    <XhScreen title="我的路线" scroll={false} testID="my-routes-page">
      <XhPagedList
        testID="my-routes-list"
        pager={pager}
        state={state}
        keyOf={r => r.id}
        contentStyle={styles.content}
        renderItem={({ item, index }) => (
          <View style={index > 0 ? styles.gap : undefined}>
            <DiscoverRouteCard
              route={item}
              onPress={() => nav.open(bizPage.route(item.id))}
              onCoverError={onCoverError}
            />
          </View>
        )}
        emptyText="还没有自己的路线"
      />
    </XhScreen>
  );
}

const styles = StyleSheet.create({
  content: { paddingHorizontal: 16, paddingTop: 12 },
  gap: { marginTop: 6 },
});
