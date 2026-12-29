import React, { useState } from 'react';
import {
  Linking,
  Modal,
  Pressable,
  ScrollView,
  Share,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { SvgXml } from 'react-native-svg';
import { NavigationButton } from '../../../vendor/xianhuang/design-rn/src';
import { useBiz } from '../../theme';
import { bizApi, useLoadable, usePager } from '../../api';
import type { ShopInfo, DealItem, ShopMenu } from '../../api';
import { bizPage, nav } from '../../nav';
import * as copy from '../../biz/copy';
import { shopShareText } from '../../biz/shareLink';
import { LoadableView, NetImage, ShopCover, toast } from '../../ui';
import { useFavorite } from './favorite';
import { PagedSection } from './parts';
import { ShopTags } from './ShopTags';
import { ShopCartFab } from './ShopCartFab';
import { ShopCartSheet } from './ShopCartSheet';
import { host } from '../../bridge/host';
import { businessStatus, meters } from './shopStatus';
import art from './shopArtwork.json';

const accent = '#FD6715';
function useColors() {
  const { isDark } = useBiz();
  return {
    page: isDark ? '#232323' : '#FAF9F7',
    card: isDark ? '#181717' : '#FFFFFF',
    ink: isDark ? '#E5E5E5' : '#232323',
    secondary: isDark ? '#C0C0C0' : '#656565',
    muted: isDark ? '#C0C0C0' : '#909090',
    dark: isDark,
  };
}
export function ShopDetailPage({ id }: { id: string }) {
  const c = useColors(),
    inset = useSafeAreaInsets();
  const { value, reload } = useLoadable(() => bizApi.shop(id), [id], {
    key: `shop:${id}`,
  });
  const shop = value.kind === 'ready' ? value.value.shop : null;
  return (
    <View testID="shop-detail" style={[s.fill, { backgroundColor: c.page }]}>
      <LoadableView value={value} onRetry={reload}>
        {d => <ShopBody key={id} d={d} />}
      </LoadableView>
      <View pointerEvents="box-none" style={[s.nav, { top: inset.top }]}>
        <NavigationButton label="返回" icon="back" onPress={() => nav.back()} />
        {shop && shopShareText(shop) && (
          <NavigationButton
            label="分享"
            icon="share"
            onPress={() =>
              Share.share({
                message: shopShareText(shop) ?? shop.name,
              }).catch(() => toast('暂时无法分享'))
            }
          />
        )}
      </View>
    </View>
  );
}
type Dish = {
  id: string;
  name: string;
  image?: string;
  price?: string;
  desc: string;
  soldOut: boolean;
};
type MenuSection = { id: string; name: string; dishes: Dish[] };
const yuan = (cents: number) =>
  String(
    cents % 100 ? (cents / 100).toFixed(2).replace(/0$/, '') : cents / 100,
  );
// 商家菜单按分类分段(分类顺序在前,未分类排最后);一个分类都没有时整体叫「全部菜品」。
function sections(menu: ShopMenu | null): MenuSection[] {
  if (!menu) return [];
  const dish = (x: ShopMenu['items'][number]): Dish => ({
    id: x.id,
    name: x.name,
    image: x.imageUrl ?? undefined,
    price: x.priceCents == null ? undefined : yuan(x.priceCents),
    desc: x.description ?? x.tags.join(' · '),
    soldOut: x.soldOut,
  });
  const out = menu.categories
    .map(c => ({
      id: c.id,
      name: c.name,
      dishes: menu.items.filter(x => x.categoryId === c.id).map(dish),
    }))
    .filter(x => x.dishes.length);
  const known = new Set(out.map(x => x.id));
  const rest = menu.items
    .filter(x => x.categoryId === null || !known.has(x.categoryId))
    .map(dish);
  if (rest.length)
    out.push({ id: '', name: out.length ? '其他' : '全部菜品', dishes: rest });
  return out;
}
function ShopBody({ d }: { d: ShopInfo }) {
  const [derived, setDerived] = useState<number | null>(null),
    [now, setNow] = useState(Date.now);
  const lat = d.location?.lat,
    lng = d.location?.lng;
  React.useEffect(() => {
    let live = true;
    setDerived(null);
    if (d.shop.distanceM == null && lat != null && lng != null) {
      host.location().then(p => {
        if (live && p?.gcjLat != null && p.gcjLng != null)
          setDerived(meters({ lat: p.gcjLat, lng: p.gcjLng }, { lat, lng }));
      });
    }
    return () => {
      live = false;
    };
  }, [lat, lng, d.shop.distanceM]);
  React.useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 15000);
    return () => clearInterval(t);
  }, []);
  const status = businessStatus(d.openingHours, now);
  const c = useColors(),
    shop = d.shop,
    id = shop.id,
    fav = useFavorite('SHOP', id);
  const deals = usePager(
    (cursor, limit) => bizApi.shopDeals(id, { cursor, limit }),
    [id],
    10,
    { key: `shop-deals:${id}` },
  );
  const branches = usePager(
    (cursor, limit) => bizApi.shopBranches(id, { cursor, limit }),
    [id],
    10,
    { key: `shop-branches:${id}` },
  );
  const [dealTab, select] = useState(false);
  const photos = [...new Set(d.photos.filter(p => p.trim()))];
  const menuLoad = useLoadable(() => bizApi.shopMenu(id), [id], {
    key: `shop-menu:${id}`,
  });
  const groups = sections(
    menuLoad.value.kind === 'ready' ? menuLoad.value.value : null,
  );
  const menu = groups.flatMap(g => g.dishes);
  const [section, setSection] = useState<string | null>(null);
  const current = groups.find(g => g.id === section) ?? groups[0];
  const [quantities, setQuantities] = useState<Map<string, number>>(
    () => new Map(),
  );
  const [cartOpen, setCartOpen] = useState(false);
  const bottom = useSafeAreaInsets().bottom;
  const showCart = !dealTab && menu.length > 0;
  const selectedDishes = menu.filter(x => quantities.has(x.id));
  const count = selectedDishes.reduce(
    (n, x) => n + (quantities.get(x.id) ?? 0),
    0,
  );
  function change(dishId: string, delta: number) {
    setQuantities(prev => {
      const next = new Map(prev);
      const value = (next.get(dishId) ?? 0) + delta;
      if (value > 0) next.set(dishId, value);
      else next.delete(dishId);
      return next;
    });
  }
  const tags = [
    ...new Set(
      [shop.category, ...shop.features]
        .map(x => x?.trim())
        .filter((x): x is string => !!x),
    ),
  ];
  const address = [shop.businessArea || shop.district, shop.address]
      .filter(Boolean)
      .join(' · '),
    dist = copy.distance(shop.distanceM ?? derived),
    avg = copy.price(shop.avgPrice),
    rate = copy.rating(shop.rating);
  const card = { backgroundColor: c.card },
    ink = { color: c.ink },
    secondary = { color: c.secondary };
  const info = (xml: string, text: string, trail?: string | null) => (
    <View style={s.infoRow}>
      <SvgXml xml={xml} width={12} height={12} />
      <Text style={[s.small, s.fill, secondary]}>{text}</Text>
      {trail && <Text style={[s.tiny, secondary]}>{trail}</Text>}
    </View>
  );
  return (
    <View style={s.fill}>
      <ScrollView
        testID="shop-detail-scroll"
        contentContainerStyle={
          showCart ? { paddingBottom: bottom + 80 } : s.scroll
        }
      >
        <View testID="shop-hero" style={s.hero}>
          <ShopCover
            url={shop.coverUrl?.trim() || photos[0]}
            testID="shop-hero-cover"
            style={StyleSheet.absoluteFill}
          />
        </View>
        <View testID="shop-overview" style={[s.overview, card]}>
          <View style={s.head}>
            <View style={s.fill}>
              <Text style={[s.title, ink]}>{shop.name}</Text>
              <View style={s.meta}>
                {rate && <Text style={s.rating}>{rate} 分</Text>}
                {avg && (
                  <Text style={[s.small, secondary]}>{`人均 ¥${avg}`}</Text>
                )}
              </View>
            </View>
            <Pressable
              testID="detail-favorite"
              accessibilityRole="button"
              accessibilityLabel={fav.state.on ? '已收藏' : '收藏'}
              accessibilityState={{
                selected: fav.state.on,
                disabled: fav.state.busy,
              }}
              disabled={fav.state.busy}
              hitSlop={6}
              onPress={() => fav.toggle(shop.name, shop.coverUrl)}
            >
              <SvgXml
                xml={
                  fav.state.on
                    ? art.heart.replace('<path ', '<path fill="#FD6715" ')
                    : art.heart
                }
                width={32}
                height={32}
              />
            </Pressable>
          </View>
          {tags.length > 0 && <ShopTags tags={tags} />}
          {
            <View style={[s.info, { backgroundColor: c.page }]}>
              {info(
                c.dark ? art.darkAddress : art.address,
                address || '暂无地址',
                dist ? `距你 ${dist}` : '距离未知',
              )}
              <View style={s.infoRow}>
                <SvgXml
                  xml={c.dark ? art.darkClock : art.clock}
                  width={12}
                  height={12}
                />
                <Text
                  style={[
                    s.small,
                    status === '营业中'
                      ? c.dark
                        ? s.openDark
                        : s.openLight
                      : secondary,
                  ]}
                >
                  {status}
                </Text>
                {!!d.openingHours && (
                  <Text style={[s.small, s.fill, secondary]}>
                    {d.openingHours}
                  </Text>
                )}
              </View>
              {d.tel && (
                <Pressable
                  accessibilityRole="button"
                  onPress={() => {
                    const n = d.tel?.split(/[;,；，]/)[0]?.trim();
                    if (n && /^\+?[\d ()-]+$/.test(n))
                      Linking.openURL(`tel:${n}`).catch(() =>
                        toast('无法打开拨号器'),
                      );
                    else toast('号码格式不支持拨号');
                  }}
                >
                  {info(c.dark ? art.darkPhone : art.phone, `电话 ${d.tel}`)}
                </Pressable>
              )}
            </View>
          }
          {photos.length > 0 && <Photos photos={photos} name={shop.name} />}
        </View>
        <View style={[s.panel, card]}>
          <View style={s.tabs}>
            {[false, true].map(t => (
              <Pressable
                key={String(t)}
                testID={t ? 'tab-deals' : 'tab-dishes'}
                accessibilityRole="tab"
                accessibilityState={{ selected: t === dealTab }}
                onPress={() => select(t)}
                style={s.tab}
              >
                <Text
                  style={[
                    s.bold,
                    { color: t === dealTab ? accent : c.secondary },
                  ]}
                >
                  {t
                    ? deals.state.total != null
                      ? `团购 · ${deals.state.total}`
                      : '团购'
                    : '菜品'}
                </Text>
                {t === dealTab && <View style={s.line} />}
              </Pressable>
            ))}
          </View>
          {dealTab ? (
            <PagedSection
              testID="shop-deals"
              state={deals.state}
              pager={deals.pager}
              emptyText="这家店暂无在售团购"
              keyOf={(x, i) => `${x.id}-${i}`}
              renderItem={x => <DealRow deal={x} />}
            />
          ) : current ? (
            <View testID="shop-menu" style={s.menu}>
              <View style={[s.rail, { backgroundColor: c.page }]}>
                {groups.map(g => (
                  <Pressable
                    key={g.id || '-'}
                    testID={`menu-section-${g.id || 'other'}`}
                    accessibilityRole="tab"
                    accessibilityState={{ selected: g === current }}
                    onPress={() => setSection(g.id)}
                    style={[
                      s.railItem,
                      g === current && { backgroundColor: c.card },
                    ]}
                  >
                    <Text
                      numberOfLines={2}
                      style={[s.category, g === current ? ink : secondary]}
                    >
                      {g.name}
                    </Text>
                  </Pressable>
                ))}
              </View>
              <View style={s.dishes}>
                <Text style={[s.category, ink]}>{current.name}</Text>
                {current.dishes.map(x => (
                  <View key={x.id} style={s.dishRow}>
                    <NetImage
                      url={x.image ?? null}
                      radius={8}
                      accessibilityLabel={x.name}
                      style={s.dishImage}
                    />
                    <View style={s.dishBody}>
                      <Text numberOfLines={2} style={[s.bold, ink]}>
                        {x.name}
                      </Text>
                      {!!x.desc && (
                        <Text numberOfLines={1} style={[s.tiny, secondary]}>
                          {x.desc}
                        </Text>
                      )}
                      <View style={s.dishFooter}>
                        <Text style={s.fill}>
                          {x.price && (
                            <>
                              <Text style={s.rating}>¥{x.price}</Text>
                              <Text style={[s.tiny, secondary]}> /份</Text>
                            </>
                          )}
                        </Text>
                        {x.soldOut ? (
                          <Text style={[s.tiny, secondary]}>已售罄</Text>
                        ) : (
                          <Pressable
                            accessibilityRole="button"
                            accessibilityLabel={`添加${x.name}`}
                            hitSlop={8}
                            onPress={() => change(x.id, 1)}
                          >
                            <View style={s.addCircle}>
                              <SvgXml
                                width={12}
                                height={12}
                                xml={
                                  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 12 12"><path d="M1 6h10M6 1v10" stroke="#89543A" stroke-width="1.3" stroke-linecap="round"/></svg>'
                                }
                              />
                            </View>
                          </Pressable>
                        )}
                      </View>
                    </View>
                  </View>
                ))}
              </View>
            </View>
          ) : menuLoad.value.kind === 'loading' ? (
            <Text style={[s.empty, secondary]}>菜单加载中…</Text>
          ) : menuLoad.value.kind === 'failed' ? (
            <Pressable
              testID="shop-menu-retry"
              accessibilityRole="button"
              onPress={menuLoad.reload}
            >
              <Text style={[s.empty, secondary]}>菜单加载失败，点击重试</Text>
            </Pressable>
          ) : (
            <Text style={[s.empty, secondary]}>暂无菜品信息</Text>
          )}
        </View>
        {!!(
          shop.oneLiner ||
          d.brand ||
          d.curationLists.length ||
          d.videoCount
        ) && (
          <View style={[s.extra, card]}>
            {shop.oneLiner && (
              <Text style={[s.small, secondary]}>{shop.oneLiner}</Text>
            )}
            {d.brand && (
              <Text style={[s.small, secondary]}>品牌 {d.brand}</Text>
            )}
            {d.curationLists.map(x => (
              <Pressable
                key={x.id}
                accessibilityRole="button"
                testID={`shop-curation-${x.id}`}
                onPress={() => nav.open(bizPage.curation(x.id, x.title))}
              >
                <Text style={s.rating}>{`入选 · ${x.title}`}</Text>
              </Pressable>
            ))}
            {d.videoCount > 0 && (
              <Text
                style={[s.small, secondary]}
              >{`${d.videoCount} 个探店视频`}</Text>
            )}
          </View>
        )}
        <View style={[s.extra, card]}>
          <Text style={[s.bold, ink]}>分店</Text>
          <PagedSection
            testID="shop-branches"
            state={branches.state}
            pager={branches.pager}
            emptyText="没有找到其他分店"
            keyOf={(x, i) => `${x.id}-${i}`}
            renderItem={x => (
              <Pressable
                testID={`branch-${x.id}`}
                accessibilityRole="button"
                onPress={() => nav.open(bizPage.shop(x.id))}
              >
                <Text style={[s.bold, ink]}>{x.name}</Text>
                <Text style={[s.small, secondary]}>
                  {[x.address, copy.distance(x.distanceM)]
                    .filter(Boolean)
                    .join(' · ')}
                </Text>
              </Pressable>
            )}
          />
        </View>
      </ScrollView>
      {showCart && (
        <ShopCartFab
          count={count}
          bottomInset={bottom}
          onPress={() => setCartOpen(true)}
        />
      )}
      {showCart && cartOpen && (
        <ShopCartSheet
          c={c}
          close={() => setCartOpen(false)}
          change={change}
          rows={selectedDishes.map(x => ({
            ...x,
            quantity: quantities.get(x.id)!,
          }))}
        />
      )}
    </View>
  );
}
function Photos({ photos, name }: { photos: string[]; name: string }) {
  const { width } = useWindowDimensions(),
    c = useColors(),
    insets = useSafeAreaInsets();
  const [open, setOpen] = useState(false);
  return (
    <View style={s.album}>
      <View style={s.head}>
        <Text style={[s.bold, s.fill, { color: c.ink }]}>店铺相册</Text>
        <Pressable
          accessibilityRole="button"
          onPress={() => setOpen(true)}
          style={s.infoRow}
        >
          <Text style={[s.tiny, { color: c.muted }]}>
            全部 {photos.length} 张
          </Text>
          <SvgXml
            xml={c.dark ? art.darkArrow : art.arrow}
            width={16}
            height={16}
          />
        </Pressable>
      </View>
      <ScrollView
        testID="detail-gallery"
        horizontal
        showsHorizontalScrollIndicator={false}
        contentContainerStyle={s.strip}
      >
        {photos.map(p => (
          <NetImage
            key={p}
            url={p}
            radius={8}
            accessibilityLabel={name}
            style={[s.albumThumb, { width: (width - 48) / 3 }]}
          />
        ))}
      </ScrollView>
      {open && (
        <Modal visible onRequestClose={() => setOpen(false)}>
          <View
            style={[
              s.fill,
              { paddingTop: insets.top, backgroundColor: c.page },
            ]}
          >
            <NavigationButton
              icon="back"
              label="返回"
              onPress={() => setOpen(false)}
            />
            <ScrollView contentContainerStyle={s.stripVertical}>
              {photos.map(p => (
                <NetImage
                  key={p}
                  url={p}
                  accessibilityLabel={name}
                  style={{ width: width - 32, height: (width - 32) * 0.75 }}
                />
              ))}
            </ScrollView>
          </View>
        </Modal>
      )}
    </View>
  );
}
/** 一条团购(点了去美团);景区详情的「门票团购」也用这一行。 */
export function DealRow({ deal }: { deal: DealItem }) {
  const c = useColors(),
    sell = copy.price(deal.sellPrice),
    orig = copy.price(deal.originalPrice);
  return (
    <Pressable
      testID={`deal-${deal.id}`}
      accessibilityRole="button"
      accessibilityHint="去美团购买"
      onPress={() => nav.external(deal.webUrl, deal.appUrl)}
      style={s.deal}
    >
      <NetImage
        url={deal.imageUrl}
        radius={8}
        accessibilityLabel={deal.title}
        style={s.thumb}
      />
      <View style={s.dealBody}>
        <View>
          <Text numberOfLines={2} style={[s.bold, { color: c.ink }]}>
            {deal.title}
          </Text>
          {deal.validity && (
            <Text style={[s.valid, { color: c.muted }]}>{deal.validity}</Text>
          )}
        </View>
        <View style={s.buyRow}>
          <View style={s.prices}>
            {sell && <Text style={s.price}>¥{sell}</Text>}
            {orig && (
              <Text style={[s.tiny, { color: c.muted }]}>门市价 ¥{orig}</Text>
            )}
          </View>
          <Text style={[s.buy, c.dark ? s.buyDark : s.buyLight]}>去美团</Text>
        </View>
      </View>
    </Pressable>
  );
}
const s = StyleSheet.create({
  openLight: { color: '#23854E' },
  openDark: { color: '#8CDDA9' },
  albumThumb: { height: 96 },
  buyDark: {
    color: '#E5E5E5',
    backgroundColor: '#4B3329',
    borderColor: '#795B49',
  },
  buyLight: {
    color: '#714020',
    backgroundColor: '#FFDDC8',
    borderColor: '#FFFFFF',
  },
  fill: { flex: 1 },
  cartPage: { flex: 1, padding: 20, gap: 16 },
  scroll: { paddingBottom: 48 },
  nav: {
    position: 'absolute',
    left: 0,
    right: 0,
    height: 44,
    paddingHorizontal: 12,
    flexDirection: 'row',
    justifyContent: 'space-between',
  },
  hero: { height: 248 },
  overview: {
    marginTop: -52,
    borderTopLeftRadius: 16,
    borderTopRightRadius: 16,
    padding: 16,
    gap: 14,
  },
  head: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  title: { fontSize: 18, lineHeight: 24, fontWeight: '700' },
  meta: { flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 6 },
  rating: { color: accent, fontWeight: '700', fontSize: 13, lineHeight: 20 },
  small: { fontSize: 12, lineHeight: 18 },
  tiny: { fontSize: 11, lineHeight: 16 },
  info: { borderRadius: 12, padding: 12, gap: 10 },
  infoRow: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  bold: { fontSize: 14, lineHeight: 20, fontWeight: '700' },
  album: { gap: 8 },
  strip: { gap: 8 },
  stripVertical: { padding: 16, gap: 8 },
  panel: { marginTop: 12, paddingBottom: 8 },
  tabs: { paddingHorizontal: 4, flexDirection: 'row' },
  tab: {
    height: 56,
    width: 114,
    alignItems: 'center',
    justifyContent: 'center',
  },
  line: {
    position: 'absolute',
    bottom: 4,
    width: 16,
    height: 2,
    backgroundColor: accent,
  },
  menu: { flexDirection: 'row' },
  rail: { width: 80, paddingVertical: 4 },
  railItem: { paddingVertical: 13, paddingHorizontal: 8, alignItems: 'center' },
  category: { fontSize: 13, lineHeight: 20, fontWeight: '700' },
  dishRow: { flexDirection: 'row', gap: 10, minHeight: 88 },
  dishImage: { width: 88, height: 88 },
  dishBody: { flex: 1, gap: 3, paddingVertical: 1 },
  dishFooter: { marginTop: 'auto', flexDirection: 'row', alignItems: 'center' },
  addCircle: {
    width: 22,
    height: 22,
    borderRadius: 11,
    backgroundColor: '#FFDEC9',
    alignItems: 'center',
    justifyContent: 'center',
  },
  dishes: { padding: 12, paddingBottom: 16, flex: 1, gap: 16 },
  empty: { padding: 16, textAlign: 'center' },
  extra: { marginTop: 12, padding: 16, gap: 10 },
  deal: {
    flexDirection: 'row',
    gap: 12,
    paddingHorizontal: 16,
    paddingTop: 4,
    paddingBottom: 12,
  },
  thumb: { width: 96, height: 96 },
  dealBody: { flex: 1, justifyContent: 'space-between' },
  valid: { fontSize: 11, lineHeight: 16, marginTop: 6 },
  buyRow: { flexDirection: 'row', alignItems: 'flex-end', gap: 4 },
  prices: {
    flex: 1,
    flexWrap: 'wrap',
    flexDirection: 'row',
    alignItems: 'baseline',
    gap: 4,
  },
  price: { fontSize: 16, lineHeight: 22, fontWeight: '700', color: accent },
  buy: {
    fontSize: 13,
    lineHeight: 20,
    textAlign: 'center',
    textAlignVertical: 'center',
    minWidth: 63,
    minHeight: 36,
    borderRadius: 8,
    borderWidth: 1,
    fontWeight: '700',
  },
});
