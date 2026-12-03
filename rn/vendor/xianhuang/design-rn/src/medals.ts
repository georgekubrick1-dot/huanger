/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import { medalArtwork } from './generated/medals';
import { assertKnownProps } from './types';

export type MedalId = keyof typeof medalArtwork;
export type MedalScene = 'membership-medal-display' | 'profile-intro-card';
export type MedalState = 'lit' | 'unlit';

/** Scene determines artwork, dimensions and allowed state; callers never choose size. */
export type MedalSelection =
  | { badgeId: MedalId; scene: 'membership-medal-display'; state?: 'lit' | 'unlit' }
  | { badgeId: MedalId; scene: 'profile-intro-card'; state?: 'lit' };

/** Internal resolver. Only the complete Medal component is a public rendering entry. */
export function resolveMedal(selection: MedalSelection) {
  if (!selection || typeof selection !== 'object') throw new TypeError('Medal: badgeId and scene are required');
  assertKnownProps(selection, ['badgeId', 'scene', 'state'], 'Medal');
  if (selection.scene !== 'membership-medal-display' && selection.scene !== 'profile-intro-card') {
    throw new TypeError('Medal.scene: use membership-medal-display or profile-intro-card');
  }
  if (typeof selection.badgeId !== 'string' || !Object.prototype.hasOwnProperty.call(medalArtwork, selection.badgeId)) {
    throw new TypeError(`Medal.badgeId: unknown medal ${String(selection.badgeId)}`);
  }
  const state = selection.state === undefined ? 'lit' : selection.state;
  if (state !== 'lit' && state !== 'unlit') throw new TypeError(`Medal.state: unsupported value ${String(state)}`);
  if (selection.scene === 'profile-intro-card' && state !== 'lit') {
    throw new TypeError('Medal: profile-intro-card has only lit small artwork; unlit is not available');
  }
  const entry = medalArtwork[selection.badgeId];
  const size = selection.scene === 'membership-medal-display' ? 'large' : 'small';
  const artwork = size === 'large' ? entry.large[state] : entry.small.lit;
  return Object.freeze({
    badgeId: selection.badgeId,
    scene: selection.scene,
    state,
    size,
    name: entry.name,
    accessibilityLabel: `${entry.name}，${state === 'lit' ? '已点亮' : '未点亮'}`,
    source: artwork.source,
    assetId: artwork.assetId,
    displaySize: size === 'small' ? entry.smallDisplaySize : null,
  });
}
