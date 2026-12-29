import React, { useState } from 'react';
import { Share, ScrollView, StyleSheet, Text, View } from 'react-native';
import { useBiz } from '../../theme';
import { bizApi, useLoadable, usePager, SPOT_TYPE_LABEL } from '../../api';
import type {
  CheckinSpot,
  CurationItem,
  DealItem,
  GeoPoint,
  ShopItem,
  SpotInfo,
  SpotItem,
  SpotType,
} from '../../api';
import { bizPage, nav, DEFAULT_CITY } from '../../nav';
import * as copy from '../../biz/copy';
import { spotShareText } from '../../biz/shareLink';
import {
  EmptyState,
  LoadableView,
  NetImage,
  SpotCard,
  XhCard,
  XhChip,
  XhIcon,
  XhIconButton,
  XhPagedList,
  XhScreen,
  XhTopBar,
  toast,
  useMini,
} from '../../ui';
import type { Mini, XhIconName } from '../../ui';
import { useFavorite } from './favorite';
import { FavoriteAction, PagedSection } from './parts';
import { DealRow } from './ShopDetailPage';
import { Tag } from '../../../vendor/xianhuang/design-rn/src';
import {
  Gradient,
  MiniDetailCard,
  MiniSectionTitle,
  MiniTag,
} from './miniParts';
import { TreasureShopCard } from '../../ui/TreasureShopCard';
import { miniShop } from '../discover/miniModels';

const SPOT_TYPES: SpotType[] = ['Scenic', 'Hotel'];

/**
 * 景区 / 酒店详情(登记名 XhSpotDetail,props `{ type: 'Scenic' | 'Hotel', id }`),照线上小程序
 * `subpackages/scenic/detail`:顶栏名字(没取到写「景区详情」「酒店详情」);220 高封面(下半压暗);摘要卡上移 12
 * 叠在图上:名字 22、地址、右上评分块(只有星和分数,不写「评分」二字)、标签、两列信息格(开放时间整行、参考票价警示色、预约、电话);
 * 有入园须知(huanger 的预约说明)时画小程序的「入园公告与须知」卡;介绍。收藏心留在顶栏。
 * 小程序的天气、官方旅拍、服务设施原型没有,不画。酒店同一套样子。
 */
export function SpotDetailPage({ type, id }: { type: SpotType; id: string }) {
  const m = useMini();
  const { value, reload } = useLoadable(
    () => bizApi.spot(type, id),
    [type, id],
    { key: `spot:${type}:${id}` },
  );
  const fav = useFavorite(type === 'Hotel' ? 'HOTEL' : 'SCENIC', id);
  const ready = value.kind === 'ready' ? value.value : null;
  const label = SPOT_TYPE_LABEL[type];
  // 只有景区带链接分享(/open/scenic/<id>);酒店不分享
  const shareText = ready ? spotShareText(ready.spot) : null;
  return (
    <View
      testID="spot-detail"
      style={[styles.page, { backgroundColor: m.color.page }]}
    >
      <XhTopBar
        title={ready?.spot.name ?? `${label}详情`}
        background={m.color.page}
        right={
          <View style={styles.topActions}>
            {shareText ? (
              <XhIconButton
                testID="spot-share"
                icon="share"
                label="分享"
                onPress={() =>
                  Share.share({ message: shareText }).catch(() =>
                    toast('暂时无法分享'),
                  )
                }
              />
            ) : null}
            <FavoriteAction
              state={fav.state}
              onToggle={() =>
                fav.toggle(ready?.spot.name, ready?.spot.coverUrl)
              }
            />
          </View>
        }
      />
      <View style={styles.fill}>
        <LoadableView value={value} onRetry={reload}>
          {d => (
            <SpotBody
              d={d}
              label={label}
              m={m}
              extras={type === 'Scenic' ? <ScenicExtras d={d} id={id} /> : null}
            />
          )}
        </LoadableView>
      </View>
    </View>
  );
}

