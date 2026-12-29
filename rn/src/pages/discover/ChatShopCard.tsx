import React, { useCallback, useEffect, useRef, useState } from 'react';
import { View } from 'react-native';
import { bizApi } from '../../api';
import type { ShopItem } from '../../api';
import { host } from '../../bridge/host';
import { XhThemeProvider } from '../../theme';
import { MiniAppearanceContext } from '../../ui/miniapp';
import { useDiscoverAppearance } from './appearance';
import { DiscoverShopCard, useCardFavorites } from './libCards';

type Props = { token: string; shop: ShopItem; width: number };

/** 聊天气泡中的嵌入根，不加整页的安全区、背景或返回键处理。 */
export function ChatShopCard(props: Props) {
  return (
    <XhThemeProvider>
      <Card {...props} />
    </XhThemeProvider>
  );
}

function Card({ token, shop, width }: Props) {
  const appearance = useDiscoverAppearance();
  const [coverUrl, setCoverUrl] = useState(shop.coverUrl);
  const refreshState = useRef({ active: true, attempted: false });
  useEffect(() => {
    const state = { active: true, attempted: false };
    refreshState.current = state;
    setCoverUrl(shop.coverUrl);
    return () => {
      state.active = false;
    };
  }, [shop.id, shop.coverUrl]);
  const refreshCover = useCallback(
    (failedUrl: string) => {
      const state = refreshState.current;
      if (!state.active || state.attempted || failedUrl !== coverUrl) return;
      state.attempted = true;
      bizApi
        .shop(shop.id)
        .then(detail => {
          const fresh = detail.shop.coverUrl;
          if (
            state.active &&
            refreshState.current === state &&
            fresh?.trim() &&
            fresh !== failedUrl
          ) {
            setCoverUrl(fresh);
          }
        })
        .catch(() => {
          // 刷新失败保留占位，不重复请求，也不将旧地址当成可用封面。
        });
    },
    [shop.id, coverUrl],
  );
  const displayedShop = { ...shop, coverUrl };
  const favorites = useCardFavorites('SHOP', [shop.id]);
  return (
    <MiniAppearanceContext.Provider value={appearance}>
      <View
        collapsable={false}
        style={{ width }}
        onLayout={e =>
          host.chatCardEvent(token, 'height', e.nativeEvent.layout.height)
        }
      >
        <DiscoverShopCard
          shop={displayedShop}
          width={width}
          onCoverError={refreshCover}
          favorite={favorites.of(shop.id, shop.name, coverUrl)}
          onPress={() => host.chatCardEvent(token, 'open', 0)}
        />
      </View>
    </MiniAppearanceContext.Provider>
  );
}
