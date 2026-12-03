/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, {useEffect, useRef, useState} from 'react';
import {ActivityIndicator, StyleSheet} from 'react-native';
import {Pressable, View} from '../skin';
import {tokens} from '../tokens';
import {Asset, Label, Photo, Touch} from '../primitives';
import {actionable, assertEnum, assertKnownProps, requiredText, type ControlState} from '../types';

export interface QueryBubbleProps {id:string;text:string;time:string;avatarUrl?:string}
export function QueryBubble(props:QueryBubbleProps){
  assertKnownProps(props,['id','text','time','avatarUrl'],'QueryBubble');
  requiredText(props.id,'id');requiredText(props.text,'text');requiredText(props.time,'time');
  return <View style={s.message} accessible accessibilityLabel={`${props.time}，你说：${props.text}`}>
    <View style={s.time}><Label variant="body10" color={tokens.color.muted}>{props.time}</Label></View>
    <View style={[s.bubble,s.query]}><Label variant="body13" color={tokens.color.ink}>{props.text}</Label></View>
    <Photo uri={props.avatarUrl} width={32} height={32} rounded={999} fallbackAsset="avatar-fallback"/>
  </View>;
}
export interface ReplyProps {id:string;text?:string;time:string;state?:'default'|'typing'|'generating'|'error';retrying?:boolean;onRetry?:(id:string)=>void}
export function Reply(props:ReplyProps){
  assertKnownProps(props,['id','text','time','state','retrying','onRetry'],'Reply');
  const {id,text='',time,state='default',retrying=false,onRetry}=props;
  requiredText(id,'id');requiredText(time,'time');assertEnum(state,['default','typing','generating','error'],'Reply.state');
  if(state==='default')requiredText(text,'text');
  return <View style={s.message}>
    <Asset name="reply-mascot" width={44} height={44}/>
    {state==='typing'?<View accessibilityLabel="正在输入"><Asset name="reply-typing" width={43.2} height={24}/></View>:<View style={[s.bubble,{minHeight:64}]}>
      {!!text&&<Label variant="body13" color={tokens.color.ink}>{text}</Label>}
      {state==='generating'&&<View style={s.replyFeedback} accessibilityLiveRegion="polite"><ActivityIndicator color={tokens.color.brand}/><Label variant="heading14" color={tokens.color.ink}>正在加载</Label><Label color={tokens.color.muted}>正在思考，请稍候</Label></View>}
      {state==='error'&&<View style={s.replyFeedback}><Label variant="heading14" color={tokens.color.ink}>加载失败</Label><Label color={tokens.color.muted}>回复生成失败，请重试</Label>{onRetry&&<Touch label="重试回复" state={retrying?'loading':'default'} onPress={()=>onRetry(id)}><Label color={tokens.color.brand}>{retrying?'重试中':'重试'}</Label></Touch>}</View>}
    </View>}
    <View style={s.time}><Label variant="body10" color={tokens.color.muted}>{time}</Label></View>
  </View>;
}
export interface HistoryItemProps {id:string;title:string;date?:string;current?:boolean;state?:ControlState;showDelete?:boolean;onSelect?:(id:string)=>void;onDelete?:(id:string)=>void;onRename?:(id:string)=>void}
export function HistoryItem(props:HistoryItemProps){
  assertKnownProps(props,['id','title','date','current','state','showDelete','onSelect','onDelete','onRename'],'HistoryItem');
  const {id,title,date='',current=false,state='default',showDelete=true,onSelect,onDelete,onRename}=props;
  requiredText(id,'id');requiredText(title,'title');const enabled=actionable(state);const long=useRef(false);const deleting=useRef(false);
  useEffect(()=>{if(actionable(state))deleting.current=false;},[id,state]);
  const remove=()=>{if(!enabled||deleting.current||!onDelete)return;deleting.current=true;try{onDelete(id);}catch(error){deleting.current=false;throw error;}};
  return <View style={[s.history,current&&s.current,state==='disabled'&&{opacity:.4}]}>
    <Pressable disabled={!enabled} accessibilityRole="button" accessibilityLabel={`${title} ${date}${current?' 当前会话':''}`} accessibilityState={{disabled:!enabled,selected:current,busy:state==='loading'}} onPressIn={()=>{long.current=false;}} onLongPress={onRename?()=>{if(enabled){long.current=true;onRename(id);}}:undefined} onPress={()=>{if(enabled&&!current&&!long.current)onSelect?.(id);}} style={({pressed})=>[s.historyBody,{opacity:pressed||state==='pressed'?.8:1}]}>
      <Label variant={current?'heading13':'body13'} color={tokens.color.ink} numberOfLines={1}>{title}</Label>
      <View style={s.row}><Label color={tokens.color.muted}>{date}</Label>{current&&<Label color={tokens.color.brand}>• 当前会话</Label>}</View>
    </Pressable>
    {current&&<View style={s.currentLine}/>}
    {showDelete&&onDelete&&<Touch label={`删除会话：${title}`} state={state} onPress={remove} style={s.historyDelete}><Asset name="history-trash" width={16} height={16}/></Touch>}
  </View>;
}
export interface HistoryDeleteToastProps {operationId:string;message?:string;canUndo?:boolean;onUndo?:(operationId:string)=>void}
export function HistoryDeleteToast(props:HistoryDeleteToastProps){
  assertKnownProps(props,['operationId','message','canUndo','onUndo'],'HistoryDeleteToast');
  const {operationId,message='已删除会话',canUndo=true,onUndo}=props;requiredText(operationId,'operationId');
  const consumed=useRef(new Set<string>());const [revision,rerender]=useState(0);void revision;
  const enabled=canUndo&&!consumed.current.has(operationId)&&!!onUndo;
  return <View style={s.toast} accessibilityLiveRegion="polite"><Asset name="history-check" width={16} height={16}/><View style={s.flex}><Label variant="body13" color={tokens.color.ink} numberOfLines={1}>{message}</Label></View>{canUndo&&<Touch label="撤销删除" state={enabled?'default':'disabled'} onPress={()=>{if(enabled&&!consumed.current.has(operationId)){consumed.current.add(operationId);rerender(v=>v+1);onUndo?.(operationId);}}} style={s.undo}><Label variant="heading13" color={tokens.color.brand}>撤销</Label></Touch>}</View>;
}
export interface SearchWelcomeProps {title:string;description:string}
export function SearchWelcome(props:SearchWelcomeProps){
  assertKnownProps(props,['title','description'],'SearchWelcome');requiredText(props.title,'title');requiredText(props.description,'description');
  return <View style={s.welcome}><Asset name="reply-mascot" width={64} height={64}/><View style={[s.flex,{gap:8}]}><Label variant="heading16" color={tokens.color.ink}>{props.title}</Label><Label color={tokens.color.muted}>{props.description}</Label></View></View>;
}
export interface SearchFeedbackProps {title:string;message:string;phase?:'searching'|'stopped'|'empty'|'error';actionLabel?:string;busy?:boolean;onAction?:(phase:NonNullable<SearchFeedbackProps['phase']>)=>void}
export function SearchFeedback(props:SearchFeedbackProps){
  assertKnownProps(props,['title','message','phase','actionLabel','busy','onAction'],'SearchFeedback');
  const {title,message,phase='searching',actionLabel='',busy=false,onAction}=props;requiredText(title,'title');requiredText(message,'message');assertEnum(phase,['searching','stopped','empty','error'],'phase');
  if(actionLabel&&!onAction)throw new TypeError('SearchFeedback action requires a real handler');
  return <View style={s.feedback}><Label color={tokens.color.brand} numberOfLines={1}>{title}</Label><View style={[s.row,{justifyContent:'space-between'}]}><View style={s.flex}><Label color={tokens.color.muted} numberOfLines={1}>{message}</Label></View>{!!actionLabel&&<Touch label={actionLabel} state={busy?'loading':'default'} onPress={()=>onAction?.(phase)} style={{width:88}}><View style={s.feedbackAction}><Label color={tokens.color.brand} numberOfLines={1}>{busy?'处理中':actionLabel}</Label></View></Touch>}</View></View>;
}
const s=StyleSheet.create({
  flex:{flex:1,minWidth:0},row:{flexDirection:'row',alignItems:'center',gap:8},message:{flexDirection:'row',alignItems:'flex-start',gap:8,minHeight:44},time:{width:32,alignSelf:'flex-end',flexShrink:0},bubble:{flex:1,minWidth:0,padding:12,borderRadius:12,backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border,gap:8},query:{backgroundColor:tokens.color.tag,borderWidth:0},replyFeedback:{alignItems:'center',justifyContent:'center',minHeight:112,gap:8,padding:16},
  history:{backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border,borderRadius:12,minHeight:70},current:{backgroundColor:tokens.color.tag,borderColor:tokens.color.brand},historyBody:{paddingLeft:13,paddingRight:48,paddingVertical:12,gap:8,minHeight:70},historyDelete:{position:'absolute',right:0,top:13,width:44,height:44},currentLine:{position:'absolute',left:0,top:20.5,width:2,height:28,backgroundColor:tokens.color.brand},toast:{backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border,borderRadius:12,minHeight:46,paddingLeft:12,flexDirection:'row',alignItems:'center',gap:8},undo:{width:54,borderLeftWidth:.5,borderLeftColor:tokens.color.border},welcome:{backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border,borderRadius:12,flexDirection:'row',gap:8,paddingHorizontal:10,paddingVertical:18,minHeight:104,alignItems:'center'},feedback:{backgroundColor:tokens.color.white,borderWidth:.5,borderColor:tokens.color.border,borderRadius:12,paddingHorizontal:12,paddingTop:12,paddingBottom:8,minHeight:72},feedbackAction:{height:32,width:88,borderRadius:8,backgroundColor:tokens.color.tag,justifyContent:'center',alignItems:'center',paddingHorizontal:8},
});
