/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, {useId, useMemo, useState} from 'react';
import {Image, StyleSheet, type StyleProp, type ViewStyle, type AccessibilityRole} from 'react-native';
import {Pressable, Text, View} from './skin';
import {SvgXml} from 'react-native-svg';
import {artwork, type AssetName} from './generated/assets';
import {extraArtwork} from './generated/extra-assets';
import {tokens, type TextVariant} from './tokens';
import {getSystemFontFamily} from './fonts';
import {actionable, type ControlState, requiredText} from './types';
import {scopeSvgIds} from './svg';

/** Library-internal artwork renderer; not a public style extension point. */
export function Asset({name,width,height,fit='contain'}:{name:string;width:number|'100%';height:number|'100%';fit?:'contain'|'stretch'}) {
  const item=artwork[name as AssetName] ?? extraArtwork[name as keyof typeof extraArtwork];
  const instanceId=useId().replace(/[^a-zA-Z0-9_-]/g,'');
  const xml=useMemo(()=>item?.kind==='svg'?scopeSvgIds(item.xml,'xh-'+instanceId):'',[item,instanceId]);
  if(!item) throw new TypeError(`Unknown design asset: ${name}`);
  if(item.kind==='svg') return <SvgXml xml={xml} width={width} height={height} preserveAspectRatio={fit==='stretch'?'none':'xMidYMid meet'} accessible={false} />;
  return <Image source={item.source} style={{width,height}} resizeMode={fit==='stretch'?'stretch':'contain'} accessible={false}/>;
}
export function Label({variant='body12',color=tokens.color.ink,children,numberOfLines,align}:{variant?:TextVariant;color?:string;children:React.ReactNode;numberOfLines?:number;align?:'left'|'center'|'right'}) {
  return <Text numberOfLines={numberOfLines} style={[tokens.typography[variant],{color,textAlign:align,fontFamily:getSystemFontFamily(),includeFontPadding:false,flexShrink:1}]}>{children}</Text>;
}
export function Photo({uri,width,height,rounded=0,fallbackAsset}:{uri?:string;width:number|'100%';height:number;rounded?:number;fallbackAsset?:string}) {
  const [failed,setFailed]=useState<string|undefined>();
  const ok=!!uri && failed!==uri;
  return <View style={{width,height,borderRadius:rounded,overflow:'hidden',backgroundColor:tokens.color.border,alignItems:'center',justifyContent:'center',flexShrink:0}}>
    {ok ? <Image source={{uri}} style={StyleSheet.absoluteFill} resizeMode="cover" onError={()=>setFailed(uri)} accessible={false}/> : fallbackAsset ? <Asset name={fallbackAsset} width="100%" height="100%"/> : <Label variant="body11" color={tokens.color.muted}>暂无图片</Label>}
  </View>;
}
/** Internal primitive. Public components whitelist props and cannot forward caller styles. */
export function Touch({state='default',label,onPress,children,style,selected,role='button'}:{state?:ControlState;label:string;onPress?:()=>void;children:React.ReactNode;style?:StyleProp<ViewStyle>;selected?:boolean;role?:AccessibilityRole}) {
  requiredText(label,'accessible label');
  const enabled=actionable(state)&&!!onPress;
  return <Pressable accessibilityRole={role} accessibilityLabel={label} accessibilityState={{disabled:!enabled,busy:state==='loading',selected}} disabled={!enabled} onPress={event=>{event.stopPropagation();if(enabled)onPress?.();}} style={({pressed})=>[{minHeight:tokens.layout.touchMin,minWidth:tokens.layout.touchMin,alignItems:'center',justifyContent:'center'},style,{opacity:state==='disabled'?tokens.opacity.disabled:pressed||state==='pressed'?tokens.opacity.pressed:1}]}>{children}</Pressable>;
}
