/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React from 'react';
import {ActivityIndicator, ScrollView, StyleSheet} from 'react-native';
import {View} from '../skin';
import {tokens} from '../tokens';
import {Label,Touch} from '../primitives';
import {assertEnum,assertKnownProps,requiredText} from '../types';
import {ResultCard,RouteCard,ScenicCard,type ResultItem,type RouteItem,type ScenicItem,type CardOpenEvent,type CardFavoriteEvent} from './cards';

export type LayoutKind='page'|'section'|'list'|'shop-grid';
export interface LayoutProps {kind?:LayoutKind;children:React.ReactNode}
export function Layout(props:LayoutProps){
  assertKnownProps(props,['kind','children'],'Layout');const {kind='page',children}=props;assertEnum(kind,['page','section','list','shop-grid'],'Layout.kind');
  const items=React.Children.toArray(children);
  return <View style={{gap:kind==='list'||kind==='shop-grid'?12:16,padding:kind==='page'?16:0}}>{kind==='shop-grid'?Array.from({length:Math.ceil(items.length/2)},(_,row)=><View key={row} style={{flexDirection:'row',gap:12}}><View style={s.flex}>{items[row*2]}</View><View style={s.flex}>{items[row*2+1]??null}</View></View>):children}</View>;
}
type LoadState='idle'|'loading'|'ready'|'error'|'loadingMore'|'moreError';
interface ListBase {loadState:LoadState;hasMore?:boolean;onMore?:()=>void;onRetry?:()=>void;onOpen?:(event:CardOpenEvent)=>void;onFavoriteChange?:(event:CardFavoriteEvent)=>void}
export type ContentListProps=ListBase & (
  {entity:'route';items:readonly RouteItem[];scene?:'catalog'|'context';totalMatches?:never;queryId?:never}|
  {entity:'route';items:readonly RouteItem[];scene:'conversation';totalMatches:number;queryId:string}|
  {entity:'scenic';items:readonly ScenicItem[];scene:'discovery';totalMatches?:never;queryId?:never}|
  {entity:'shop'|'dish'|'scenic';items:readonly ResultItem[];scene:'conversation';totalMatches:number;queryId:string}|
  {entity:'shop';items:readonly ResultItem[];scene?:'catalog';totalMatches?:never;queryId?:never}|
  {entity:'shop'|'scenic';items:readonly ResultItem[];scene:'context';totalMatches?:never;queryId?:never}
);
/** Small composed result blocks; large feeds should virtualize these same cards in the host. */
export function ContentList(props:ContentListProps){
  assertKnownProps(props,['entity','items','scene','totalMatches','queryId','loadState','hasMore','onMore','onRetry','onOpen','onFavoriteChange'],'ContentList');
  const {entity,items,scene='catalog',loadState,hasMore=false,onOpen,onFavoriteChange,onMore,onRetry}=props;
  assertEnum(loadState,['idle','loading','ready','error','loadingMore','moreError'],'loadState');
  assertEnum(entity,['shop','dish','scenic','route'],'ContentList.entity');assertEnum(scene,['catalog','conversation','context','discovery'],'ContentList.scene');
  if(scene==='discovery'&&entity!=='scenic'||scene==='catalog'&&!['shop','route'].includes(entity)||scene==='context'&&entity==='dish')throw new TypeError('Use a registered scene/entity combination');
  if(scene==='context'&&loadState==='ready'&&items.length!==1)throw new TypeError('A ready context summary requires exactly one item');
  if(scene==='conversation'&&loadState==='ready'&&Number(props.totalMatches)>0&&items.length===0)throw new TypeError('Nonzero matches require loaded items; show loading or error instead');
  if(scene!=='conversation'&&(props.totalMatches!==undefined||props.queryId!==undefined))throw new TypeError('Query totals belong to conversation results');
  const ids=new Set<string>();for(const item of items){requiredText(item.id,'item.id');if(ids.has(item.id))throw new TypeError('Duplicate item id');ids.add(item.id);}
  if(scene==='conversation'){
    requiredText(props.queryId,'queryId');if(!Number.isSafeInteger(props.totalMatches)||Number(props.totalMatches)<items.length)throw new TypeError('totalMatches must be the real total, not the current page length');
  }
  if(['loadingMore','moreError'].includes(loadState)&&!items.length)throw new TypeError('Append feedback requires existing results');
  const color=tokens.color.muted;
  return <View style={{gap:12}}>
    {items.map(item=>entity==='route'?<RouteCard key={item.id} item={item as RouteItem} onOpen={onOpen} onFavoriteChange={onFavoriteChange}/>:entity==='scenic'&&scene==='discovery'?<ScenicCard key={item.id} item={item as ScenicItem} onOpen={onOpen} onFavoriteChange={onFavoriteChange}/>:scene==='conversation'?<ResultCard key={item.id} item={item} scene="conversation" entity={entity as 'shop'|'dish'|'scenic'} totalMatches={props.totalMatches!} queryId={props.queryId!} onOpen={onOpen}/>:scene==='context'?<ResultCard key={item.id} item={item} scene="context" entity={entity as 'shop'|'scenic'} onOpen={onOpen}/>:<ResultCard key={item.id} item={item} scene="catalog" entity="shop" onOpen={onOpen}/>)}
    {loadState==='idle'&&!items.length&&<Label color={color}>输入关键词开始搜索</Label>}
    {(loadState==='loading'||loadState==='loadingMore')&&<View style={s.feedback}><ActivityIndicator color={tokens.color.brand}/><Label color={color}>{items.length?'正在加载更多':'正在加载'}</Label></View>}
    {(loadState==='error'||loadState==='moreError')&&<View style={s.feedback}><Label color={color}>{items.length?'后续结果加载失败，已有内容已保留':'加载失败'}</Label>{onRetry&&<Touch label="重试加载" onPress={onRetry}><Label color={tokens.color.brand}>重试</Label></Touch>}</View>}
    {loadState==='ready'&&!items.length&&<Label color={color}>暂无结果，试试其他关键词</Label>}
    {loadState==='ready'&&hasMore&&onMore&&<Touch label="加载更多" onPress={onMore}><Label color={color}>加载更多</Label></Touch>}
  </View>;
}