/** 打卡点种类的中文标签。 */
const CHECKIN_KIND: Readonly<Record<CheckinSpot['kind'], string>> = {
  checkin: '打卡',
  sight: '看点',
  photo: '拍照',
};

/** 两点直线距离(米,球面近似);打卡点离景区中心多远,App 端算。 */
export function metersBetween(a: GeoPoint, b: GeoPoint): number {
  const rad = Math.PI / 180;
  const dLat = (b.lat - a.lat) * rad;
  const dLng = (b.lng - a.lng) * rad;
  const h =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(a.lat * rad) * Math.cos(b.lat * rad) * Math.sin(dLng / 2) ** 2;
  return 2 * 6371000 * Math.asin(Math.min(1, Math.sqrt(h)));
}

/**
 * 景区详情在「介绍」后多两个分区(ADR 0061,原型 scenic-checkin/打卡点原型.html):
 * 「打卡点」一个点位一行(序号、名称 + 种类 + 提示、离景区中心的距离),没有点位时显示空态;
 * 「门票团购」复用店铺详情的团购行,没有时显示空态。只做信息展示,不做签到。
 */
function ScenicExtras({ d, id }: { d: SpotInfo; id: string }) {
  const m = useMini();
  const deals = usePager<DealItem>(
    (cursor, limit) => bizApi.spotDeals('Scenic', id, { cursor, limit }),
    [id],
    10,
  );
  const center = d.location;
  return (
    <>
      <View testID="spot-checkins" style={styles.spotSection}>
        <MiniSectionTitle
          text="打卡点"
          note={d.checkins.length ? `${d.checkins.length} 个` : null}
        />
        {d.checkins.length ? (
          <View style={styles.checkinList}>
            {d.checkins.map((c, i) => {
              const far =
                center && c.location
                  ? copy.distance(metersBetween(center, c.location))
                  : null;
              return (
                <MiniDetailCard
                  key={c.name}
                  plain
                  testID={`spot-checkin-${i}`}
                  style={styles.checkinRow}
                >
                  <View
                    style={[
                      styles.checkinNo,
                      { backgroundColor: m.color.accentSoft },
                    ]}
                  >
                    <Text
                      style={[
                        styles.checkinNoText,
                        { color: m.color.accentInk },
                      ]}
                    >
                      {i + 1}
                    </Text>
                  </View>
                  <View style={styles.grow}>
                    <View style={styles.checkinHead}>
                      <Text
                        numberOfLines={1}
                        style={[styles.checkinName, { color: m.color.text }]}
                      >
                        {c.name}
                      </Text>
                      <MiniTag label={CHECKIN_KIND[c.kind]} />
                    </View>
                    {c.tip ? (
                      <Text
                        style={[
                          styles.checkinTip,
                          { color: m.color.secondary },
                        ]}
                      >
                        {c.tip}
                      </Text>
                    ) : null}
                  </View>
                  {far ? (
                    <Text style={[styles.caption, { color: m.color.muted }]}>
                      {far}
                    </Text>
                  ) : null}
                </MiniDetailCard>
              );
            })}
          </View>
        ) : (
          <EmptyState
            text="这个景区还没有整理打卡点"
            style={styles.checkinEmpty}
          />
        )}
      </View>
      <View style={styles.spotSection}>
        <MiniSectionTitle
          text="门票团购"
          note={
            deals.state.total != null && deals.state.total > 0
              ? `${deals.state.total} 个`
              : null
          }
        />
        <PagedSection
          testID="spot-deals"
          state={deals.state}
          pager={deals.pager}
          emptyText="暂无门票团购"
          keyOf={(x, i) => `${x.id}-${i}`}
          renderItem={x => <DealRow deal={x} />}
        />
      </View>
    </>
  );
}

