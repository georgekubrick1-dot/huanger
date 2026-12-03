import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  Image,
  PixelRatio,
  Pressable,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import type { LayoutChangeEvent } from 'react-native';
import { alpha, useBiz } from '../../theme';
import { bizApi, failed, loading, ready } from '../../api';
import type { Loadable, MapLine, MapPoint } from '../../api';
import { Spinner, XhIcon } from '../../ui';
import { MAP_RATIO, mapSize } from './rules';
import { AmapRouteMap, MapLegend, useNativeMap } from './amap';

/*
 * 有坐标时用高德原生交互地图(amap.tsx,同小程序 `<map>`);原生地图起不来(没 Key、SDK 初始化失败)时退回下面的静态图。
 * 静态图:照 Compose `RouteDetailScreen.kt` 的 MapCard / MapImage 与 `BizStates.kt` 的 RouteMapState:
 * 图是后端用高德静态图生成的 PNG(`GET /v1/routes/:id/map/image`,经原生桥 requestImage 拿 data URI),按要的像素尺寸取,
 * 同一尺寸取到了不重取,失败可重试。
 */

type ImageKey = string;
const keyOf = (w: number, h: number): ImageKey => `${w}x${h}`;

export type RouteMap = {
  /** 有坐标的节点;取不到时为 null。 */
  points: MapPoint[] | null;
  /** 分段的线(按交通方式分色);取不到时为空。 */
  lines: MapLine[];
  image: (w: number, h: number) => Loadable<string>;
  /** 第一次要某个尺寸时开始取;取过的不重取。 */
  request: (w: number, h: number) => void;
  retry: (w: number, h: number) => void;
};

/** 一条路线的地图状态(点位 + 按尺寸缓存的图)。 */
export function useRouteMap(id: string): RouteMap {
  const [points, setPoints] = useState<MapPoint[] | null>(null);
  const [lines, setLines] = useState<MapLine[]>([]);
  const [images, setImages] = useState<Record<ImageKey, Loadable<string>>>({});
  const started = useRef(new Set<ImageKey>());
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    started.current.clear();
    setImages({});
    setPoints(null);
    setLines([]);
    bizApi.routeMap(id).then(
      m => {
        if (alive.current) {
          setPoints(m.points);
          setLines(m.lines);
        }
      },
      () => {},
    );
    return () => {
      alive.current = false;
    };
  }, [id]);
  const fetchImage = useCallback(
    (w: number, h: number) => {
      const k = keyOf(w, h);
      started.current.add(k);
      setImages(s => ({ ...s, [k]: loading }));
      bizApi.routeMapImage(id, w, h).then(
        uri => alive.current && setImages(s => ({ ...s, [k]: ready(uri) })),
        e => alive.current && setImages(s => ({ ...s, [k]: failed(e) })),
      );
    },
    [id],
  );
  const image = useCallback(
    (w: number, h: number): Loadable<string> => images[keyOf(w, h)] ?? loading,
    [images],
  );
  // 第一次要某个尺寸时开始取(渲染后,避免在渲染里改状态)
  const request = useCallback(
    (w: number, h: number) => {
      if (!started.current.has(keyOf(w, h))) {
        fetchImage(w, h);
      }
    },
    [fetchImage],
  );
  const retry = useCallback(
    (w: number, h: number) => {
      const cur = images[keyOf(w, h)];
      if (cur == null || cur.kind === 'failed') {
        fetchImage(w, h);
      }
    },
    [images, fetchImage],
  );
  return { points, lines, image, request, retry };
}

/** 取并显示一张路线图;取的时候转圈,失败是占位、「地图暂时加载不出来」和「重试」。 */
function MapImage({
  map,
  w,
  h,
  fit,
  imageStyle,
}: {
  map: RouteMap;
  w: number;
  h: number;
  fit: 'cover' | 'contain';
  imageStyle?: object;
}) {
  const b = useBiz();
  const { request } = map;
  useEffect(() => {
    if (w > 0 && h > 0) {
      request(w, h);
    }
  }, [request, w, h]);
  const state = map.image(w, h);
  if (state.kind === 'ready') {
    return (
      <Image
        fadeDuration={0}
        testID="route-map-image"
        accessibilityLabel="路线地图"
        source={{ uri: state.value }}
        resizeMode={fit}
        style={[StyleSheet.absoluteFill, imageStyle]}
      />
    );
  }
  if (state.kind === 'loading') {
    return (
      <View style={[StyleSheet.absoluteFill, styles.center]}>
        <Spinner size="small" />
      </View>
    );
  }
  return (
    <View
      testID="route-map-failed"
      style={[StyleSheet.absoluteFill, styles.center, styles.failGap]}
    >
      <XhIcon name="route" color={b.c.brand.primarySoft} size={28} />
      <Text style={b.type.hint}>地图暂时加载不出来</Text>
      <Pressable
        testID="route-map-retry"
        accessibilityRole="button"
        onPress={() => map.retry(w, h)}
        style={[styles.retry, { backgroundColor: b.c.background.accentSoft }]}
      >
        <Text
          style={[b.type.caption, styles.semibold, { color: b.c.brand.onSoft }]}
        >
          重试
        </Text>
      </Pressable>
    </View>
  );
}

/** 角上的「高德地图」(静态图来自高德,要注明)。 */
function AmapMark({ top }: { top?: boolean }) {
  const b = useBiz();
  return (
    <View
      pointerEvents="none"
      style={[
        styles.mark,
        top ? styles.markTop : styles.markBottom,
        { backgroundColor: alpha(b.c.surface.default, 0.7) },
      ]}
    >
      <Text style={[b.type.cardMeta, { color: b.c.text.secondary }]}>
        高德地图
      </Text>
    </View>
  );
}

