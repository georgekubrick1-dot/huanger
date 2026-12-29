/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, {useId} from 'react';
import {ActivityIndicator, StyleSheet} from 'react-native';
import {View} from '../skin';
import Svg, {Defs, LinearGradient, Rect, Stop} from 'react-native-svg';
import {Asset, Label, Photo, Touch} from '../primitives';
import {tokens} from '../tokens';
import {actionable, assertEnum, assertKnownProps, assertState, requiredText, type ControlState} from '../types';
import {DetailAction, FavoriteButton} from './actions';
import {Tag} from './inputs';

export type CardEntity = 'shop' | 'dish' | 'scenic' | 'route';
export type CardPressState = 'default' | 'pressed';
export type CardStaticState = CardPressState | 'disabled';
export interface CardOpenEvent {id: string; entity: CardEntity}
export interface CardFavoriteEvent extends CardOpenEvent {saved: boolean}
export interface CardIdEvent {id: string}
export interface ResultItem {
  id: string; title: string; imageUrl?: string; summary?: string; recommendation?: string;
  value?: string; valueLabel?: string; badge?: string; state?: ControlState;
}
export interface RouteItem extends ResultItem {
  city?: string; category?: string; date?: string; time?: string; distance?: string; duration?: string;
  host?: string; hostAvatarUrl?: string; hostCity?: string; statusLabel?: string;
  participantCount?: number; capacity?: number; participantAvatars?: readonly string[];
  saved?: boolean; favoriteState?: ControlState;
}
export interface ScenicTag {label: string; verified?: boolean}
export interface ScenicItem extends ResultItem {
  location?: string; description?: string; tags?: readonly ScenicTag[];
  detail?: 'description' | 'photographers'; photographerCount?: number;
  photographerAvatars?: readonly string[]; hours?: string; ticketText?: string;
  saved?: boolean; favoriteState?: ControlState; favoriteVisible?: boolean;
}

const basicFields = ['id','title','imageUrl','summary','recommendation','value','valueLabel','badge','state'];
const routeFields = [...basicFields,'city','category','date','time','distance','duration','host','hostAvatarUrl','hostCity','statusLabel','participantCount','capacity','participantAvatars','saved','favoriteState'];
const scenicFields = [...basicFields,'location','description','tags','detail','photographerCount','photographerAvatars','hours','ticketText','saved','favoriteState','favoriteVisible'];
const material = Object.freeze({addTile:'#FBEFE4'});
const badgeNames = ['achievement','exploration','photo'] as const;
export type OrganizerBadge = typeof badgeNames[number];

function optionalText(value: unknown, name: string) {if (value !== undefined && typeof value !== 'string') throw new TypeError(`${name} must be a string`);}
function optionalBool(value: unknown, name: string) {if (value !== undefined && typeof value !== 'boolean') throw new TypeError(`${name} must be boolean`);}
function callback(value: unknown, name: string) {if (value !== undefined && typeof value !== 'function') throw new TypeError(`${name} must be a function`);}
function stableId(value: unknown, name: string) {requiredText(value,name);if(value.trim()==='_')throw new TypeError(`${name} must be a real business identifier`);}
function count(value: unknown, name: string) {if (value !== undefined && (!Number.isSafeInteger(value) || Number(value)<0)) throw new TypeError(`${name} must be a non-negative safe integer`);}
function media(value: unknown, name: string) {
  optionalText(value,name);
  if (value && (!/^https:\/\/[^\s]+$/i.test(String(value)) || /figma\.com\/api\/mcp/i.test(String(value)))) throw new TypeError(`${name} must be a permanent HTTPS URL or empty`);
}
function strings(value: readonly string[] | undefined, max: number, name: string, images = false) {
  if (value === undefined) return [];
  if (!Array.isArray(value) || value.length > max) throw new TypeError(`${name} accepts at most ${max} entries`);
  value.forEach((entry,index)=>images ? media(entry,`${name}[${index}]`) : requiredText(entry,`${name}[${index}]`));
  return value;
}
function validateItem(item: ResultItem, fields: readonly string[], name: string) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) throw new TypeError(`${name}.item must be an object or null`);
  assertKnownProps(item,fields,`${name}.item`); stableId(item.id,`${name}.id`); requiredText(item.title,`${name}.title`);
  media(item.imageUrl,`${name}.imageUrl`); assertState(item.state ?? 'default');
  ['summary','recommendation','value','valueLabel','badge'].forEach(key=>optionalText(item[key as keyof ResultItem],`${name}.${key}`));
}
function favoriteState(state: ControlState = 'default', own: ControlState = 'default'): ControlState {
  assertState(own); return actionable(state) ? own : state;
}
function AvatarSlot({uri,size}:{uri?:string;size:number}) {return <Photo uri={uri} width={size} height={size} rounded={tokens.radius.full} fallbackAsset="avatar-fallback"/>;}
function Arrow() {return <DetailAction context="embedded" tone="light"/>;}
function Shade({height,opacity=.88}:{height:number;opacity?:number}) {
  const id = `card-shade-${useId().replace(/:/g,'')}`;
  return <View pointerEvents="none" style={{position:'absolute',left:0,right:0,bottom:0,height}}><Svg width="100%" height={height}>
    <Defs><LinearGradient id={id} x1="0" y1="0" x2="0" y2="1"><Stop offset="0" stopColor={tokens.color.ink} stopOpacity={0}/><Stop offset=".45" stopColor={tokens.color.ink} stopOpacity={.16}/><Stop offset="1" stopColor={tokens.color.ink} stopOpacity={opacity}/></LinearGradient></Defs>
    <Rect width="100%" height={height} fill={`url(#${id})`}/>
  </Svg></View>;
}
function CardTags({tags}:{tags:readonly ScenicTag[]}) {return <View style={styles.tags}>{tags.map((tag,index)=><View key={`${index}-${tag.label}`} style={styles.tagSlot}><Tag label={tag.label} showIcon={tag.verified}/></View>)}</View>;}
function WorkStrip({works,keepThree=false}:{works:readonly string[];keepThree?:boolean}) {
  const slots=keepThree ? Array.from({length:3},(_,index)=>works[index]) : works;
  return slots.length ? <View style={styles.works}>{slots.map((uri,index)=><View key={index} style={styles.flex}><Photo uri={uri} width="100%" height={58} rounded={tokens.radius[8]}/></View>)}</View> : null;
}

