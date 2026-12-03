/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import type { ComponentType } from 'react';
import { assertKnownProps, requiredText } from './types';

/** Dedicated material; it does not replace white cards or the public color tokens. */
export const routeDetailSurfaceMaterial = Object.freeze({
  fill: 'rgba(255,255,255,0.58)',
  radius: 24,
  borderWidth: 0.8,
  borderColor: '#FFFFFF',
  shadowColor: 'rgba(166,199,237,0.18)',
  shadowOffsetX: 0,
  shadowOffsetY: 6,
  shadowBlurRadius: 16,
  shadowSpread: 0,
} as const);

export type RouteDetailRenderingMode = 'native-blur' | 'translucent-fallback';
export interface RouteDetailBackdropProps {
  /** Report actual backend availability, never just the existence of an adapter. */
  onAvailabilityChange: (available: boolean) => void;
}
export interface RouteDetailBackdropAdapter {
  readonly id: string;
  readonly Backdrop: ComponentType<RouteDetailBackdropProps>;
}
export interface RouteDetailBackdropAdapterOptions {
  id: string;
  Backdrop: ComponentType<RouteDetailBackdropProps>;
}
const registered = new WeakSet<object>();
const adapterKeys = new WeakMap<object, number>();
let serial = 0;

/** Infrastructure adapter only. Business pages must use a library-maintained backend. */
export function createRouteDetailBackdropAdapter(options: RouteDetailBackdropAdapterOptions): RouteDetailBackdropAdapter {
  assertKnownProps(options, ['id', 'Backdrop'], 'createRouteDetailBackdropAdapter');
  requiredText(options.id, 'RouteDetailBackdropAdapter.id');
  if (typeof options.Backdrop !== 'function') throw new TypeError('RouteDetailBackdropAdapter.Backdrop must be a component function');
  const adapter = Object.freeze({ id: options.id, Backdrop: options.Backdrop });
  registered.add(adapter);
  adapterKeys.set(adapter, ++serial);
  return adapter;
}

/** Internal validation; not exported by the public package entry. */
export function backdropKey(adapter?: RouteDetailBackdropAdapter): number {
  if (adapter === undefined) return 0;
  if (!adapter || !registered.has(adapter)) throw new TypeError('RouteDetailSurface.backdrop must come from a registered backdrop factory');
  return adapterKeys.get(adapter)!;
}
