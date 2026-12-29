import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Image, StyleSheet, Text, View } from 'react-native';
import type {
  ImageSourcePropType,
  ImageStyle,
  StyleProp,
  ViewStyle,
} from 'react-native';
import { useBiz } from '../theme';
import { medalAssetPath } from '../biz/membership';

export const SHOP_COVER_FALLBACK = require('../../assets/miniapp/shop_cover_fallback.webp');
export const SHOP_COVER_FALLBACK_DARK = require('../../assets/miniapp/shop_cover_fallback_dark.webp');

/** 只用于店铺封面;按 App 外观切换素材,不影响相册、景区或头像。 */
export function ShopCover(
  props: Omit<NetImageProps, 'fallback' | 'fallbackSource'>,
) {
  const { isDark } = useBiz();
  return (
    <NetImage
      {...props}
      fallbackSource={
        props.url?.trim()
          ? undefined
          : isDark
          ? SHOP_COVER_FALLBACK_DARK
          : SHOP_COVER_FALLBACK
      }
    />
  );
}

type NetImageProps = {
  url: string | null | undefined;
  style?: StyleProp<ViewStyle>;
  /** 圆角;圆形头像给尺寸的一半。 */
  radius?: number;
  /** 取不到时在占位底上写的一句话(「暂无店铺图片」);不给只留占位底。 */
  fallback?: string;
  fallbackSource?: ImageSourcePropType;
  accessibilityLabel?: string;
  testID?: string;
  /**
   * 通知调用方刷新短时签名；组件本身不请求业务接口。同一个地址先自动重试 [NET_IMAGE_RETRIES] 次,
   * 重试也失败才回调(一个地址只回调一次)。
   */
  onLoadError?: (url: string) => void;
};

/** 同一个地址加载失败后自动重试几次(弱网、Fresco 偶发解码失败);签名过期这类重试无用的交给 onLoadError。 */
export const NET_IMAGE_RETRIES = 1;
/** 重试前等多久(毫秒):立刻重试常常撞上同一次网络抖动。 */
export const NET_IMAGE_RETRY_MS = 600;

/**
 * 网络图片,对照 Compose `NetImage`:先铺浅橙占位底(`background.accentSoft`;深色用中性灰 `surface.neutral`),图到了盖上去;没有地址或取失败时
 * 留占位底,有 [fallbackSource] 则铺本地兜底图,否则有 [fallback] 再写一句。解码、缩放、内存缓存交给 RN 的 Image(安卓上是 Fresco)。
 * 后端给的多是 15 分钟到 1 小时有效的签名地址,Fresco 按完整地址缓存,换了签名会重新下载;不落盘缓存签名地址。
 * 地址原样交给 Image,不做任何编码/解码(签名里的 `%2B` 解成 `+`/空格就 403)。
 * 失败后隔 [NET_IMAGE_RETRY_MS] 换一个 key 重新挂 Image 重试一次;仍失败才算失败、回调 [onLoadError]。
 */