export type ResultCardProps = {
  item: ResultItem | null; onOpen?: (event: CardOpenEvent) => void;
} & (
  {scene?:'catalog';entity?:'shop';totalMatches?:never;queryId?:never} |
  {scene:'conversation';entity:'shop'|'dish'|'scenic';totalMatches:number;queryId:string} |
  {scene:'context';entity:'shop'|'scenic';totalMatches?:never;queryId?:never}
);
/** Scene and real query total select the layout; all scenes use the light surface (2.0). No public layout/theme override exists. */
export function ResultCard(props: ResultCardProps) {
  assertKnownProps(props,['item','scene','entity','totalMatches','queryId','onOpen'],'ResultCard');
  const {item,scene='catalog',entity='shop',onOpen}=props;
  assertEnum(scene,['catalog','conversation','context'],'ResultCard.scene'); assertEnum(entity,['shop','dish','scenic'],'ResultCard.entity'); callback(onOpen,'ResultCard.onOpen');
  if (scene==='catalog' && entity!=='shop') throw new TypeError('Only shop catalog uses ResultCard; scenic discovery uses ScenicCard');
  if (scene==='context' && entity==='dish') throw new TypeError('Dish results require a conversation');
  if (scene==='conversation') {requiredText(props.queryId,'ResultCard.queryId');count(props.totalMatches,'ResultCard.totalMatches');if (props.totalMatches===undefined || (item!==null&&props.totalMatches<1)) throw new TypeError('A rendered conversation result needs a known positive totalMatches');}
  else if (props.totalMatches!==undefined || props.queryId!==undefined) throw new TypeError('Query counts are only accepted for conversation results');
  if (item===null) return null;
  validateItem(item,basicFields,'ResultCard');
  const hero=scene==='conversation' && props.totalMatches===1;
  const ink=tokens.color.ink; const muted=tokens.color.muted;
  return <Touch state={item.state} label={`打开${item.title}详情`} onPress={onOpen?()=>onOpen({id:item.id,entity}):undefined} style={[styles.result,{backgroundColor:tokens.color.white,borderColor:tokens.color.border},hero?styles.resultHero:styles.resultList]}>
    {hero ? <View style={styles.heroMedia}><Photo uri={item.imageUrl} width="100%" height={112}/>{!!item.badge&&<View style={styles.heroBadge}><Label variant="body11" color={tokens.color.white}>{item.badge}</Label></View>}</View> : <Photo uri={item.imageUrl} width={86} height={86} rounded={tokens.radius[8]}/>}
    <View style={[styles.flex,hero?styles.heroBody:styles.listBody]}>
      <Label variant={hero?'heading16':'heading13'} color={ink} numberOfLines={hero?2:1}>{item.title}</Label>
      {!!item.summary&&<Label variant={hero?'body12':'body11'} color={muted} numberOfLines={2}>{item.summary}</Label>}
      {!!item.recommendation&&<Label variant={hero?'body12':'body11'} color={muted} numberOfLines={2}>{item.recommendation}</Label>}
      <View style={styles.row}><View style={[styles.flex,styles.gap4]}>{hero&&!!item.valueLabel&&<Label variant="body11" color={muted}>{item.valueLabel}</Label>}{!!item.value&&<Label variant={hero?'heading13':'heading12'} color={tokens.color.brand}>{item.value}</Label>}</View><Arrow/></View>
    </View>
  </Touch>;
}

