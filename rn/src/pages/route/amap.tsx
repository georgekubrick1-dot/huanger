import React, { useMemo, useState } from 'react';
import { Image, StyleSheet, Text, View } from 'react-native';
import type { StyleProp, ViewStyle } from 'react-native';
import { useBiz } from '../../theme';
import type { MapLine, MapLineMode, MapPoint } from '../../api';
import XhAmapView from '../../native/XhAmapViewNativeComponent';

/*
 * 高德原生交互地图(原生组件 XhAmapView,app/.../rn/map/XhAmapView.kt),照小程序 `route/detail` 的 `<map>`:
 * 起点 / 途经 / 终点标记带站名卡片、按段分色的线(步行虚线)、线上交通图标、取景框住所有站点、底下的交通方式图例。
 * 颜色、线宽、标记尺寸取小程序 `generated-detail-tokens.ts`(路线详情设计令牌),图标是小程序同一批 PNG。
 */

/** 小程序路线详情令牌里的线色(walking / transit / subway / bicycling;驾车令牌没有,同小程序退回公交色)。 */
export const LINE_COLORS: Record<MapLineMode, string> = {
  walking: '#535566',
  transit: '#078DFF',
  subway: '#7922D9',
  bicycling: '#388A43',
  driving: '#078DFF',
};

/** 相距 40 米内的站点算挤在一起,标记左右错开(小程序 clusteredMarkerLayout)。 */
const NEARBY_KM = 0.04;
/** 错开的步长(touchTargetMin 44 + space.sm 8 再加 8)与上限(route-marker-theme maxOffset)。 */
const OFFSET_STEP = 60;
const MAX_OFFSET = 128;

const km = (a: MapPoint, b: MapPoint) => {
  const r = Math.PI / 180;
  const x = (b.lng - a.lng) * r * Math.cos(((a.lat + b.lat) / 2) * r);
  const y = (b.lat - a.lat) * r;
  return Math.hypot(x, y) * 6371;
};

/** 每个站点的左右错开量(dp):挤在一起的一组按顺序左右排开。 */
export function markerOffsets(points: MapPoint[]): number[] {
  const groups: number[][] = [];
  points.forEach((p, i) => {
    const g = groups.find(x => x.some(j => km(points[j]!, p) <= NEARBY_KM));
    if (g) {
      g.push(i);
    } else {
      groups.push([i]);
    }
  });
  const out = points.map(() => 0);
  for (const g of groups) {
    g.forEach((i, slot) => {
      const v = Math.round((slot - (g.length - 1) / 2) * OFFSET_STEP);
      out[i] = Math.max(-MAX_OFFSET, Math.min(MAX_OFFSET, v));
    });
  }
  return out;
}

/** 给原生组件的场景(XhAmapView.kt 的 Scene.parse 读这个格式)。 */
export type MapScene = {
  points: Array<{
    lat: number;
    lng: number;
    title: string;
    role: 'start' | 'stop' | 'end';
    number: number;
    offset: number;
  }>;
  lines: Array<{ mode: MapLineMode; path: Array<[number, number]> }>;
  style: {
    colors: Record<MapLineMode, string>;
    surface: string;
    ink: string;
    muted: string;
    lineWidth: number;
    lineBorder: number;
    transportSize: number;
  };
};

export function mapScene(points: MapPoint[], lines: MapLine[]): MapScene {
  const offsets = markerOffsets(points);
  return {
    points: points.map((p, i) => ({
      lat: p.lat,
      lng: p.lng,
      title: p.title || '路线站点',
      role: i === 0 ? 'start' : i === points.length - 1 ? 'end' : 'stop',
      number: i + 1,
      offset: offsets[i] ?? 0,
    })),
    lines: lines.map(l => ({ mode: l.mode, path: l.path })),
    style: {
      colors: LINE_COLORS,
      // 站名卡片:深浅色都是白底黑字(设计稿深色态也一样)
      surface: '#FFFFFF',
      ink: '#232323',
      muted: '#656565',
      lineWidth: 8,
      lineBorder: 1,
      transportSize: 38,
    },
  };
}

/** 图例顺序与文案,同小程序 route-detail-legend。 */
const LEGEND: Array<{ mode: MapLineMode; label: string }> = [
  { mode: 'subway', label: '轨道交通' },
  { mode: 'transit', label: '公交' },
  { mode: 'bicycling', label: '骑行' },
  { mode: 'walking', label: '步行' },
  { mode: 'driving', label: '驾车' },
];

