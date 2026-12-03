/**
 * 宝藏店铺卡(可复用):照 Figma「闲晃 App 2.0 · 发现与安排 · 发现-宝藏店铺」(浅色 / 深色),
 * 几何同设计库 ShopCard 与小程序 `treasure-shop-card`(`--jy-scene-home-shop-*`,rpx÷2=dp):
 * 封面 + 右上收藏心;店名 13/20 粗一行;最多 3 个手绘描边标签;定位灰字一行;¥人均;
 * 三个叠放小头像 +「N名推荐官 M名体验官」。
 *
 * 只管长相:数据由调用方整理成 `TreasureShop`,点击、收藏由调用方给。发现页「宝藏店铺」、精选榜单、组件画廊共用。
 */
import React from 'react';
import { Image, Pressable, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { SvgXml } from 'react-native-svg';
import { Tag } from '../../vendor/xianhuang/design-rn/src';
import { alpha } from '../theme';
import { ShopCover } from './media';
import { useMini } from './miniapp';

/* 小程序 home-shop-social-avatar-1..3(42×42,随包),装饰头像,所有店共用。 */
const SOCIAL_AVATARS = [
  require('../../assets/shop/social_avatar_1.png'),
  require('../../assets/shop/social_avatar_2.png'),
  require('../../assets/shop/social_avatar_3.png'),
];

const PIN = (c: string) =>
  `<svg width="7" height="10" viewBox="0 0 7 10" fill="none"><path d="M3.5 9.375C2.56667 8.125 0.466667 5.75 0.466667 3.75C0.466667 2.88805 0.786249 2.0614 1.35511 1.4519C1.92397 0.84241 2.69551 0.5 3.5 0.5C4.30449 0.5 5.07603 0.84241 5.64489 1.4519C6.21375 2.0614 6.53333 2.88805 6.53333 3.75C6.53333 5.75 4.43333 8.125 3.5 9.375Z" stroke="${c}" stroke-width="0.7"/><path d="M3.5 5C4.14433 5 4.66667 4.44036 4.66667 3.75C4.66667 3.05964 4.14433 2.5 3.5 2.5C2.85567 2.5 2.33333 3.05964 2.33333 3.75C2.33333 4.44036 2.85567 5 3.5 5Z" stroke="${c}" stroke-width="0.7"/></svg>`;
/* 设计库 favorite-photo-off / on:白描边心,收藏后品牌色实心。 */
const HEART = (fill: string) =>
  `<svg width="24" height="24" viewBox="0 0 24 24" fill="none"><path d="M12.3 16.9C10.7533 15.3549 6.5 12.651 6.5 9.56075C6.5 6.47054 9.98 5.31171 12.3 8.01565C14.62 5.31171 18.1 6.47054 18.1 9.56075C18.1 12.651 13.8467 15.3549 12.3 16.9Z" fill="${fill}" stroke="white" stroke-width="1.4" stroke-linecap="round" stroke-linejoin="round"/></svg>`;

export type TreasureShop = {
  id: string;
  title: string;
  coverUrl: string | null;
  /** 最多画 3 个。 */
  tags: string[];
  address: string | null;
  /** 人均数字(不带 ¥);没有就不画价格行。 */
  priceAmount: string | null;
  /** 推荐官 / 体验官人数;都没有就不画这一行。 */
  recommenders: number | null;
  experiencers: number | null;
};

export type TreasureShopFavorite = {
  on: boolean;
  busy: boolean;
  onPress: () => void;
};

/**
 * 装饰人数(仿小程序首页 `_shopSocialPreview`,非真实数据):按店铺 id 算一个 15–95 的固定数,
 * 同一家店在哪个页面、什么时候打开都一样。后端有真实人数后换掉数据来源即可,组件不用改。
 */
export function decorativeSocial(id: string): {
  recommenders: number;
  experiencers: number;
} {
  const pick = (seed: string) => {
    let h = 2166136261;
    for (let i = 0; i < seed.length; i++) {
      // eslint-disable-next-line no-bitwise -- FNV-1a 哈希,只为人数固定
      h = Math.imul(h ^ seed.charCodeAt(i), 16777619) >>> 0;
    }
    return 15 + (h % 81);
  };
  return { recommenders: pick(`r:${id}`), experiencers: pick(`e:${id}`) };
}

export function TreasureShopCard({
  shop: s,
  onPress,
  favorite,
  style,
  coverAspectRatio,
  kind = '店铺',
  onCoverError,
}: {
  shop: TreasureShop;
  onPress: () => void;
  /** 封面右上角收藏心;不给不画。 */
  favorite?: TreasureShopFavorite;
  style?: StyleProp<ViewStyle>;
  /** 封面宽高比;不给是固定 78 高。 */
  coverAspectRatio?: number;
  /** 读屏里的类别。 */
  kind?: string;
  /** 封面加载失败时告诉调用方(聊天卡据此刷新短时签名的封面地址)。 */
  onCoverError?: (url: string) => void;
}) {
  const m = useMini();
  const tags = s.tags.slice(0, 3);
  // 设计稿 12(深色):地址、¥、/人、标签字都是次要字 #C0C0C0;浅色地址 #909090、/人 用正文色
  const meta = m.isDark ? m.color.secondary : m.home.neutral500;
  const social = [
    s.recommenders != null ? `${s.recommenders}名推荐官` : null,
    s.experiencers != null ? `${s.experiencers}名体验官` : null,
  ].filter(Boolean) as string[];
  return (
    <View style={[styles.shell, style]}>
      <Pressable
        testID={`treasure-shop-${s.id}`}
        accessibilityRole="button"
        accessibilityLabel={`查看${kind}${s.title}`}
        onPress={onPress}
        style={({ pressed }) => [
          styles.card,
          { backgroundColor: m.home.card },
          pressed && styles.pressed,
        ]}
      >
        <ShopCover
          url={s.coverUrl}
          onLoadError={onCoverError}
          style={
            coverAspectRatio ? { aspectRatio: coverAspectRatio } : styles.cover
          }
          testID={`treasure-shop-${s.id}-cover`}
        />
        <View style={styles.body}>
          <Text numberOfLines={1} style={[styles.title, { color: m.home.ink }]}>
            {s.title}
          </Text>
          {tags.length ? (
            <View style={styles.tags} testID={`treasure-shop-${s.id}-tags`}>
              {tags.map(t =>
                m.isDark ? (
                  <Text
                    key={t}
                    numberOfLines={1}
                    style={[
                      styles.darkTag,
                      {
                        color: m.color.secondary,
                        borderColor: alpha(m.color.brand, 0.5),
                        backgroundColor: m.home.page,
                      },
                    ]}
                  >
                    {t}
                  </Text>
                ) : (
                  <View key={t} style={styles.tagSlot}>
                    <Tag label={t} />
                  </View>
                ),
              )}
            </View>
          ) : null}
          {s.address ? (
            <View style={styles.row4}>
              <SvgXml xml={PIN(meta)} width={7} height={10} />
              <Text
                numberOfLines={1}
                style={[
                  styles.meta,
                  styles.shrink,
                  { color: m.home.neutral500 },
                ]}
              >
                {s.address}
              </Text>
            </View>
          ) : null}
          {s.priceAmount ? (
            <Text
              numberOfLines={1}
              testID={`treasure-shop-${s.id}-price`}
              style={[styles.price, { color: m.color.brand }]}
            >
              <Text style={[styles.unit, m.isDark && { color: meta }]}>¥ </Text>
              <Text style={styles.amount}>{s.priceAmount}</Text>
              <Text
                style={[
                  styles.unit,
                  styles.per,
                  { color: m.isDark ? meta : m.home.ink },
                ]}
              >
                /人
              </Text>
            </Text>
          ) : null}
          {social.length ? (
            <View style={styles.row4} testID={`treasure-shop-${s.id}-social`}>
              <View style={styles.faces}>
                {SOCIAL_AVATARS.map((src, i) => (
                  <Image
                    fadeDuration={0}
                    key={i}
                    source={src}
                    style={[
                      styles.face,
                      { backgroundColor: m.home.tagBg },
                      i > 0 && styles.faceOverlap,
                    ]}
                  />
                ))}
              </View>
              <Text
                numberOfLines={1}
                style={[styles.meta, styles.shrink, { color: m.home.ink }]}
              >
                {social.join('  ')}
              </Text>
            </View>
          ) : null}
        </View>
      </Pressable>
      {favorite ? (
        <Pressable
          testID={`treasure-shop-${s.id}-favorite`}
          accessibilityRole="button"
          accessibilityLabel={`${favorite.on ? '取消收藏' : '收藏'}${s.title}`}
          accessibilityState={{ selected: favorite.on, busy: favorite.busy }}
          disabled={favorite.busy}
          onPress={favorite.onPress}
          style={[styles.heart, favorite.busy && styles.busy]}
        >
          <SvgXml
            xml={HEART(favorite.on ? m.color.brand : 'none')}
            width={24}
            height={24}
          />
        </Pressable>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  shell: { flexGrow: 1 },
  card: {
    flexGrow: 1,
    // 11/17 设计稿:App 宝藏店铺卡不描边,只靠白卡与页面底色区分。
    borderRadius: 7,
    overflow: 'hidden',
  },
  pressed: { opacity: 0.72 },
  busy: { opacity: 0.45 },
  cover: { height: 78 },
  body: { paddingTop: 3, paddingHorizontal: 6, paddingBottom: 7, gap: 4 },
  title: { fontSize: 13, lineHeight: 20, fontWeight: '700' },
  tags: {
    flexDirection: 'row',
    gap: 4,
    minHeight: 18.34,
    overflow: 'hidden',
  },
  tagSlot: { flexShrink: 1, minWidth: 0 },
  darkTag: {
    fontSize: 10,
    lineHeight: 14,
    paddingHorizontal: 6,
    paddingVertical: 1.5,
    borderWidth: 1,
    borderRadius: 9,
    flexShrink: 1,
  },
  row4: { flexDirection: 'row', alignItems: 'center', gap: 4, minWidth: 0 },
  shrink: { flexShrink: 1, minWidth: 0 },
  meta: { fontSize: 10, lineHeight: 14 },
  price: { fontWeight: '700', lineHeight: 18 },
  unit: { fontSize: 9 },
  amount: { fontSize: 13 },
  per: { fontWeight: '500', fontSize: 12 },
  faces: { flexDirection: 'row' },
  face: { width: 14, height: 14, borderRadius: 7 },
  faceOverlap: { marginLeft: -4.5 },
  heart: {
    position: 'absolute',
    top: 0,
    right: 0,
    width: 44,
    height: 44,
    alignItems: 'flex-end',
    paddingTop: 2,
    paddingRight: 2,
  },
});