export interface RouteCardProps {item:RouteItem|null;onOpen?:(event:CardOpenEvent)=>void;onFavoriteChange?:(event:CardFavoriteEvent)=>void}
/** Always the complete route card, regardless of query count or host scene. */
export function RouteCard(props:RouteCardProps) {
  assertKnownProps(props,['item','onOpen','onFavoriteChange'],'RouteCard'); callback(props.onOpen,'RouteCard.onOpen');callback(props.onFavoriteChange,'RouteCard.onFavoriteChange');
  const {item,onOpen,onFavoriteChange}=props;if(item===null)return null;validateItem(item,routeFields,'RouteCard');
  ['city','category','date','time','distance','duration','host','hostCity','statusLabel'].forEach(key=>optionalText(item[key as keyof RouteItem],`RouteCard.${key}`));
  const avatars=strings(item.participantAvatars,3,'RouteCard.participantAvatars',true);media(item.hostAvatarUrl,'RouteCard.hostAvatarUrl');
  count(item.participantCount,'RouteCard.participantCount');count(item.capacity,'RouteCard.capacity');optionalBool(item.saved,'RouteCard.saved');
  const ownState=favoriteState(item.state,item.favoriteState);
  const participants=item.participantCount!==undefined && item.capacity!==undefined ? `${item.participantCount}/${item.capacity}` : '人数待定';
  return <View style={[styles.route,styles.shadow]}>
    <Touch state={item.state} label={`打开${item.title}路线详情`} onPress={onOpen?()=>onOpen({id:item.id,entity:'route'}):undefined} style={styles.routeTouch}>
      <View style={styles.routeCover}><Photo uri={item.imageUrl} width="100%" height={163}/></View>
      <View style={styles.routeShade}><Shade height={82.5}/></View>
      <View style={styles.routeCaption}><View style={[styles.row,styles.routeCity]}><Asset name="route-city" width={13.5} height={19}/><Label variant="emphasis10" color={tokens.color.white} numberOfLines={1}>{item.city || '城市待确认'}</Label></View><Label variant="body10" color={tokens.color.white} numberOfLines={1}>{item.category || '分类待确认'}</Label><Label variant="heading12" color={tokens.color.white} numberOfLines={1}>{item.title}</Label></View>
      <View style={styles.routePaper}><View style={styles.routePaperArt}><Asset name="route-paper" width={292} height={195} fit="stretch"/></View></View>
      <View style={styles.routeInfo}>
        <View style={styles.routeStatus}><Asset name="route-participants" width={10} height={11}/><Label variant="body10" numberOfLines={1}>{item.statusLabel || '状态待确认'}</Label></View>
        <View style={styles.routeMembers}><View style={styles.memberAvatars}>{avatars.map((uri,index)=><AvatarSlot key={index} uri={uri} size={15}/>)}<View style={styles.unknown}><Asset name="route-unknown" width={15} height={15}/><View style={[StyleSheet.absoluteFill,styles.center]}><Label variant="emphasis10" color={tokens.color.muted}>?</Label></View></View><Asset name="route-add" width={15} height={15}/></View><View style={styles.flex}><Label variant="emphasis10" numberOfLines={1}>{participants}</Label></View></View>
        <View style={styles.routeDetails}><View style={styles.routeColumn}><View style={styles.row4}><Asset name="route-clock" width={8} height={8}/><Label variant="emphasis10" numberOfLines={1}>出发时间</Label></View><Label variant="body12" numberOfLines={1}>{item.date || '日期待定'}</Label><Label variant="body12" numberOfLines={1}>{item.time || '时间待定'}</Label></View><View style={styles.routeDivider}/><View style={styles.routeColumn}><View style={styles.row4}><Asset name="route-location" width={6.222} height={8}/><Label variant="emphasis10" numberOfLines={1}>路线</Label></View><Label variant="body12" numberOfLines={1}>{item.distance || '待确认'}</Label><Label variant="body12" numberOfLines={1}>{item.duration || '待确认'}</Label></View></View>
        <View style={styles.routeHost}><AvatarSlot uri={item.hostAvatarUrl} size={30}/><View style={styles.flex}><Label variant="emphasis10" numberOfLines={1}>{item.host || '待确认'}</Label><View style={styles.row4}><Asset name="route-host-location" width={7} height={9}/><Label variant="body10" color={tokens.color.placeholder} numberOfLines={1}>{item.hostCity || '待确认'}</Label></View></View><View style={styles.routePrice}><Label variant="heading14" color={tokens.color.brand} numberOfLines={1}>{item.value || '待确认'}</Label></View></View>
      </View>
    </Touch>
    <View style={styles.routeFavorite}><FavoriteButton accessibilityLabel={`${item.saved?'取消收藏':'收藏'}${item.title}`} saved={item.saved??false} state={ownState} appearance="surface" onChange={onFavoriteChange?saved=>onFavoriteChange({id:item.id,entity:'route',saved}):undefined}/></View>
  </View>;
}