export function NetImage({
  url,
  style,
  radius = 0,
  fallback,
  fallbackSource,
  accessibilityLabel,
  testID,
  onLoadError,
}: NetImageProps) {
  const b = useBiz();
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  // 当前地址第几次尝试(0 = 首次);换地址从 0 重来
  const [attempt, setAttempt] = useState<{ url: string | null; n: number }>({
    url: url ?? null,
    n: 0,
  });
  const n = attempt.url === (url ?? null) ? attempt.n : 0;
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const onErrorRef = useRef(onLoadError);
  onErrorRef.current = onLoadError;
  useEffect(
    () => () => {
      if (timer.current) {
        clearTimeout(timer.current);
      }
    },
    [],
  );
  useEffect(() => {
    // 换了地址:作废上一个地址排着的重试
    if (timer.current) {
      clearTimeout(timer.current);
      timer.current = null;
    }
  }, [url]);
  const show = url != null && url !== '' && failedUrl !== url;
  const fail = (u: string) => {
    if (u !== url || timer.current) {
      return;
    }
    if (n < NET_IMAGE_RETRIES) {
      timer.current = setTimeout(() => {
        timer.current = null;
        setAttempt({ url: u, n: n + 1 });
      }, NET_IMAGE_RETRY_MS);
      return;
    }
    setFailedUrl(u);
    onErrorRef.current?.(u);
  };
  return (
    <View
      testID={testID}
      accessible={accessibilityLabel != null}
      accessibilityRole={accessibilityLabel != null ? 'image' : undefined}
      accessibilityLabel={accessibilityLabel}
      style={[
        styles.box,
        {
          // 深色下浅橙底(#3D2C22)发褐、像脏图,换成中性灰
          backgroundColor: b.isDark
            ? b.c.surface.neutral
            : b.c.background.accentSoft,
          borderRadius: radius,
        },
        style,
      ]}
    >
      {fallbackSource ? (
        <Image
          fadeDuration={0}
          testID={testID ? `${testID}-fallback` : 'shop-cover-fallback'}
          source={fallbackSource}
          resizeMode="contain"
          style={[
            StyleSheet.absoluteFill,
            // require 图片带固有尺寸,必须覆盖为容器尺寸,否则小封面只露出左上留白。
            {
              width: '100%',
              height: '100%',
              borderRadius: radius,
            } as ImageStyle,
          ]}
        />
      ) : !show && fallback ? (
        <Text style={b.type.cardMeta}>{fallback}</Text>
      ) : null}
      {show ? (
        <Image
          // 重试时换 key 重新挂载,Fresco 会重新发请求(失败的请求不进缓存)
          key={`try-${n}`}
          fadeDuration={0}
          testID={testID ? `${testID}-img` : undefined}
          source={{ uri: url }}
          resizeMode="cover"
          onError={() => fail(url)}
          style={[
            StyleSheet.absoluteFill,
            { borderRadius: radius } as ImageStyle,
          ]}
        />
      ) : null}
    </View>
  );
}

/**
 * 封面候选链:按顺序取第一个没失败过的地址(如路线封面 → 第一个有图的地点),一个失败了换下一个;全失败或全空为 null
 * (调用方画品牌渐变等兜底)。失败记在本组件里,地址换了(重新签名)就是新地址,会重新尝试。
 * 返回的 onError 直接接 NetImage 的 onLoadError(NetImage 已自动重试过),并转告 [onLoadError] 让调用方去重取签名。
 */
export function useCoverChain(
  urls: ReadonlyArray<string | null | undefined>,
  onLoadError?: (url: string) => void,
): { url: string | null; onError: (url: string) => void } {
  const [failed, setFailed] = useState<ReadonlySet<string>>(() => new Set());
  const list: string[] = [];
  for (const u of urls) {
    if (u != null && u.trim() !== '' && !list.includes(u)) {
      list.push(u);
    }
  }
  const url = list.find(u => !failed.has(u)) ?? null;
  const cb = useRef(onLoadError);
  cb.current = onLoadError;
  const onError = useCallback((u: string) => {
    setFailed(s => (s.has(u) ? s : new Set(s).add(u)));
    cb.current?.(u);
  }, []);
  return { url, onError };
}

/** 封面失败后等多久再去重取签名:同一屏几张卡一起失败时合成一次请求。 */
export const COVER_REFRESH_DEBOUNCE_MS = 300;

/**
 * 封面加载失败 → 重取短时签名的防抖器:返回的 `report(id)` 给每张卡的 onLoadError 用。
 * 同一个 id 在本组件存活期间只触发一次(重取回来的新签名再失败就不再刷,交给封面兜底);
 * [COVER_REFRESH_DEBOUNCE_MS] 内报上来的 id 合成一批交给 [refresh]。[scope] 变了(换了一个人、一个列表)重新计。
 */
export function useCoverRefresh(
  refresh: (ids: string[]) => void,
  scope?: string | null,
): (id: string) => void {
  const done = useRef(new Set<string>());
  const batch = useRef<string[]>([]);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const fn = useRef(refresh);
  fn.current = refresh;
  useEffect(() => {
    done.current = new Set();
    batch.current = [];
    return () => {
      if (timer.current) {
        clearTimeout(timer.current);
        timer.current = null;
      }
    };
  }, [scope]);
  return useCallback((id: string) => {
    if (done.current.has(id)) {
      return;
    }
    done.current.add(id);
    batch.current.push(id);
    if (timer.current) {
      return;
    }
    timer.current = setTimeout(() => {
      timer.current = null;
      const ids = batch.current;
      batch.current = [];
      if (ids.length) {
        fn.current(ids);
      }
    }, COVER_REFRESH_DEBOUNCE_MS);
  }, []);
}