function SpotBody({
  d,
  label,
  m,
  extras,
}: {
  d: SpotInfo;
  label: string;
  m: Mini;
  /** 景区才有的打卡点、门票团购分区,插在「介绍」后面。 */
  extras?: React.ReactNode;
}) {
  const whiteText = m.isDark ? m.color.text : undefined;
  const s = d.spot;
  const rating = copy.rating(s.rating);
  const cover = s.coverUrl ?? d.photos[0] ?? null;
  const photos = d.photos.filter(p => p !== cover);
  const ticket = d.ticketNote ?? (s.isFree === true ? '免费' : null);
  const kicker = [s.level, s.category, s.district]
    .filter(x => x?.trim())
    .join(' · ');
  const tags = [label, ...d.tags].filter((t, i, a) => a.indexOf(t) === i);
  const facts: {
    key: string;
    icon: XhIconName;
    label: string;
    value: string;
    wide?: boolean;
    price?: boolean;
  }[] = [];
  if (d.openingHours?.trim()) {
    facts.push({
      key: 'open',
      icon: 'clock',
      label: '开放时间',
      value: d.openingHours,
      wide: true,
    });
  }
  if (ticket?.trim()) {
    facts.push({
      key: 'ticket',
      icon: 'ticket',
      label: '参考票价',
      value: ticket,
      price: true,
    });
  }
  if (d.tel?.trim()) {
    facts.push({ key: 'tel', icon: 'chat', label: '联系电话', value: d.tel });
  }
  return (
    <ScrollView
      testID="spot-detail-scroll"
      contentContainerStyle={styles.spotContent}
    >
      <View
        testID="spot-hero"
        style={[styles.spotHero, { backgroundColor: m.color.accentSoft }]}
      >
        {cover ? (
          <NetImage
            url={cover}
            accessibilityLabel={s.name}
            style={StyleSheet.absoluteFill}
          />
        ) : (
          <View style={styles.heroEmpty}>
            <Text style={[styles.caption, { color: m.color.muted }]}>
              暂无图片
            </Text>
          </View>
        )}
        <Gradient
          id="spotHeroShade"
          stops={[
            [0, 'rgba(63, 63, 63, 0)'],
            [0.48, 'rgba(63, 63, 63, 0)'],
            [1, m.color.scrim],
          ]}
        />
      </View>
      <View
        testID="spot-summary"
        style={[
          styles.summary,
          {
            backgroundColor: m.color.surface,
            borderColor: m.color.borderInverse,
          },
        ]}
      >
        <View style={styles.summaryHead}>
          <View style={styles.grow}>
            <Text style={[styles.spotName, { color: m.color.text }]}>
              {s.name}
            </Text>
            {s.address?.trim() || kicker ? (
              <View style={styles.location}>
                <View style={styles.locationIcon}>
                  <XhIcon name="location" size={14} color={m.color.secondary} />
                </View>
                <Text
                  style={[
                    styles.locationText,
                    { color: whiteText ?? m.color.secondary },
                  ]}
                >
                  {s.address?.trim() ? s.address : kicker}
                </Text>
              </View>
            ) : null}
          </View>
          {rating ? (
            <View
              testID="spot-score"
              style={[
                styles.score,
                {
                  backgroundColor: m.color.accentSoft,
                  borderColor: m.color.warningBorder,
                },
              ]}
            >
              <XhIcon
                name="star"
                size={13}
                color={m.color.accentInk}
                fill={m.color.accentInk}
              />
              <Text
                style={[
                  styles.scoreValue,
                  { color: whiteText ?? m.color.accentInk },
                ]}
              >
                {rating}
              </Text>
            </View>
          ) : null}
        </View>
        {tags.length ? (
          <View style={styles.tagRow}>
            {tags.map(t =>
              // 小程序景区详情 spot-tags 就是设计库 xh-tag(带勾);设计库只有浅色,深色用 MiniTag
              m.isDark ? (
                <MiniTag key={t} label={t} textColor={whiteText} />
              ) : (
                <Tag key={t} label={t} showIcon />
              ),
            )}
          </View>
        ) : null}
        {facts.length ? (
          <View style={[styles.facts, { borderTopColor: m.color.border }]}>
            {facts.map(f => (
              <View
                key={f.key}
                testID={`spot-fact-${f.key}`}
                style={[
                  styles.fact,
                  f.wide ? styles.factWide : styles.factHalf,
                  { backgroundColor: m.color.page },
                ]}
              >
                <View
                  style={[
                    styles.factIcon,
                    { backgroundColor: m.color.accentSoft },
                  ]}
                >
                  <XhIcon name={f.icon} size={14} color={m.color.accentInk} />
                </View>
                <View style={styles.grow}>
                  <Text
                    style={[
                      styles.factLabel,
                      { color: whiteText ?? m.color.secondary },
                    ]}
                  >
                    {f.label}
                  </Text>
                  <Text
                    style={[
                      f.price ? styles.factPrice : styles.factValue,
                      {
                        color:
                          whiteText ??
                          (f.price ? m.color.accentInk : m.color.text),
                      },
                    ]}
                  >
                    {f.value}
                  </Text>
                </View>
              </View>
            ))}
          </View>
        ) : null}
      </View>
      {d.reservation?.trim() ? (
        <View
          testID="spot-notice"
          style={[
            styles.notice,
            {
              backgroundColor: m.color.surface,
              borderColor: m.color.dangerBorder,
              borderLeftColor: m.color.brand,
            },
          ]}
        >
          <View
            style={[styles.noticeIcon, { backgroundColor: m.color.accentSoft }]}
          >
            <XhIcon name="bell" size={18} color={m.color.accentInk} />
          </View>
          <View style={styles.grow}>
            <View style={styles.noticeHead}>
              <Text style={[styles.noticeTitle, { color: m.color.text }]}>
                入园公告与须知
              </Text>
              <Text
                style={[
                  styles.priority,
                  {
                    color: whiteText ?? m.color.danger,
                    backgroundColor: m.color.accentSoft,
                    borderColor: m.color.warningBorder,
                  },
                ]}
              >
                入园前必读
              </Text>
            </View>
            <Text style={[styles.noticeText, { color: m.color.text }]}>
              {d.reservation}
            </Text>
          </View>
        </View>
      ) : null}
      {d.intro?.trim() ? (
        <View style={styles.spotSection}>
          <MiniSectionTitle text="介绍" />
          <Text style={[styles.body, { color: m.color.text }]}>{d.intro}</Text>
        </View>
      ) : null}
      {extras}
      {photos.length ? (
        <View style={styles.spotSection}>
          <MiniSectionTitle text="相册" />
          <ScrollView
            testID="detail-gallery"
            horizontal
            showsHorizontalScrollIndicator={false}
            contentContainerStyle={styles.photoRow}
          >
            {photos.slice(0, 9).map((p, i) => (
              <NetImage
                key={`${i}-${p}`}
                url={p}
                radius={12}
                accessibilityLabel={s.name}
                style={styles.photo}
              />
            ))}
          </ScrollView>
        </View>
      ) : null}
    </ScrollView>
  );
}

