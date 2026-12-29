/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { StyleSheet, View } from 'react-native';
import { assertKnownProps } from '../types';
import { backdropKey, routeDetailSurfaceMaterial as material } from '../route-detail-material';
import type { RouteDetailBackdropAdapter, RouteDetailRenderingMode } from '../route-detail-material';

export interface RouteDetailSurfaceProps {
  children: React.ReactNode;
  backdrop?: RouteDetailBackdropAdapter;
  onRenderingModeChange?: (mode: RouteDetailRenderingMode) => void;
}

/** Route-detail material only. Size/position come from the containing slot. */
export function RouteDetailSurface(props: RouteDetailSurfaceProps) {
  assertKnownProps(props, ['children', 'backdrop', 'onRenderingModeChange'], 'RouteDetailSurface');
  if (props.onRenderingModeChange !== undefined && typeof props.onRenderingModeChange !== 'function') throw new TypeError('RouteDetailSurface.onRenderingModeChange must be a function');
  const key = backdropKey(props.backdrop);
  return <View testID="xh-route-detail-surface" style={styles.shadow} pointerEvents="box-none">
    <RenderingBackdrop key={key} backdrop={props.backdrop} onRenderingModeChange={props.onRenderingModeChange} />
    <View testID="xh-route-detail-surface-content" style={styles.content} pointerEvents="box-none">{props.children}</View>
  </View>;
}

function RenderingBackdrop({ backdrop, onRenderingModeChange }: Omit<RouteDetailSurfaceProps, 'children'>) {
  const [available, setAvailable] = useState(false);
  const alive = useRef(true);
  const reported = useRef<boolean | undefined>(undefined);
  const warning = useRef(false);
  const mode: RouteDetailRenderingMode = backdrop && available ? 'native-blur' : 'translucent-fallback';
  useEffect(() => { alive.current = true; return () => { alive.current = false; }; }, []);
  const onAvailabilityChange = useCallback((next: boolean) => {
    if (!alive.current) return;
    if (typeof next !== 'boolean') throw new TypeError('Backdrop availability must be a boolean');
    reported.current = next;
    setAvailable(next);
  }, []);
  useEffect(() => {
    onRenderingModeChange?.(mode);
    // A mounted backend reports in its effect. Pending/missing capability remains explicit.
    if (mode === 'translucent-fallback' && reported.current !== true && !warning.current) {
      warning.current = true;
      console.warn('RouteDetailSurface: translucent-fallback; native backdrop blur is unavailable. White 58% is retained; this is not Figma GLASS rendering.');
    }
  }, [mode, onRenderingModeChange]);
  const Backdrop = backdrop?.Backdrop;
  return <View testID={`xh-route-detail-surface-${mode}`} style={styles.background} pointerEvents="none" accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
    {Backdrop ? <Backdrop onAvailabilityChange={onAvailabilityChange} /> : null}
    <View style={styles.tint} />
  </View>;
}

const styles = StyleSheet.create({
  shadow: { flex: 1, alignSelf: 'stretch', borderRadius: material.radius, boxShadow: [{ offsetX: material.shadowOffsetX, offsetY: material.shadowOffsetY, blurRadius: material.shadowBlurRadius, spreadDistance: material.shadowSpread, color: material.shadowColor }] },
  background: { ...StyleSheet.absoluteFill, borderRadius: material.radius, overflow: 'hidden' },
  tint: { ...StyleSheet.absoluteFill, backgroundColor: material.fill, borderRadius: material.radius, borderWidth: material.borderWidth, borderColor: material.borderColor },
  content: { flex: 1, opacity: 1 },
});