/** RN composition adapter: safe area belongs to the host, consumed exactly once here if supplied. */
export interface AppPageProps {header?:React.ReactNode;tabs?:React.ReactNode;children:React.ReactNode;bottomActions?:React.ReactNode;insets:{top:number;bottom:number;left:number;right:number};externalBottomHeight?:number;scrollable?:boolean}
export function AppPage(props:AppPageProps){
  assertKnownProps(props,['header','tabs','children','bottomActions','insets','externalBottomHeight','scrollable'],'AppPage');
  const {header,tabs,children,bottomActions,insets,externalBottomHeight=0,scrollable=true}=props;
  if(!insets||typeof insets!=='object')throw new TypeError('AppPage requires explicit safe-area insets');
  assertKnownProps(insets,['top','bottom','left','right'],'AppPage.insets');
  for(const value of [insets.top,insets.bottom,insets.left,insets.right,externalBottomHeight])if(!Number.isFinite(value)||value<0)throw new TypeError('Insets and external occupied height must be nonnegative dp');
  return <View style={[s.page,{paddingTop:insets.top,paddingLeft:insets.left,paddingRight:insets.right,paddingBottom:insets.bottom+externalBottomHeight}]}>
    {header&&<View style={s.header}>{header}</View>}{tabs}
    {scrollable?<ScrollView style={s.flex} contentContainerStyle={s.content} keyboardShouldPersistTaps="handled">{children}</ScrollView>:<View style={s.flex}>{children}</View>}
    {bottomActions&&<View style={s.bottomActions}>{bottomActions}</View>}
  </View>;
}
export interface TabItem {id:string;label:string;disabled?:boolean}
export interface TabBarProps {items:readonly TabItem[];value:string;onChange:(id:string)=>void}
export function TabBar(props:TabBarProps){
  assertKnownProps(props,['items','value','onChange'],'TabBar');
  const ids=new Set<string>();for(const item of props.items){requiredText(item.id,'tab.id');requiredText(item.label,'tab.label');if(ids.has(item.id))throw new TypeError('Duplicate tab id');ids.add(item.id);}if(!ids.has(props.value))throw new TypeError('Selected tab must exist');
  return <ScrollView horizontal showsHorizontalScrollIndicator={false} style={s.tabs} contentContainerStyle={s.tabsContent} keyboardShouldPersistTaps="handled">{props.items.map(item=><Touch key={item.id} role="tab" label={item.label} selected={item.id===props.value} state={item.disabled?'disabled':'default'} onPress={()=>{if(item.id!==props.value)props.onChange(item.id);}} style={s.tab}><Label variant="body12" color={item.id===props.value?tokens.color.brand:tokens.color.muted}>{item.label}</Label>{item.id===props.value&&<View style={s.tabIndicator}/>}</Touch>)}</ScrollView>;
}
const s=StyleSheet.create({feedback:{padding:16,alignItems:'center',gap:8},page:{flex:1,backgroundColor:tokens.color.page},flex:{flex:1},header:{minHeight:44,paddingHorizontal:8,flexDirection:'row',alignItems:'center'},content:{padding:16,gap:16},bottomActions:{paddingHorizontal:16,paddingVertical:8,gap:8},tabs:{flexGrow:0,flexShrink:0,height:44,backgroundColor:tokens.color.page},tabsContent:{minWidth:'100%',alignItems:'center',paddingHorizontal:16,gap:16},tab:{paddingHorizontal:8,minHeight:44},tabIndicator:{position:'absolute',bottom:4,width:20,height:2,borderRadius:1,backgroundColor:tokens.color.brand}});