/**
 * 景区与酒店列表,照 Compose `SpotsScreen`:顶上类型筛选(景区 | 酒店),双列卡,下滑加载。
 * 登记名 XhSpots,props `{ type }`(初始类型)。
 */
export function SpotsPage({ type: initial }: { type: SpotType }) {
  const [type, setType] = useState<SpotType>(
    initial === 'Hotel' ? 'Hotel' : 'Scenic',
  );
  const { pager, state } = usePager<SpotItem>(
    (c, l) => bizApi.spots(type, { cursor: c, limit: l }),
    [type],
  );
  return (
    <XhScreen title="景区与酒店" scroll={false} testID="spots">
      <View style={styles.filters}>
        {SPOT_TYPES.map(t => (
          <XhChip
            key={t}
            testID={`spots-type-${t}`}
            label={SPOT_TYPE_LABEL[t]}
            selected={type === t}
            onPress={() => setType(t)}
          />
        ))}
      </View>
      <XhPagedList
        testID="spots-list"
        pager={pager}
        state={state}
        columns={2}
        emptyText={`暂时没有${SPOT_TYPE_LABEL[type]}`}
        keyOf={s => `${s.type}-${s.id}`}
        contentStyle={styles.gridTop}
        renderItem={({ item }) => (
          <SpotCard
            spot={item}
            style={styles.cell}
            onPress={() => nav.open(bizPage.spot(item.type, item.id))}
          />
        )}
      />
    </XhScreen>
  );
}

