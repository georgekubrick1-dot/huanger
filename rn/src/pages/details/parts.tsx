import React from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { alpha, useBiz } from '../../theme';
import type { PageState, Pager } from '../../api';
import { initialError, initialLoading, isEmpty } from '../../api';
import {
  ErrorState,
  NetImage,
  PagerFooter,
  Spinner,
  XhIconButton,
  XhTag,
} from '../../ui';
import type { FavoriteState } from './favorite';
import { mdBlocks, mdInline } from './shopProfile';

/*
 * 店铺、景区 / 酒店详情页共用的几块,照 Compose `DetailScreens.kt` 的私有组件:Gallery、Headline、InfoLine、SectionTitle、
 * FavoriteAction、pagedSection。颜色换成 semantic(深色下跟着变)。
 */

/** 顶部可横滑的几张图(最多 9 张,一张时 420 宽);没有图时一块浅橙底写「暂无图片」。 */
export function Gallery({
  photos,
  title,
}: {
  photos: string[];
  title: string;
}) {
  const b = useBiz();
  if (photos.length === 0) {
    return (
      <View
        testID="detail-gallery-empty"
        style={[
          styles.galleryEmpty,
          { backgroundColor: b.c.background.accentSoft },
        ]}
      >
        <Text style={b.type.hint}>暂无图片</Text>
      </View>
    );
  }
  const w = photos.length === 1 ? 420 : 280;
  return (
    <ScrollView
      testID="detail-gallery"
      horizontal
      showsHorizontalScrollIndicator={false}
      contentContainerStyle={styles.galleryRow}
    >
      {photos.slice(0, 9).map((p, i) => (
        <NetImage
          key={`${i}-${p}`}
          url={p}
          accessibilityLabel={title}
          style={[styles.photo, { width: w }]}
        />
      ))}
    </ScrollView>
  );
}

/** 标题块:名字(18 粗)、一行说明、最多 4 个标签。 */
export function Headline({
  name,
  line,
  tags,
}: {
  name: string;
  line?: string | null;
  tags: string[];
}) {
  const b = useBiz();
  return (
    <View style={styles.headline}>
      <Text style={[b.type.pageTitle, styles.bold]}>{name}</Text>
      {line?.trim() ? <Text style={b.type.caption}>{line}</Text> : null}
      {tags.length ? (
        <View style={styles.tagRow}>
          {tags.slice(0, 4).map(t => (
            <XhTag key={t} label={t} />
          ))}
        </View>
      ) : null}
    </View>
  );
}

/** 一行「标签 值」;值为空不画。 */
export function InfoLine({
  label,
  value,
}: {
  label: string;
  value: string | null | undefined;
}) {
  const b = useBiz();
  if (!value?.trim()) {
    return null;
  }
  return (
    <View style={styles.info}>
      <Text style={[b.type.hint, styles.infoLabel]}>{label}</Text>
      <Text style={[b.type.body, styles.grow]}>{value}</Text>
    </View>
  );
}

/** 分区标题:左边 4×16 圆角竖条(浅底上的品牌字色)+ 16 粗。 */
export function SectionTitle({ text }: { text: string }) {
  const b = useBiz();
  return (
    <View style={styles.section}>
      <View
        style={[styles.sectionBar, { backgroundColor: b.c.brand.onSoft }]}
      />
      <Text accessibilityRole="header" style={b.type.title}>
        {text}
      </Text>
    </View>
  );
}

/** 顶栏右边的收藏心:收藏了是品牌色,没收藏是次要文字色;请求在途不响应。 */
export function FavoriteAction({
  state,
  onToggle,
}: {
  state: FavoriteState;
  onToggle: () => void;
}) {
  const b = useBiz();
  return (
    <XhIconButton
      testID="detail-favorite"
      icon="heart"
      label={state.on ? '取消收藏' : '收藏'}
      color={state.on ? b.c.brand.primary : b.c.text.secondary}
      disabled={state.busy}
      onPress={onToggle}
    />
  );
}

/**
 * 详情页里的一段分页小列表(团购、分店):首屏转圈、出错重试、空一句话、末尾「加载更多」(点了才取,
 * 一页里同时有两段列表,不按滑到底自动取),在取 / 出错 / 到底时换成 PagerFooter。
 */
