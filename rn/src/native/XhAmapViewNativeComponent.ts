/**
 * 高德原生地图组件(Fabric 组件 `XhAmapView`)的合同。安卓实现在
 * app/src/main/java/ai/xianhuang/agent/rn/map/XhAmapViewManager.kt,codegen 从本文件生成
 * `XhAmapViewManagerInterface` / `XhAmapViewManagerDelegate`。改这里的属性必须同步改 Kotlin 并重新构建 APK。
 *
 * 线、标记都用 JSON 字符串传(codegen 对嵌套数组支持差,一次 setState 也只需比较一个字符串);
 * 格式见 src/pages/route/amap.tsx 的 MapScene。页面不要直接用本文件,用 amap.tsx 的 `AmapRouteMap`。
 */
import type { CodegenTypes, HostComponent, ViewProps } from 'react-native';
import { codegenNativeComponent } from 'react-native';

type MarkerPressEvent = Readonly<{
  /** 站点序号(从 0 起,同 points 下标);交通图标不发 */
  index: CodegenTypes.Int32;
}>;

type RegionChangeEvent = Readonly<{
  zoom: CodegenTypes.Float;
}>;

type MapErrorEvent = Readonly<{
  message: string;
}>;

export interface NativeProps extends ViewProps {
  /** 场景 JSON:站点、分段线、交通图标、线型(颜色、宽度) */
  scene: string;
  /** 取景时上、右、下、左各留多少(dp),地图上压着底部面板时下边留得多 */
  fitPadding: ReadonlyArray<CodegenTypes.Float>;
  /** 每次变化都重新取景(面板收起后照小程序 includePoints 重新框住所有站点) */
  fitKey: CodegenTypes.Int32;
  /** 深色地图(高德夜间底图) */
  dark: boolean;
  /** 允许拖动、缩放;铺在面板后面只当背景时关掉 */
  interactive: boolean;
  onMarkerPress?: CodegenTypes.DirectEventHandler<MarkerPressEvent>;
  onRegionChange?: CodegenTypes.DirectEventHandler<RegionChangeEvent>;
  onMapError?: CodegenTypes.DirectEventHandler<MapErrorEvent>;
}

export default codegenNativeComponent<NativeProps>(
  'XhAmapView',
) as HostComponent<NativeProps>;
