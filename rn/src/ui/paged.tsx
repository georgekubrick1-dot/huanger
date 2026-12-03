import React, { useCallback, useRef } from 'react';
import { FlatList, StyleSheet, View } from 'react-native';
import type { ListRenderItem, StyleProp, ViewStyle } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useBiz } from '../theme';
import { isEmpty } from '../api/paging';
import type { Pager, PageState } from '../api/paging';
import { pageStatus, PagerFooter } from './states';
import type { EmptyAction } from './states';
import { XhRefreshControl } from './screen';

/** 距底还剩这么多项时就去取下一页(同 Compose `PREFETCH_DISTANCE`)。 */
export const PREFETCH_DISTANCE = 6;

type Props<T> = {
  pager: Pager<T>;
  state: PageState<T>;
  renderItem: ListRenderItem<T>;
  keyOf: (item: T, index: number) => string;
  /** 整页空态的那句话。 */
  emptyText: string;
  /** 整页空态下的一个按钮(可选)。 */
  emptyAction?: EmptyAction;
  /** 取完为空时画这个代替默认空态(仍要给 emptyText 作无障碍说明的后备)。 */
  empty?: React.ReactElement | null;
  /** 到底那一行的字;默认「没有更多了」。 */
  endText?: string;
  /** 多列(店铺卡、景区卡):通常 2,宽屏按宽度多放几列。 */
  columns?: number;
  /** 多列时一行里的排法;宽屏铺满用 space-evenly:最后一行不满时几张卡在这一行里均匀分布。 */
  rowJustify?: ViewStyle['justifyContent'];
  /** 列表上面的东西(筛选条、分区标题),随列表滚动。 */
  header?: React.ReactElement | null;
  /** 下拉刷新(默认开)。 */
  refreshable?: boolean;
  contentStyle?: StyleProp<ViewStyle>;
  /** 列表底色;默认页面底(小程序首页那种暖底的页面传自己的)。 */
  background?: string;
  testID?: string;
  /** 仅当前 Pager 存活时保留偏移，不持久化。 */
  rememberScroll?: boolean;
};

const offsets = new WeakMap<object, number>();
const listIds = new WeakMap<object, number>();
let nextListId = 0;
function listId(pager: object): number {
  if (!listIds.has(pager)) listIds.set(pager, ++nextListId);
  return listIds.get(pager)!;
}

/**
 * 分页列表,翻页语义同 Compose `PagerEffects` + `PageStatus` + `PagerFooter`:
 * 首屏转圈 / 首屏出错整页重试 / 取完为空整页空态;滑到距底 PREFETCH_DISTANCE 项内取下一页(一页太短填不满屏时也接着取);
 * 末尾一行转圈、点击重试、「没有更多了」;下拉刷新调 pager.refresh()。第一页由 usePager 在挂上时取。
 */
export function XhPagedList<T>({
  pager,
  state,
  renderItem,
  keyOf,
  emptyText,
  emptyAction,
  empty,
  endText,
  columns = 1,
  rowJustify,
  header,
  refreshable = true,
  contentStyle,
  background,
  testID = 'paged-list',
  rememberScroll = false,
}: Props<T>) {
  const list = useRef<FlatList<T>>(null);
  const restore = useRef({
    pager,
    y: rememberScroll ? offsets.get(pager) ?? 0 : 0,
    pending: true,
  });
  const userScrolled = useRef(false);
  if (restore.current.pager !== pager) {
    userScrolled.current = false;
    restore.current = {
      pager,
      y: rememberScroll ? offsets.get(pager) ?? 0 : 0,
      pending: true,
    };
  }
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const retry = useCallback(() => pager.retry(), [pager]);
  const more = useCallback(() => pager.loadMore(), [pager]);
  const status =
    empty && isEmpty(state)
      ? empty
      : pageStatus(state, emptyText, retry, emptyAction);
  const rows = Math.max(1, Math.ceil(state.items.length / columns));
  const gap = b.theme.spacing.md;
  return (
    <FlatList
      testID={testID}
      ref={list}
      onContentSizeChange={(_width, height) => {
        const target = restore.current;
        if (rememberScroll && target.pending && height >= target.y) {
          list.current?.scrollToOffset({ offset: target.y, animated: false });
          target.pending = false;
        }
      }}
      onScrollBeginDrag={() => {
        userScrolled.current = true;
      }}
      onScroll={event => {
        if (rememberScroll && !restore.current.pending) {
          offsets.set(pager, Math.max(0, event.nativeEvent.contentOffset.y));
        }
      }}
      scrollEventThrottle={16}
      data={status ? [] : (state.items as T[])}
      keyExtractor={keyOf}
      renderItem={renderItem}
      numColumns={columns}
      key={`cols-${columns}-${rememberScroll ? listId(pager) : ''}`}
      columnWrapperStyle={
        columns > 1
          ? [styles.columns, rowJustify && { justifyContent: rowJustify }]
          : undefined
      }
      ListHeaderComponent={header}
      ListEmptyComponent={status}
      ListFooterComponent={
        status ? null : (
          <PagerFooter state={state} onRetry={retry} endText={endText} />
        )
      }
      ItemSeparatorComponent={columns > 1 ? Spacer : undefined}
      onEndReached={() => {
        if (!rememberScroll || userScrolled.current) more();
      }}
      // FlatList 按可视高度算:距底 PREFETCH_DISTANCE 行(双列按行)
      onEndReachedThreshold={Math.min(
        3,
        PREFETCH_DISTANCE / Math.max(1, Math.min(rows, 10)),
      )}
      refreshControl={
        refreshable ? (
          <XhRefreshControl
            refreshing={state.refreshing}
            onRefresh={() => pager.refresh()}
          />
        ) : undefined
      }
      contentContainerStyle={[
        columns > 1 && { paddingHorizontal: b.theme.spacing.lg, gap },
        { paddingBottom: insets.bottom + b.theme.spacing.lg },
        styles.grow,
        contentStyle,
      ]}
      // flex:1:放在 flex 容器里时撑满剩余高度(Android 带下拉刷新时不写会被压成 0 高)
      style={[
        styles.fill,
        { backgroundColor: background ?? b.c.background.page },
      ]}
    />
  );
}

function Spacer() {
  return <View style={styles.spacer} />;
}

const styles = StyleSheet.create({
  grow: { flexGrow: 1 },
  fill: { flex: 1 },
  spacer: { height: 10 },
  columns: { gap: 10 },
});