export function PagedSection<T>({
  state,
  pager,
  emptyText,
  renderItem,
  keyOf,
  testID,
}: {
  state: PageState<T>;
  pager: Pager<T>;
  emptyText: string;
  renderItem: (item: T) => React.ReactNode;
  keyOf: (item: T, index: number) => string;
  testID?: string;
}) {
  const b = useBiz();
  if (initialLoading(state)) {
    return (
      <View testID={testID} style={styles.sectionLoading}>
        <Spinner size="small" />
      </View>
    );
  }
  if (initialError(state)) {
    return (
      <View testID={testID}>
        <ErrorState
          error={state.error}
          onRetry={() => pager.retry()}
          style={styles.sectionError}
        />
      </View>
    );
  }
  if (isEmpty(state)) {
    return (
      <Text testID={testID} style={[b.type.hint, styles.sectionEmpty]}>
        {emptyText}
      </Text>
    );
  }
  const more = !state.endReached && state.error == null && !state.loading;
  return (
    <View testID={testID}>
      {state.items.map((it, i) => (
        <React.Fragment key={keyOf(it, i)}>{renderItem(it)}</React.Fragment>
      ))}
      {more ? (
        <Pressable
          testID={testID ? `${testID}-more` : undefined}
          accessibilityRole="button"
          onPress={() => pager.loadMore()}
          android_ripple={{ color: alpha(b.c.text.primary, 0.08) }}
          style={styles.more}
        >
          <Text
            style={[b.type.caption, styles.center, { color: b.c.brand.onSoft }]}
          >
            加载更多
          </Text>
        </Pressable>
      ) : (
        <PagerFooter state={state} onRetry={() => pager.retry()} />
      )}
    </View>
  );
}

/** 店铺画像:清理过的 Markdown,画标题、列表、段落和行内粗体。 */
export function ProfileMarkdown({ markdown }: { markdown: string }) {
  const b = useBiz();
  return (
    <View testID="shop-profile" style={styles.md}>
      {mdBlocks(markdown).map((blk, i) => {
        const inline = (t: string) =>
          mdInline(t).map(([s, bold], j) => (
            <Text key={j} style={bold ? styles.bold : undefined}>
              {s}
            </Text>
          ));
        switch (blk.kind) {
          case 'heading':
            return (
              <Text
                key={i}
                style={[b.type.body, styles.semibold, styles.mdHead]}
              >
                {inline(blk.text)}
              </Text>
            );
          case 'item':
            return (
              <View key={i} style={styles.mdItem}>
                <Text style={b.type.body}>{blk.marker}</Text>
                <Text style={[b.type.body, styles.grow]}>
                  {inline(blk.text)}
                </Text>
              </View>
            );
          case 'para':
            return (
              <Text key={i} style={b.type.body}>
                {inline(blk.text)}
              </Text>
            );
        }
      })}
    </View>
  );
}

const styles = StyleSheet.create({
  galleryEmpty: {
    height: 180,
    alignItems: 'center',
    justifyContent: 'center',
  },
  galleryRow: { gap: 4 },
  headline: { paddingHorizontal: 16, paddingVertical: 12, gap: 6 },
  photo: { height: 200 },
  bold: { fontWeight: '700' },
  semibold: { fontWeight: '600' },
  tagRow: { flexDirection: 'row', gap: 6 },
  info: {
    flexDirection: 'row',
    paddingHorizontal: 16,
    paddingVertical: 6,
    gap: 12,
  },
  infoLabel: { width: 56 },
  grow: { flex: 1 },
  section: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingTop: 16,
    paddingBottom: 8,
    gap: 8,
  },
  sectionBar: { width: 4, height: 16, borderRadius: 2 },
  sectionLoading: {
    height: 80,
    alignItems: 'center',
    justifyContent: 'center',
  },
  sectionError: { minHeight: 120 },
  sectionEmpty: { paddingHorizontal: 16, paddingVertical: 8 },
  more: { padding: 12 },
  center: { textAlign: 'center' },
  md: { paddingHorizontal: 16, gap: 8 },
  mdHead: { marginTop: 4 },
  mdItem: { flexDirection: 'row', gap: 6 },
});