export interface ScenicCardProps {item:ScenicItem|null;onOpen?:(event:CardOpenEvent)=>void;onFavoriteChange?:(event:CardFavoriteEvent)=>void}
export function ScenicCard(props:ScenicCardProps) {
  assertKnownProps(props,['item','onOpen','onFavoriteChange'],'ScenicCard');callback(props.onOpen,'ScenicCard.onOpen');callback(props.onFavoriteChange,'ScenicCard.onFavoriteChange');
  const {item,onOpen,onFavoriteChange}=props;if(item===null)return null;validateItem(item,scenicFields,'ScenicCard');
  ['location','description','hours','ticketText'].forEach(key=>optionalText(item[key as keyof ScenicItem],`ScenicCard.${key}`));
  assertEnum(item.detail??'description',['description','photographers'],'ScenicCard.detail');count(item.photographerCount,'ScenicCard.photographerCount');optionalBool(item.saved,'ScenicCard.saved');optionalBool(item.favoriteVisible,'ScenicCard.favoriteVisible');
  const avatars=strings(item.photographerAvatars,2,'ScenicCard.photographerAvatars',true);const tags=item.tags??[];
  if(!Array.isArray(tags)||tags.length>3)throw new TypeError('ScenicCard.tags accepts at most 3 entries');
  tags.forEach(tag=>{assertKnownProps(tag,['label','verified'],'ScenicTag');requiredText(tag.label,'ScenicTag.label');optionalBool(tag.verified,'ScenicTag.verified');});
  const ownState=favoriteState(item.state,item.favoriteState);
  return <View style={[styles.scenic,styles.shadow]}>
    <Touch state={item.state} label={`打开${item.title}景区详情`} onPress={onOpen?()=>onOpen({id:item.id,entity:'scenic'}):undefined} style={styles.scenicTouch}>
      <Photo uri={item.imageUrl} width={118} height={112} rounded={tokens.radius[8]}/>
      <View style={[styles.flex,styles.gap4,styles.scenicBody]}><View style={styles.row}><View style={styles.flex}><Label variant="heading14" numberOfLines={1}>{item.title}</Label></View><Arrow/></View>
        <View style={styles.row4}><Asset name="scenic-location" width={10} height={12}/><View style={styles.flex}><Label variant="body11" color={tokens.color.placeholder} numberOfLines={1}>{item.location || '位置待确认'}</Label></View></View>
        {!!tags.length&&<CardTags tags={tags}/>}
        {item.detail==='photographers'?<View style={styles.scenicPeople}>{!!avatars.length&&<View style={styles.scenicAvatars}>{avatars.map((uri,index)=><View key={index} style={index>0?styles.scenicOverlap:undefined}><AvatarSlot uri={uri} size={28}/></View>)}</View>}<View style={styles.peopleCopy}><Label variant="body11" color={tokens.color.muted}>可约摄影师</Label><Label variant="heading12">{item.photographerCount===undefined?'人数待确认':`${item.photographerCount}位`}</Label></View></View>:!!item.description&&<Label variant="body11" color={tokens.color.muted} numberOfLines={2}>{item.description}</Label>}
        {!!item.hours&&<Label variant="body11" color={tokens.color.muted}>{item.hours}</Label>}{!!item.ticketText&&<Label variant="body11" color={tokens.color.muted}>{item.ticketText}</Label>}
      </View>
    </Touch>
    {item.favoriteVisible!==false&&<View style={styles.scenicFavorite}><FavoriteButton accessibilityLabel={`${item.saved?'取消收藏':'收藏'}${item.title}`} saved={item.saved??false} state={ownState} appearance="photo" onChange={onFavoriteChange?saved=>onFavoriteChange({id:item.id,entity:'scenic',saved}):undefined}/></View>}
  </View>;
}

export interface ShopCardProps {
  id:string;title:string;address?:string;price?:string;recommenders?:string;visitors?:string;
  recommenderAvatars?:readonly string[];imageUrl?:string;media?:'image'|'video';videoUrl?:string;duration?:string;
  tags?:readonly string[];saved?:boolean;favoriteState?:ControlState;state?:CardPressState;
  onOpen?:(event:CardOpenEvent)=>void;onFavoriteChange?:(event:CardFavoriteEvent)=>void;onPlay?:(event:{id:string;videoUrl:string})=>void;
}
export function ShopCard(props:ShopCardProps) {
  assertKnownProps(props,['id','title','address','price','recommenders','visitors','recommenderAvatars','imageUrl','media','videoUrl','duration','tags','saved','favoriteState','state','onOpen','onFavoriteChange','onPlay'],'ShopCard');
  const {id,title,state='default',saved=false,media:kind='image',onOpen,onFavoriteChange,onPlay}=props;
  stableId(id,'ShopCard.id');requiredText(title,'ShopCard.title');assertEnum(state,['default','pressed'],'ShopCard.state');assertEnum(kind,['image','video'],'ShopCard.media');optionalBool(saved,'ShopCard.saved');
  ['address','price','recommenders','visitors','duration'].forEach(key=>optionalText(props[key as keyof ShopCardProps],`ShopCard.${key}`));media(props.imageUrl,'ShopCard.imageUrl');media(props.videoUrl,'ShopCard.videoUrl');
  callback(onOpen,'ShopCard.onOpen');callback(onFavoriteChange,'ShopCard.onFavoriteChange');callback(onPlay,'ShopCard.onPlay');
  const tags=strings(props.tags,3,'ShopCard.tags');const avatars=strings(props.recommenderAvatars,3,'ShopCard.recommenderAvatars',true);const ownState=favoriteState(state,props.favoriteState);
  return <View style={styles.shop}><Touch state={state} label={`打开${title}店铺详情`} onPress={onOpen?()=>onOpen({id,entity:'shop'}):undefined} style={styles.fillTouch}>
    <View style={styles.shopMedia}><Photo uri={props.imageUrl} width="100%" height={78}/>{kind==='video'&&!!props.duration&&<View style={styles.videoDuration}><Asset name="shop-play" width={6} height={7}/><Label variant="body10" color={tokens.color.white}>{props.duration}</Label></View>}</View>
    <View style={styles.shopBody}><Label variant="heading13" numberOfLines={1}>{title}</Label>{!!tags.length&&<CardTags tags={tags.map(label=>({label}))}/>}
      <View style={styles.row4}><Asset name="shop-location" width={7} height={10}/><View style={styles.flex}><Label variant="body10" color={tokens.color.placeholder} numberOfLines={1}>{props.address || '地址待确认'}</Label></View></View>
      <Label variant="heading12" color={tokens.color.brand}>{props.price || '价格待确认'}</Label>
      <View style={styles.row4}>{!!avatars.length&&<View style={styles.row}>{avatars.map((uri,index)=><View key={index} style={index?{marginLeft:index===1?-4.5:-4}:undefined}><AvatarSlot uri={uri} size={14}/></View>)}</View>}{!!props.recommenders&&<View style={styles.flex}><Label variant="body10" numberOfLines={1}>{props.recommenders}</Label></View>}{!!props.visitors&&<View style={styles.flex}><Label variant="body10" numberOfLines={1}>{props.visitors}</Label></View>}</View>
    </View>
  </Touch><View style={styles.shopFavorite}><FavoriteButton accessibilityLabel={`${saved?'取消收藏':'收藏'}${title}`} saved={saved} appearance="photo" state={ownState} onChange={onFavoriteChange?saved=>onFavoriteChange({id,entity:'shop',saved}):undefined}/></View>
    {kind==='video'&&<View style={styles.shopPlay}><Touch state={props.videoUrl?'default':'disabled'} label={`播放${title}视频`} onPress={props.videoUrl&&onPlay?()=>onPlay({id,videoUrl:props.videoUrl!}):undefined}><Asset name="shop-play" width={26} height={26}/></Touch></View>}
  </View>;
}

