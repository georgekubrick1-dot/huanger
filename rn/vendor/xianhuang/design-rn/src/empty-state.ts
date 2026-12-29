/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import {emptyPresets, type EmptyPreset} from './generated/empty-presets';
import {assertKnownProps,assertEnum} from './types';
export {emptyPresets};
export type {EmptyPreset};
export interface EmptyFacts {
  request:'idle'|'loading'|'success'|'error';
  entity:'scenic'|'shop'|'dish'|'route'|'photographer'|'buddy'|'review'|'favorites'|'history'|'messages'|'achievement'|'generic';
  itemCount:number;hasMore:boolean;query?:string;filtered?:boolean;
  access?:'public'|'granted'|'login-required'|'denied';
  permission?:'na'|'not-requested'|'granted'|'denied'|'system-off';permissionKind?:'na'|'location'|'camera';
  network?:'unknown'|'online'|'offline';errorKind?:'none'|'network'|'unknown'|'not-found'|'gone';regionReady?:boolean;
}
/** Evaluates real request facts. Never requests permissions or mutates business state. */
export function resolveEmptyState(preset:EmptyPreset,facts:EmptyFacts){
  const p=emptyPresets.find(x=>x.id===preset);if(!p)throw new TypeError('Unknown empty state preset');
  assertKnownProps(facts,['request','entity','itemCount','hasMore','query','filtered','access','permission','permissionKind','network','errorKind','regionReady'],'EmptyFacts');
  if(!Number.isSafeInteger(facts.itemCount)||facts.itemCount<0||typeof facts.hasMore!=='boolean')throw new TypeError('Invalid result count/pagination facts');
  const f={query:'',filtered:false,access:'public',permission:'na',permissionKind:'na',network:'unknown',errorKind:'none',regionReady:false,...facts};
  assertEnum(f.request,['idle','loading','success','error'],'request');
  assertEnum(f.entity,['scenic','shop','dish','route','photographer','buddy','review','favorites','history','messages','achievement','generic'],'entity');
  assertEnum(f.access,['public','granted','login-required','denied'],'access');
  assertEnum(f.permission,['na','not-requested','granted','denied','system-off'],'permission');
  assertEnum(f.permissionKind,['na','location','camera'],'permissionKind');
  assertEnum(f.network,['unknown','online','offline'],'network');
  assertEnum(f.errorKind,['none','network','unknown','not-found','gone'],'errorKind');
  if(typeof f.query!=='string'||typeof f.filtered!=='boolean'||typeof f.regionReady!=='boolean')throw new TypeError('Invalid query or region facts');
  if(['login-required','denied'].includes(f.access))throw new Error('Access feedback has priority');
  const permissionBlocked=['denied','system-off'].includes(f.permission);
  if(p.kind==='permission'){
    if(!permissionBlocked||f.permissionKind!==(preset==='LocationOff'?'location':'camera'))throw new Error('Permission feedback requires an actual blocked permission');
  }else if(permissionBlocked)throw new Error('Permission feedback has priority for this module');
  else if(preset==='NetworkError'){
    if(f.request!=='error'||!(f.errorKind==='network'||(f.network==='offline'&&f.errorKind==='unknown'))||f.itemCount>0)throw new Error('Preserve existing results; network error is not empty content');
  }else if(preset==='PageLost'){
    if(f.request!=='error'||!['not-found','gone'].includes(f.errorKind))throw new Error('PageLost requires a confirmed unavailable page');
  }else if(preset==='ScenicAllDone'){
    if(f.request!=='success'||f.entity!=='scenic'||f.itemCount<1||f.hasMore)throw new Error('End footer requires a successful complete scenic list');
  }else{
    if(f.request!=='success'||f.itemCount!==0||f.hasMore||f.errorKind!=='none')throw new Error('Only successful zero results are empty');
    const entity:Partial<Record<EmptyPreset,EmptyFacts['entity']>>={ReviewEmpty:'review',ShopEmpty:'shop',FoodEmpty:'dish',RouteEmpty:'route',PhotoGuideEmpty:'photographer',BuddyEmpty:'buddy',FavoritesEmpty:'favorites',HistoryEmpty:'history',MessagesEmpty:'messages',AchievementEmpty:'achievement'};
    if(entity[preset]&&f.entity!==entity[preset])throw new Error('Preset does not match entity');
    if(['favorites','messages','achievement'].includes(f.entity)&&f.access!=='granted')throw new Error('Personal content requires confirmed identity');
    if(preset==='SearchEmpty'&&!f.query.trim()&&!f.filtered)throw new Error('Initial search is not an empty result');
    if(preset==='ShopEmpty'&&!f.regionReady)throw new Error('Nearby empty requires a valid region');
    if(preset==='FoodEmpty'&&!f.query.trim())throw new Error('Food empty requires submitted query');
    if(['FavoritesEmpty','ReviewEmpty','HistoryEmpty','MessagesEmpty','AchievementEmpty'].includes(preset)&&(f.query.trim()||f.filtered))throw new Error('Use SearchEmpty for filtered zero results');
  }
  return p;
}
