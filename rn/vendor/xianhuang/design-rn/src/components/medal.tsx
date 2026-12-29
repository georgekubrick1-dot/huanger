/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React from 'react';
import { Image, StyleSheet, View } from 'react-native';
import { resolveMedal } from '../medals';
import type { MedalSelection } from '../medals';

export type MedalProps = MedalSelection;

/** Complete paired original artwork. Display-only; no click, arbitrary size or style props. */
export function Medal(props: MedalProps) {
  const medal = resolveMedal(props);
  return <View testID="xh-medal" style={medal.size === 'large' ? styles.large : medal.displaySize === 26 ? styles.overallLevel : styles.achievement} pointerEvents="none">
    <Image testID={`xh-medal-${medal.assetId}`} source={medal.source} style={styles.image} resizeMode="contain" accessible accessibilityRole="image" accessibilityLabel={medal.accessibilityLabel} />
  </View>;
}

const styles = StyleSheet.create({
  large: { width: '100%', aspectRatio: 1, flexShrink: 0 },
  achievement: { width: 24, height: 24, flexShrink: 0 },
  overallLevel: { width: 26, height: 26, flexShrink: 0 },
  image: { width: '100%', height: '100%' },
});