export interface PhotographerCardProps {
  cardId:string;name:string;styleDescription?:string;price?:string;service?:string;avatarUrl?:string;
  works?:readonly string[];state?:CardPressState;bookingState?:ControlState;onOpen?:(event:CardIdEvent)=>void;onBook?:(event:CardIdEvent)=>void;
}
export function PhotographerCard(props:PhotographerCardProps) {
  assertKnownProps(props,['cardId','name','styleDescription','price','service','avatarUrl','works','state','bookingState','onOpen','onBook'],'PhotographerCard');
  const {cardId,name,state='default',bookingState='default',onOpen,onBook}=props;stableId(cardId,'PhotographerCard.cardId');requiredText(name,'PhotographerCard.name');assertEnum(state,['default','pressed'],'PhotographerCard.state');assertState(bookingState);media(props.avatarUrl,'PhotographerCard.avatarUrl');
  ['styleDescription','price','service'].forEach(key=>optionalText(props[key as keyof PhotographerCardProps],`PhotographerCard.${key}`));callback(onOpen,'PhotographerCard.onOpen');callback(onBook,'PhotographerCard.onBook');const works=strings(props.works,3,'PhotographerCard.works',true);
  return <View style={styles.lightCard}><Touch state={state} label={`查看摄影师${name}`} onPress={onOpen?()=>onOpen({id:cardId}):undefined} style={styles.personTouch}>
    <View style={[styles.row,styles.gap8]}><AvatarSlot uri={props.avatarUrl} size={44}/><View style={[styles.flex,styles.gap4,styles.bookingCopy]}><Label variant="heading13" color={tokens.color.ink} numberOfLines={1}>{name}</Label>{!!props.styleDescription&&<Label variant="body11" color={tokens.color.muted} numberOfLines={2}>{props.styleDescription}</Label>}</View></View>
    <WorkStrip works={works} keepThree/>
    <View style={[styles.row,styles.gap8]}><Label variant="heading12" color={tokens.color.brand}>{props.price || '价格待确认'}</Label><View style={styles.service}><Label variant="body11" color={tokens.color.muted} numberOfLines={2}>{props.service}</Label></View></View>
  </Touch><View style={styles.booking}><Touch state={bookingState} label={`预约${name}拍摄`} onPress={onBook?()=>onBook({id:cardId}):undefined} style={styles.bookingTouch}>{bookingState==='loading'?<ActivityIndicator size="small" color={tokens.color.brand}/>:<Label variant="heading12" color={tokens.color.brand}>约TA拍摄</Label>}</Touch></View></View>;
}