/**
 * 某城市当前生效的精选榜单,照 Compose `CurationsScreen`:一行一张卡(星标、标题、「12 家店 · 至 11月30日」、箭头)。
 * 登记名 XhCurations,props `{ city }`(没选城市为空,用默认城市)。
 */
export function CurationsPage({ city }: { city?: string | null }) {
  const b = useBiz();
  const code = city?.trim() ? city : DEFAULT_CITY;
  const { pager, state } = usePager<CurationItem>(
    (c, l) => bizApi.curations(code, { cursor: c, limit: l }),
    [code],
  );
  return (
    <XhScreen title="精选榜单" scroll={false} testID="curations">
      <XhPagedList
        testID="curations-list"
        pager={pager}
        state={state}
        emptyText="这个城市还没有精选榜单"
        keyOf={c => c.id}
        contentStyle={styles.listPad}
        renderItem={({ item }) => (
          <XhCard
            testID={`curation-${item.id}`}
            onPress={() => nav.open(bizPage.curation(item.id, item.title))}
            style={styles.curation}
          >
            <View
              style={[
                styles.star,
                { backgroundColor: b.c.background.accentSoft },
              ]}
            >
              <XhIcon name="star" color={b.c.brand.primary} size={22} />
            </View>
            <View style={styles.grow}>
              <Text numberOfLines={2} style={b.type.title}>
                {item.title}
              </Text>
              <Text style={b.type.hint}>{copy.curationLine(item)}</Text>
            </View>
            <XhIcon name="chevron" color={b.c.text.muted} size={14} />
          </XhCard>
        )}
      />
    </XhScreen>
  );
}

/**
 * 一个精选榜单里的店铺,照 Compose `CurationScreen`:顶栏榜单名(没有写「精选榜单」),双列店铺卡(同发现页 TreasureShopCard),下滑加载。
 * 登记名 XhCuration,props `{ listId, title }`。
 */
export function CurationPage({
  listId,
  title,
}: {
  listId: string;
  title?: string | null;
}) {
  const { pager, state } = usePager<ShopItem>(
    (c, l) => bizApi.curationShops(listId, { cursor: c, limit: l }),
    [listId],
  );
  return (
    <XhScreen
      title={title?.trim() ? title : '精选榜单'}
      scroll={false}
      testID="curation"
    >
      <XhPagedList
        testID="curation-list"
        pager={pager}
        state={state}
        columns={2}
        emptyText="这个榜单还没有店铺"
        keyOf={s => s.id}
        contentStyle={styles.gridTop}
        renderItem={({ item }) => (
          // 和发现页「宝藏店铺」同一张店铺卡(小程序 treasure-shop-card),统一组件
          <TreasureShopCard
            shop={miniShop(item)}
            style={styles.cell}
            onPress={() => nav.open(bizPage.shop(item.id))}
          />
        )}
      />
    </XhScreen>
  );
}

