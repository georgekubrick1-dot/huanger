/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React from 'react';
import {StyleSheet} from 'react-native';
import {View} from '../skin';
import {Asset,Label} from '../primitives';
import {tokens} from '../tokens';
import {assertKnownProps} from '../types';
import {resolveEmptyState,type EmptyPreset,type EmptyFacts} from '../empty-state';

export interface EmptyStateProps {preset:EmptyPreset;facts:EmptyFacts}
/** One empty-state family, 16 guarded scenarios. Recovery buttons are composed outside. */
export function EmptyState(props:EmptyStateProps){
  assertKnownProps(props,['preset','facts'],'EmptyState');const p=resolveEmptyState(props.preset,props.facts);
  return <View style={s.root} accessible accessibilityLabel={`${p.copy.title}，${p.copy.description}`} accessibilityLiveRegion="polite">
    <Asset name={p.code.assetId} width={240} height={144}/>
    <View style={s.copy}><Label align="center" variant="heading14" color={tokens.color.muted}>{p.copy.title}</Label><Label align="center" color={tokens.color.placeholder}>{p.copy.description}</Label></View>
  </View>;
}
const s=StyleSheet.create({root:{width:'100%',minHeight:236,alignItems:'center',gap:8,paddingTop:8,paddingBottom:16,paddingHorizontal:12},copy:{width:'100%',alignItems:'center',gap:4}});