export interface BuddyProfileCardProps {cardId:string;nickname:string;bio?:string;avatarUrl?:string;tags?:readonly string[];works?:readonly string[];showWorks?:boolean;state?:CardPressState;onOpen?:(event:CardIdEvent)=>void}
export function BuddyProfileCard(props:BuddyProfileCardProps) {
  assertKnownProps(props,['cardId','nickname','bio','avatarUrl','tags','works','showWorks','state','onOpen'],'BuddyProfileCard');
  const {cardId,nickname,state='default',showWorks=true,onOpen}=props;stableId(cardId,'BuddyProfileCard.cardId');requiredText(nickname,'BuddyProfileCard.nickname');assertEnum(state,['default','pressed'],'BuddyProfileCard.state');optionalBool(showWorks,'BuddyProfileCard.showWorks');optionalText(props.bio,'BuddyProfileCard.bio');media(props.avatarUrl,'BuddyProfileCard.avatarUrl');callback(onOpen,'BuddyProfileCard.onOpen');
  const tags=strings(props.tags,3,'BuddyProfileCard.tags');const works=strings(props.works,3,'BuddyProfileCard.works',true);
  return <Touch state={state} label={`打开${nickname}的主页`} onPress={onOpen?()=>onOpen({id:cardId}):undefined} style={[styles.lightCard,styles.personTouch]}><View style={[styles.row,styles.gap12]}><AvatarSlot uri={props.avatarUrl} size={44}/><View style={[styles.flex,styles.gap4]}><Label variant="heading16" color={tokens.color.ink} numberOfLines={1}>{nickname}</Label>{!!tags.length&&<CardTags tags={tags.map(label=>({label}))}/>}</View><Arrow/></View>{!!props.bio&&<Label variant="body12" color={tokens.color.muted} numberOfLines={2}>{props.bio}</Label>}{showWorks&&<WorkStrip works={works}/>}</Touch>;
}

export interface CreateRouteCardProps {conditions:string;state?:'default'|'loading'|'disabled';onCreate?:(event:{conditions:string})=>void}
export function CreateRouteCard(props:CreateRouteCardProps) {
  assertKnownProps(props,['conditions','state','onCreate'],'CreateRouteCard');const {conditions,state='default',onCreate}=props;requiredText(conditions,'CreateRouteCard.conditions');assertEnum(state,['default','loading','disabled'],'CreateRouteCard.state');callback(onCreate,'CreateRouteCard.onCreate');
  return <View style={[styles.create,state==='disabled'&&styles.disabled]}><View style={[styles.row,styles.gap8]}><View style={styles.createArtClip}><View style={styles.createArtInner}><View style={styles.createArt}><Asset name="category-route" width={307} height={102.33} fit="stretch"/></View></View></View><View style={[styles.flex,styles.gap4]}><Label variant="heading13" color={tokens.color.ink}>按自己的节奏，创建一条路线</Label><Label variant="body12" color={tokens.color.brand}>{conditions}</Label></View></View><Label variant="body11" color={tokens.color.muted}>在偏好探索台补充时间、同行与路线偏好</Label><Touch state={state==='disabled'?'default':state} label="去偏好探索台创建路线" onPress={state==='default'&&onCreate?()=>onCreate({conditions}):undefined} style={styles.createButton}>{state==='loading'?<View style={[styles.row,styles.gap8]}><ActivityIndicator size="small" color={tokens.color.white}/><Label variant="heading12" color={tokens.color.white}>正在跳转…</Label></View>:<Label variant="heading12" color={tokens.color.white}>去偏好探索台创建路线 →</Label>}</Touch></View>;
}

export interface RoutePhotoCardProps {id:string;title:string;city?:string;status?:string;imageUrl?:string;state?:CardStaticState;onPress?:(event:CardIdEvent)=>void}
export function RoutePhotoCard(props:RoutePhotoCardProps) {
  assertKnownProps(props,['id','title','city','status','imageUrl','state','onPress'],'RoutePhotoCard');const {id,title,state='default',onPress}=props;stableId(id,'RoutePhotoCard.id');requiredText(title,'RoutePhotoCard.title');assertEnum(state,['default','pressed','disabled'],'RoutePhotoCard.state');optionalText(props.city,'RoutePhotoCard.city');optionalText(props.status,'RoutePhotoCard.status');media(props.imageUrl,'RoutePhotoCard.imageUrl');callback(onPress,'RoutePhotoCard.onPress');
  return <View style={[styles.routePhotoShadow,styles.shadow]}><Touch state={state} label={`打开${title}`} onPress={onPress?()=>onPress({id}):undefined} style={styles.routePhoto}><Photo uri={props.imageUrl} width={164} height={164}/><Shade height={88} opacity={.72}/>{!!props.status&&<View style={styles.photoStatus}><Label variant="body10" color={tokens.color.brand} numberOfLines={1}>{props.status}</Label></View>}<View style={styles.photoCopy}><Label variant="heading12" color={tokens.color.white} numberOfLines={2}>{title}</Label>{!!props.city&&<Label variant="body11" color={tokens.color.border} numberOfLines={1}>{props.city}</Label>}</View></Touch></View>;
}

export interface StationPhotoCardProps {id:string;title:string;subtitle?:string;imageUrl?:string;state?:CardStaticState;onPress?:(event:CardIdEvent)=>void}
export function StationPhotoCard(props:StationPhotoCardProps) {
  assertKnownProps(props,['id','title','subtitle','imageUrl','state','onPress'],'StationPhotoCard');const {id,title,state='default',onPress}=props;stableId(id,'StationPhotoCard.id');requiredText(title,'StationPhotoCard.title');assertEnum(state,['default','pressed','disabled'],'StationPhotoCard.state');optionalText(props.subtitle,'StationPhotoCard.subtitle');media(props.imageUrl,'StationPhotoCard.imageUrl');callback(onPress,'StationPhotoCard.onPress');
  return <Touch state={state} label={`打开${title}站点详情`} onPress={onPress?()=>onPress({id}):undefined} style={styles.station}><Photo uri={props.imageUrl} width={117} height={59} rounded={tokens.radius[12]}/><View style={[styles.flex,styles.gap4]}><Label variant="heading14" numberOfLines={1}>{title}</Label>{!!props.subtitle&&<View style={styles.row4}><Asset name="scenic-location" width={9} height={10}/><Label variant="body10" color={tokens.color.placeholder} numberOfLines={1}>{props.subtitle}</Label></View>}</View><Arrow/></Touch>;
}