const styles = StyleSheet.create({
  topActions: { flexDirection: 'row', alignItems: 'center' },
  page: { flex: 1 },
  fill: { flex: 1 },
  caption: { fontSize: 12, lineHeight: 18 },
  spotContent: { paddingHorizontal: 16, paddingBottom: 32 },
  spotHero: { height: 220, marginHorizontal: -16, overflow: 'hidden' },
  heroEmpty: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  summary: {
    marginTop: -12,
    padding: 16,
    borderWidth: 0.5,
    borderRadius: 16,
    shadowColor: '#3F3F3F',
    shadowOpacity: 0.12,
    shadowRadius: 7.5,
    shadowOffset: { width: 0, height: 5 },
    elevation: 2,
  },
  summaryHead: { flexDirection: 'row', alignItems: 'flex-start', gap: 8 },
  spotName: { fontSize: 22, lineHeight: 27.5, fontWeight: '600' },
  location: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: 4,
    marginTop: 4,
  },
  locationIcon: { marginTop: 3 },
  locationText: { flex: 1, fontSize: 14, lineHeight: 20.3 },
  score: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 4,
    minHeight: 32,
    paddingHorizontal: 8,
    borderWidth: 0.5,
    borderRadius: 12,
  },
  scoreValue: { fontSize: 14, lineHeight: 14, fontWeight: '600' },
  tagRow: { flexDirection: 'row', flexWrap: 'wrap', gap: 4, marginTop: 12 },
  facts: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 4,
    marginTop: 12,
    paddingTop: 12,
    borderTopWidth: 0.5,
  },
  fact: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: 4,
    padding: 8,
    borderRadius: 12,
  },
  factWide: { width: '100%' },
  factHalf: { flexBasis: '48%', flexGrow: 1 },
  factIcon: {
    width: 24,
    height: 24,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  factLabel: { fontSize: 12, lineHeight: 15.6 },
  factValue: {
    marginTop: 4,
    fontSize: 12,
    lineHeight: 16.8,
    fontWeight: '600',
  },
  factPrice: {
    marginTop: 4,
    fontSize: 14,
    lineHeight: 19.6,
    fontWeight: '600',
  },
  notice: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: 8,
    marginTop: 8,
    padding: 12,
    borderWidth: 0.5,
    borderLeftWidth: 4,
    borderRadius: 12,
    shadowColor: '#3F3F3F',
    shadowOpacity: 0.06,
    shadowRadius: 5,
    shadowOffset: { width: 0, height: 3 },
    elevation: 1,
  },
  noticeIcon: {
    width: 34,
    height: 34,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  noticeHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 4,
  },
  noticeTitle: {
    flexShrink: 1,
    fontSize: 14,
    lineHeight: 18.9,
    fontWeight: '600',
  },
  priority: {
    paddingHorizontal: 4,
    paddingVertical: 2,
    fontSize: 12,
    lineHeight: 16.2,
    fontWeight: '600',
    borderWidth: 0.5,
    borderRadius: 999,
    overflow: 'hidden',
  },
  noticeText: { marginTop: 4, fontSize: 12, lineHeight: 18 },
  spotSection: { marginTop: 20 },
  checkinList: { gap: 8 },
  checkinRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    padding: 12,
  },
  checkinNo: {
    width: 40,
    height: 40,
    borderRadius: 10,
    alignItems: 'center',
    justifyContent: 'center',
  },
  checkinNoText: { fontSize: 16, lineHeight: 22, fontWeight: '700' },
  checkinHead: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  checkinName: {
    flexShrink: 1,
    fontSize: 15,
    lineHeight: 22,
    fontWeight: '600',
  },
  checkinTip: { fontSize: 12, lineHeight: 18, marginTop: 2 },
  checkinEmpty: { flex: 0, paddingVertical: 24 },
  body: { fontSize: 14, lineHeight: 22 },
  photoRow: { gap: 8 },
  photo: { width: 140, height: 105 },
  filters: {
    flexDirection: 'row',
    paddingHorizontal: 16,
    paddingVertical: 8,
    gap: 8,
  },
  gridTop: { paddingTop: 4 },
  cell: { flex: 1 },
  listPad: { padding: 16, gap: 12 },
  curation: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  star: {
    width: 44,
    height: 44,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  grow: { flex: 1, gap: 2 },
});