/** 路线地图卡里的那张图:按卡片像素宽高要图,点开全屏。 */
export function MapCardImage({
  map,
  onOpen,
}: {
  map: RouteMap;
  onOpen: () => void;
}) {
  const b = useBiz();
  const [size, setSize] = useState<[number, number]>([0, 0]);
  const onLayout = (e: LayoutChangeEvent) => {
    const r = PixelRatio.get();
    const { width, height } = e.nativeEvent.layout;
    const next = mapSize(width * r, height * r);
    if (next[0] !== size[0] || next[1] !== size[1]) {
      setSize(next);
    }
  };
  return (
    <Pressable
      testID="route-map"
      accessibilityRole="button"
      accessibilityHint="全屏查看路线地图"
      onPress={onOpen}
      onLayout={onLayout}
      style={[
        styles.card,
        { aspectRatio: MAP_RATIO, backgroundColor: b.c.background.accentSoft },
      ]}
    >
      {size[0] > 0 ? (
        <MapImage map={map} w={size[0]} h={size[1]} fit="cover" />
      ) : null}
      <AmapMark />
    </Pressable>
  );
}

/**
 * 设计稿「路线详情｜城市漫游」顶上露出的那段地图,照小程序 `route/detail` 的 `<map enable-scroll enable-zoom bindmarkertap>`:
 * 详情页直接就是能拖、能缩放的高德地图,点站点标记回调 `onStop`(下标同 map.points),不再另开全屏地图页。
 * 地图放在滚动区最上面,面板圆角压上来 `window` 以下那一截;原生地图起不来时退回静态图(不能点站点)。
 */
export function MapBackdrop({
  map,
  onStop,
  height,
  window,
  topInset,
  style,
}: {
  map: RouteMap;
  /** 点地图上的站点(下标同 map.points) */
  onStop: (index: number) => void;
  height: number;
  /** 面板上面露出地图的那段高度(含状态栏):取景时站点都框在这段里 */
  window: number;
  topInset: number;
  style?: object;
}) {
  const [native, fail] = useNativeMap();
  if (native && map.points && map.points.length > 0) {
    return (
      <View testID="route-map" style={[styles.backdrop, { height }, style]}>
        <AmapRouteMap
          points={map.points}
          lines={map.lines}
          fitPadding={[
            topInset + TOP_BAR + MARKER_ABOVE,
            LABEL_RIGHT,
            Math.max(0, height - window) + FIT_GAP,
            FIT_SIDE,
          ]}
          onMarkerPress={onStop}
          onError={fail}
          style={StyleSheet.absoluteFill}
        />
        <MapLegend
          lines={map.lines}
          style={[styles.legendOnBackdrop, { top: window - LEGEND_ABOVE }]}
        />
      </View>
    );
  }
  return <StaticBackdrop map={map} height={height} style={style} />;
}

/** 取景留白(dp):站点标记往上长 54、站名卡片往右伸 130,照小程序 mapTopPadding / mapSidePadding 的意思留够。 */
const TOP_BAR = 48;
const MARKER_ABOVE = 60;
const LABEL_RIGHT = 140;
const FIT_SIDE = 40;
const FIT_GAP = 56;
/**
 * 图例条高 34,离面板上沿 12(小程序 legendHeight + sectionGap)。
 * `window` 量到的是面板上沿再往下 24(面板圆角压进地图的那截,同详情页 PANEL_OVERLAP),
 * 所以从 `window` 往上要减去这 24,不然图例会压进面板 12。
 */
const PANEL_OVERLAP = 24;
const LEGEND_ABOVE = PANEL_OVERLAP + 12 + 34;

function StaticBackdrop({
  map,
  height,
  style,
}: {
  map: RouteMap;
  height: number;
  style?: object;
}) {
  const b = useBiz();
  const [size, setSize] = useState<[number, number]>([0, 0]);
  const onLayout = (e: LayoutChangeEvent) => {
    const r = PixelRatio.get();
    const { width, height: h } = e.nativeEvent.layout;
    const next = mapSize(width * r, h * r);
    if (next[0] !== size[0] || next[1] !== size[1]) {
      setSize(next);
    }
  };
  return (
    <View
      testID="route-map"
      onLayout={onLayout}
      style={[
        styles.backdrop,
        { height, backgroundColor: b.c.background.accentSoft },
        style,
      ]}
    >
      {size[0] > 0 ? (
        <MapImage map={map} w={size[0]} h={size[1]} fit="cover" />
      ) : null}
      {b.isDark ? (
        // 高德静态图只有浅色:深色下压暗,顶栏白字和页面底色才接得上
        <View
          pointerEvents="none"
          style={[StyleSheet.absoluteFill, styles.dim]}
        />
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  center: { alignItems: 'center', justifyContent: 'center' },
  failGap: { gap: 6 },
  semibold: { fontWeight: '600' },
  medium: { fontWeight: '500' },
  retry: { borderRadius: 999, paddingHorizontal: 12, paddingVertical: 4 },
  card: { width: '100%', borderRadius: 8, overflow: 'hidden' },
  backdrop: { width: '100%', overflow: 'hidden' },
  legendOnBackdrop: { position: 'absolute', left: 8 },
  dim: { backgroundColor: 'rgba(0,0,0,0.45)' },
  mark: {
    position: 'absolute',
    borderRadius: 4,
    paddingHorizontal: 5,
    paddingVertical: 1,
  },
  markBottom: { right: 6, bottom: 6 },
  markTop: { right: 8, top: 8 },
});