export interface RouteOrganizerProps {id:string;name:string;avatarUrl?:string;level?:string;badges?:readonly OrganizerBadge[];actionLabel?:string;state?:CardStaticState;onOpen?:(event:CardIdEvent)=>void}
export function RouteOrganizer(props:RouteOrganizerProps) {
  assertKnownProps(props,['id','name','avatarUrl','level','badges','actionLabel','state','onOpen'],'RouteOrganizer');const {id,name,state='default',onOpen,actionLabel='查看主页'}=props;stableId(id,'RouteOrganizer.id');requiredText(name,'RouteOrganizer.name');requiredText(actionLabel,'RouteOrganizer.actionLabel');assertEnum(state,['default','pressed','disabled'],'RouteOrganizer.state');media(props.avatarUrl,'RouteOrganizer.avatarUrl');optionalText(props.level,'RouteOrganizer.level');callback(onOpen,'RouteOrganizer.onOpen');
  const badges=strings(props.badges,3,'RouteOrganizer.badges');badges.forEach(badge=>assertEnum(badge,badgeNames,'RouteOrganizer.badges'));
  return <Touch state={state} label={`查看${name}的主页`} onPress={onOpen?()=>onOpen({id}):undefined} style={styles.organizer}><AvatarSlot uri={props.avatarUrl} size={44}/><View style={[styles.flex,styles.gap4]}><Label variant="heading14" numberOfLines={1}>{name}</Label>{(!!props.level||!!badges.length)&&<View style={styles.badges}>{!!props.level&&<View style={styles.tagSlot}><Tag label={props.level} showIcon icon="medal"/></View>}{badges.map(badge=><Asset key={badge} name={`badge-${badge}`} width={21} height={22}/>)}</View>}</View><View style={styles.organizerAction}><Label variant="body10" numberOfLines={1}>{actionLabel}</Label><Arrow/></View></Touch>;
}

export interface AddRouteTileProps {label?:string;hint?:string;state?:CardStaticState;onPress?:()=>void}
export function AddRouteTile(props:AddRouteTileProps) {
  assertKnownProps(props,['label','hint','state','onPress'],'AddRouteTile');const {label='添加路线',hint='记录你的\n下一段旅程',state='default',onPress}=props;requiredText(label,'AddRouteTile.label');optionalText(hint,'AddRouteTile.hint');assertEnum(state,['default','pressed','disabled'],'AddRouteTile.state');callback(onPress,'AddRouteTile.onPress');
  return <Touch state={state} label={label} onPress={onPress} style={styles.addTile}><Asset name="add-route" width={24} height={24}/><View style={styles.addLabel}><Label variant="body12">{label}</Label></View>{!!hint&&<View style={styles.addHint}><Label variant="body11" color={tokens.color.placeholder}>{hint}</Label></View>}</Touch>;
}

