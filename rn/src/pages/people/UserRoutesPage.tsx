import React from 'react';
import { StyleSheet, View } from 'react-native';
import { bizApi, usePager } from '../../api';
import { nav, bizPage } from '../../nav';
import { XhPagedList, XhScreen } from '../../ui';
import {
  DiscoverRouteCard,
  useCardFavorites,
  useRouteCoverRefresh,
} from '../discover/libCards';

/**
 * 个人主页路线区「查看更多」(登记名 XhUserRoutes,props `{ accountId, title }`):此人发布的全部公开路线,
 * 卡片和收藏心同发现页「今日路线」,分页。
 */
export function UserRoutesPage({
  accountId,
  title,
}: {
  accountId: string;
  title?: string;
}) {
  const { pager, state } = usePager(
    (cursor, limit) => bizApi.routes({ ownerId: accountId, cursor, limit }),
    [accountId],
    undefined,
    { key: `user-routes-all:${accountId}` },
  );
  const onCoverError = useRouteCoverRefresh(pager);
  const favs = useCardFavorites(
    'ROUTE',
    state.items.map(r => r.id),
  );
  return (
    <XhScreen title={title || '路线'} scroll={false} testID="user-routes-page">
      <XhPagedList
        testID="user-routes-list"
        pager={pager}
        state={state}
        keyOf={r => r.id}
        contentStyle={styles.content}
        renderItem={({ item, index }) => (
          <View style={index > 0 ? styles.gap : undefined}>
            <DiscoverRouteCard
              route={item}
              favorite={favs.of(item.id, item.title, item.coverUrl)}
              onPress={() => nav.open(bizPage.route(item.id))}
              onCoverError={onCoverError}
            />
          </View>
        )}
        emptyText="还没有公开的路线"
      />
    </XhScreen>
  );
}

const styles = StyleSheet.create({
  content: { paddingHorizontal: 16, paddingTop: 12 },
  gap: { marginTop: 6 },
});
