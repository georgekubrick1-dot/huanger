import React, { useCallback, useEffect, useRef, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import { bizApi } from '../../api';
import type { RouteItem } from '../../api';
import { host } from '../../bridge/host';
import { XhThemeProvider } from '../../theme';
import { XhButton } from '../../ui';
import { MiniAppearanceContext } from '../../ui/miniapp';
import { useDiscoverAppearance } from './appearance';
import { DiscoverRouteCard, useCardFavorites } from './libCards';

/** Compose 侧卡片里已有的轻量字段:取到完整路线前、取不到时先画同款卡兜底。 */
export type ChatRouteSeed = {
  title?: string | null;
  cityName?: string | null;
  date?: string | null;
  coverUrl?: string | null;
  status?: string | null;
  stopCount?: number | null;
};

type Props = {
  token: string;
  routeId: string;
  width: number;
  seed?: ChatRouteSeed | null;
  /** 草稿路线「发布到闲晃找搭子」的文字;不给或 showPublish 为假时不画按钮。 */
  publishLabel?: string | null;
  showPublish?: boolean;
};

/**
 * 同一进程的 JS 运行时里各张聊天卡共用:Compose 收起发布按钮会重建 surface、滚回屏幕也会重建,
 * 已经取到的完整路线直接用,不先闪一下兜底卡。
 */
const fetched = new Map<string, RouteItem>();

/** 测试用:清掉已取到的路线。 */
export function resetChatRouteCache() {
  fetched.clear();
}

/** 没取到完整路线时按轻量字段拼一条 RouteItem;站点只有个数(标题留空,libList 会跳过),标签写地点数。 */
export function seedRoute(id: string, seed?: ChatRouteSeed | null): RouteItem {
  const stops = Math.max(0, Math.min(20, seed?.stopCount ?? 0));
  return {
    id,
    title: seed?.title ?? '',
    cityName: seed?.cityName ?? null,
    date: seed?.date ?? null,
    description: null,
    status: seed?.status ?? null,
    recruitmentStatus: null,
    meetingName: null,
    maxParticipants: null,
    memberCount: 0,
    applyDeadlineAt: null,
    requiresApproval: false,
    coverUrl: seed?.coverUrl ?? null,
    nodes: Array.from({ length: stops }, (_, i) => ({
      title: '',
      type: null,
      startAt: null,
      durationMin: null,
      note: null,
      transportMode: null,
      transportMin: null,
      coverUrl: null,
      lat: null,
      lng: null,
      sortOrder: i,
      placeId: null,
      address: null,
      hoursSource: null,
      prepaid: false,
      deal: null,
    })),
    ownerId: null,
    departureAt: null,
    estimatedEndAt: null,
    requirements: null,
    publishedAt: null,
    meetingNote: null,
    costMode: 'SELF_PAY',
    pricePerPersonCents: null,
    splitStatus: null,
    formedAt: null,
    displayPrice: null,
    hostName: null,
    hostAvatarUrl: null,
    hostLevel: null,
    // 站点名要等完整路线;先用地点数顶上卡片标签
    tags: stops ? [`${stops} 个地点`] : [],
    distanceKm: null,
    memberAvatarUrls: [],
  };
}

/** 聊天气泡中的路线卡嵌入根:直接画发现页「今日路线」的 DiscoverRouteCard,不加整页安全区、背景或返回键处理。 */
export function ChatRouteCard(props: Props) {
  return (
    <XhThemeProvider>
      <Card {...props} />
    </XhThemeProvider>
  );
}

function Card({
  token,
  routeId,
  width,
  seed,
  publishLabel,
  showPublish,
}: Props) {
  const appearance = useDiscoverAppearance();
  const [full, setFull] = useState<RouteItem | null>(
    () => fetched.get(routeId) ?? null,
  );
  useEffect(() => {
    let active = true;
    const cached = fetched.get(routeId);
    setFull(cached ?? null);
    if (cached || !routeId) {
      return;
    }
    bizApi
      .route(routeId)
      .then(info => {
        if (info.route.id) {
          fetched.set(routeId, info.route);
          if (active) setFull(info.route);
        }
      })
      .catch(() => {
        // 取不到(删了、没网、没权限)就一直用兜底卡,不重试、不留空白
      });
    return () => {
      active = false;
    };
  }, [routeId]);
  // 封面签名过期(聊天记录里的卡常是几小时前的):丢掉共用缓存,按 id 重取一次详情换新签名;每张卡只刷一次
  const refreshed = useRef<string | null>(null);
  const onCoverError = useCallback(() => {
    if (!routeId || refreshed.current === routeId) {
      return;
    }
    refreshed.current = routeId;
    fetched.delete(routeId);
    bizApi
      .route(routeId)
      .then(info => {
        if (info.route.id) {
          fetched.set(routeId, info.route);
          setFull(info.route);
        }
      })
      .catch(() => {
        // 取不到就留卡片自己的兜底(地点图或占位)
      });
  }, [routeId]);
  const route = full ?? seedRoute(routeId, seed);
  const favorites = useCardFavorites('ROUTE', [routeId]);
  return (
    <MiniAppearanceContext.Provider value={appearance}>
      <View
        collapsable={false}
        style={{ width }}
        testID="chat-route-card"
        onLayout={e =>
          host.chatCardEvent(token, 'height', e.nativeEvent.layout.height)
        }
      >
        <DiscoverRouteCard
          route={route}
          favorite={favorites.of(routeId, route.title, route.coverUrl)}
          onPress={() => host.chatCardEvent(token, 'open', 0)}
          onCoverError={onCoverError}
        />
        {showPublish && publishLabel ? (
          <XhButton
            testID="chat-route-publish"
            label={publishLabel}
            variant="secondary"
            fullWidth
            style={styles.publish}
            onPress={() => host.chatCardEvent(token, 'publish', 0)}
          />
        ) : null}
      </View>
    </MiniAppearanceContext.Provider>
  );
}

const styles = StyleSheet.create({ publish: { marginTop: 8 } });