const styles=StyleSheet.create({
  flex:{flex:1,minWidth:0},center:{alignItems:'center',justifyContent:'center'},row:{flexDirection:'row',alignItems:'center',minWidth:0},row4:{flexDirection:'row',alignItems:'center',gap:4,minWidth:0},gap4:{gap:4},gap8:{gap:8},gap12:{gap:12},
  fillTouch:{width:'100%',alignItems:'stretch',justifyContent:'flex-start'},shadow:{shadowColor:'#000000',shadowOpacity:.16,shadowOffset:{width:0,height:1.5},shadowRadius:4,elevation:2},disabled:{opacity:tokens.opacity.disabled},
  tags:{flexDirection:'row',flexWrap:'wrap',alignItems:'flex-start',gap:4,minHeight:18.34,overflow:'visible',paddingBottom:.34},tagSlot:{minWidth:0,maxWidth:'100%',flexShrink:1,overflow:'visible'},
  result:{width:'100%',borderWidth:.5,borderColor:tokens.color.border,borderRadius:tokens.radius[12]},resultHero:{alignItems:'stretch',overflow:'hidden'},resultList:{flexDirection:'row',alignItems:'center',gap:12,minHeight:112,padding:12},heroMedia:{width:'100%',height:112},heroBadge:{position:'absolute',left:12,top:12,paddingHorizontal:8,paddingVertical:4,borderRadius:tokens.radius[8],backgroundColor:tokens.color.ink},heroBody:{padding:12,gap:8,width:'100%'},listBody:{gap:6},
  route:{height:163,width:'100%',borderRadius:tokens.radius[12],borderWidth:1,borderColor:tokens.color.border,backgroundColor:tokens.color.page},routeTouch:{width:'100%',height:161,alignItems:'stretch',borderRadius:tokens.radius[12],overflow:'hidden'},routeCover:{position:'absolute',left:0,top:0,width:'142.56%'},routeShade:{position:'absolute',left:0,bottom:0,width:'62%',height:82.5},routeCaption:{position:'absolute',left:12,right:'50%',bottom:4,gap:2},routeCity:{gap:4,marginBottom:8},routePaper:{position:'absolute',top:0,right:0,bottom:0,width:'49.56%',overflow:'hidden'},routePaperArt:{position:'absolute',left:-10.75,top:-15.5,opacity:.8},routeInfo:{position:'absolute',right:11,top:8,bottom:8,width:'40.67%'},routeStatus:{flexDirection:'row',alignItems:'center',gap:4,backgroundColor:tokens.color.white,borderRadius:10.5,paddingHorizontal:7,height:24,marginLeft:8,marginRight:40},routeFavorite:{position:'absolute',right:0,top:0},routeMembers:{flexDirection:'row',alignItems:'center',gap:8,height:15,marginTop:6,marginLeft:7.5},memberAvatars:{flexDirection:'row',alignItems:'center',gap:2,flexShrink:0},unknown:{width:15,height:15,alignItems:'center',justifyContent:'center'},routeDetails:{marginTop:6,borderTopWidth:.5,borderBottomWidth:.5,borderColor:tokens.color.border,paddingVertical:2,flexDirection:'row',justifyContent:'space-between',gap:8},routeColumn:{flex:1,minWidth:0,gap:0},routeDivider:{width:.5,backgroundColor:tokens.color.border},routeHost:{flexDirection:'row',alignItems:'center',gap:4,marginTop:6},routePrice:{maxWidth:'35%',flexShrink:1},
  scenic:{width:'100%',minHeight:128,borderRadius:tokens.radius[12],backgroundColor:tokens.color.white},scenicBody:{minHeight:112,justifyContent:'center'},scenicTouch:{flexDirection:'row',alignItems:'flex-start',justifyContent:'flex-start',gap:12,minHeight:128,paddingLeft:8,paddingRight:12,paddingVertical:8},scenicFavorite:{position:'absolute',left:82,top:8},scenicPeople:{flexDirection:'row',alignItems:'center',gap:8,minHeight:32},scenicAvatars:{flexDirection:'row',alignItems:'center',height:28,flexShrink:0},scenicOverlap:{marginLeft:-8},peopleCopy:{flex:1,flexDirection:'row',flexWrap:'wrap',alignItems:'baseline',gap:8,minWidth:0},
  shop:{width:'100%',minHeight:188,borderWidth:.6,borderColor:tokens.color.border,borderRadius:7,backgroundColor:tokens.color.white},shopMedia:{width:'100%',height:78,borderTopLeftRadius:6,borderTopRightRadius:6,overflow:'hidden'},shopFavorite:{position:'absolute',right:0,top:0},shopPlay:{position:'absolute',left:'50%',top:17,marginLeft:-22,width:44,height:44},videoDuration:{position:'absolute',bottom:5,right:5,flexDirection:'row',alignItems:'center',gap:2,paddingHorizontal:4,height:16,borderRadius:tokens.radius[8],backgroundColor:tokens.color.ink},shopBody:{paddingTop:3,paddingHorizontal:6,paddingBottom:7,gap:4},
  lightCard:{width:'100%',borderRadius:tokens.radius[12],backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border},personTouch:{width:'100%',padding:12,gap:8,alignItems:'stretch',justifyContent:'flex-start'},bookingCopy:{paddingRight:84},booking:{position:'absolute',right:12,top:12},bookingTouch:{width:76,height:44},works:{flexDirection:'row',gap:6,width:'100%'},service:{flex:1,minWidth:0,alignItems:'flex-end'},
  create:{minHeight:145,width:'100%',backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.brand,borderRadius:tokens.radius[12],padding:12,gap:8},createArtClip:{width:43,height:39,overflow:'hidden'},createArtInner:{position:'absolute',width:54,height:39,left:-4.5,top:2.5,overflow:'hidden'},createArt:{position:'absolute',left:-9,top:-24.17},createButton:{width:'100%',minHeight:44,borderRadius:tokens.radius.full,backgroundColor:tokens.color.brand,paddingHorizontal:8},
  routePhotoShadow:{width:164,height:164,borderRadius:tokens.radius[12]},routePhoto:{width:164,height:164,borderRadius:tokens.radius[12],overflow:'hidden'},photoStatus:{position:'absolute',right:12,top:12,maxWidth:140,paddingHorizontal:6,paddingVertical:2,borderRadius:tokens.radius[4],backgroundColor:tokens.color.tag},photoCopy:{position:'absolute',left:12,right:12,bottom:12,gap:2},station:{width:'100%',minHeight:65,padding:3,flexDirection:'row',gap:8,borderRadius:tokens.radius[12],backgroundColor:tokens.color.white,justifyContent:'flex-start'},organizer:{width:'100%',minHeight:47,flexDirection:'row',justifyContent:'flex-start',gap:12},badges:{flexDirection:'row',alignItems:'center',gap:4,minHeight:22,overflow:'visible'},organizerAction:{maxWidth:88,flexDirection:'row',alignItems:'center',flexShrink:0},addTile:{width:136,minHeight:144,paddingHorizontal:12,paddingVertical:20,borderRadius:tokens.radius[12],backgroundColor:material.addTile},addLabel:{marginTop:12},addHint:{marginTop:6},
});