const LEGEND_ICONS: Partial<Record<MapLineMode, number>> = {
  subway: require('../../../assets/route-map/legend-subway-marker.png'),
  transit: require('../../../assets/route-map/legend-transit.png'),
  bicycling: require('../../../assets/route-map/legend-bicycling.png'),
  walking: require('../../../assets/route-map/legend-walking.png'),
};

/** 这条路线用到的交通方式(按图例顺序)。 */
export function lineModes(lines: MapLine[]): MapLineMode[] {
  const used = new Set(lines.map(l => l.mode));
  return LEGEND.map(x => x.mode).filter(m => used.has(m));
}

/** 地图上的交通方式图例(白底圆角条,图标 + 文字)。 */
export function MapLegend({
  lines,
  style,
}: {
  lines: MapLine[];
  style?: StyleProp<ViewStyle>;
}) {
  const b = useBiz();
  const modes = lineModes(lines);
  if (modes.length === 0) {
    return null;
  }
  return (
    <View
      testID="route-map-legend"
      pointerEvents="none"
      style={[styles.legend, { backgroundColor: b.c.surface.default }, style]}
    >
      {LEGEND.filter(x => modes.includes(x.mode)).map(x => (
        <View key={x.mode} style={styles.legendItem}>
          {LEGEND_ICONS[x.mode] != null ? (
            <Image
              fadeDuration={0}
              source={LEGEND_ICONS[x.mode]!}
              resizeMode="contain"
              style={
                x.mode === 'walking' ? styles.legendDash : styles.legendIcon
              }
            />
          ) : (
            <View
              style={[
                styles.legendLine,
                { backgroundColor: LINE_COLORS[x.mode] },
              ]}
            />
          )}
          <Text style={[styles.legendText, { color: b.c.text.secondary }]}>
            {x.label}
          </Text>
        </View>
      ))}
    </View>
  );
}

/**
 * 交互地图本体。`fitPadding` 是上右下左留白(dp),地图上压着面板时下边留到面板顶;
 * `fitKey` 变了就重新取景。原生地图起不来(没有 Key、SDK 初始化失败)时调 onError,调用方换成静态图。
 */
export function AmapRouteMap({
  points,
  lines,
  fitPadding,
  fitKey = 0,
  interactive = true,
  onMarkerPress,
  onError,
  style,
  testID = 'route-amap',
}: {
  points: MapPoint[];
  lines: MapLine[];
  fitPadding: [number, number, number, number];
  fitKey?: number;
  interactive?: boolean;
  onMarkerPress?: (index: number) => void;
  onError?: (message: string) => void;
  style?: StyleProp<ViewStyle>;
  testID?: string;
}) {
  const b = useBiz();
  const scene = useMemo(
    () => JSON.stringify(mapScene(points, lines)),
    [points, lines],
  );
  return (
    <XhAmapView
      testID={testID}
      accessibilityLabel="路线地图"
      scene={scene}
      fitPadding={fitPadding}
      fitKey={fitKey}
      dark={b.isDark}
      interactive={interactive}
      onMarkerPress={e => onMarkerPress?.(e.nativeEvent.index)}
      onMapError={e => onError?.(e.nativeEvent.message)}
      style={style}
    />
  );
}

/** 原生地图失败过没有(同一进程里失败一次就都用静态图,不反复试)。 */
let nativeFailed = false;
export function useNativeMap(): [boolean, (message: string) => void] {
  const [ok, setOk] = useState(!nativeFailed);
  return [
    ok,
    () => {
      nativeFailed = true;
      setOk(false);
    },
  ];
}

const styles = StyleSheet.create({
  legend: {
    flexDirection: 'row',
    alignItems: 'center',
    flexWrap: 'wrap',
    alignSelf: 'flex-start',
    gap: 16,
    minHeight: 34,
    paddingVertical: 8,
    paddingHorizontal: 16,
    borderRadius: 24,
  },
  legendItem: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  legendIcon: { width: 14, height: 14 },
  legendDash: { width: 21, height: 7 },
  legendLine: { width: 14, height: 3, borderRadius: 2 },
  legendText: { fontSize: 10, lineHeight: 14 },
});