type AvatarProps = {
  url: string | null | undefined;
  name: string | null | undefined;
  size: number;
  /** 选默认头像用的稳定标识(账号 id);不给时用名字。 */
  seed?: string | null;
  style?: StyleProp<ViewStyle>;
  testID?: string;
};

/** 设计稿默认头像一共 3 张(Figma「晃儿IP以及其他设计 / 默认头像」1764:83164),随 APK 打在 assets/avatars/。 */
export const DEFAULT_AVATAR_COUNT = 3;

/** 按账号固定选一张默认头像(1..3):同一个人永远同一张,不同人尽量分开。 */
export function defaultAvatarIndex(seed: string | null | undefined): number {
  const s = seed ?? '';
  let h = 0;
  for (let i = 0; i < s.length; i++) {
    h = (h * 31 + s.charCodeAt(i)) % 2147483647;
  }
  return (Math.abs(h) % DEFAULT_AVATAR_COUNT) + 1;
}

/** 默认头像:设计稿的插画头像,按 [seed] 固定选一张,铺满圆形。 */
export function DefaultAvatar({
  size,
  seed,
}: {
  size: number;
  seed?: string | null;
}) {
  const n = defaultAvatarIndex(seed);
  return (
    <View
      testID="avatar-fallback"
      pointerEvents="none"
      style={[StyleSheet.absoluteFill, styles.clip, { borderRadius: size / 2 }]}
    >
      <Image
        fadeDuration={0}
        testID={`avatar-default-${n}`}
        source={{ uri: `asset:/avatars/default-${n}.webp` }}
        resizeMode="cover"
        style={{ width: size, height: size }}
      />
    </View>
  );
}

/**
 * 圆形头像:有图时铺图;没设头像或图加载失败时画设计稿默认头像(3 张插画按账号固定选一张,见 [DefaultAvatar])。
 * 不写名字首字。`name` 只作读屏说明,`seed` 不给时也用它选默认头像。
 */
export function Avatar({ url, name, size, seed, style, testID }: AvatarProps) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const show = url != null && url !== '' && failedUrl !== url;
  return (
    <View
      testID={testID}
      accessibilityLabel={name ?? undefined}
      style={[
        styles.avatar,
        { width: size, height: size, borderRadius: size / 2 },
        style,
      ]}
    >
      {show ? (
        <Image
          fadeDuration={0}
          testID={testID ? `${testID}-img` : undefined}
          source={{ uri: url }}
          resizeMode="cover"
          onError={() => setFailedUrl(url)}
          style={[StyleSheet.absoluteFill, { borderRadius: size / 2 }]}
        />
      ) : (
        <DefaultAvatar size={size} seed={seed ?? name} />
      )}
    </View>
  );
}

type MedalImageProps = {
  code: string;
  level: number | null;
  lit: boolean;
  size: number;
  testID?: string;
};

/**
 * 勋章图:APK assets/membership/ 里的同一套图(同 Compose `MedalArt`),`asset:/` 地址给 Image,不走网络;
 * 认不出的 code 画一个灰圆占位。
 */
export function MedalImage({
  code,
  level,
  lit,
  size,
  testID,
}: MedalImageProps) {
  const b = useBiz();
  const path = medalAssetPath(code, level, lit);
  if (!path) {
    return (
      <View
        testID={testID}
        style={{
          width: size,
          height: size,
          borderRadius: size / 2,
          backgroundColor: b.c.surface.neutral,
        }}
      />
    );
  }
  return (
    <Image
      fadeDuration={0}
      testID={testID}
      source={{ uri: `asset:/${path}` }}
      style={{ width: size, height: size }}
      resizeMode="contain"
    />
  );
}

const styles = StyleSheet.create({
  clip: { overflow: 'hidden' },
  box: { overflow: 'hidden', alignItems: 'center', justifyContent: 'center' },
  avatar: {
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
  },
});
