/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, { useEffect, useId, useRef, useState } from 'react';
import {AccessibilityInfo, Animated, Easing, StyleSheet} from 'react-native';
import {View} from '../skin';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { Asset, Label, Touch } from '../primitives';
import { tokens } from '../tokens';
import { assertEnum, assertKnownProps, assertState, requiredText, type ControlState } from '../types';

/** Fixed component materials from Figma; these are not consumer theme overrides. */
const material = Object.freeze({ accent: '#F19665', rim: '#D5AD8A', complete: '#52C41A' });
const functionalIcons = ['back', 'home', 'menu', 'preview', 'share', 'create-ai', 'search', 'close', 'check'] as const;
export type ActionIcon = typeof functionalIcons[number];
type Priority = 'primary' | 'secondary';
type Theme = 'light' | 'dark';
const known = assertKnownProps;
function bool(value: unknown, field: string): asserts value is boolean { if (typeof value !== 'boolean') throw new TypeError(`${field} must be boolean`); }
function callback(value: unknown, field: string) { if (value !== undefined && typeof value !== 'function') throw new TypeError(`${field} must be a function`); }
function actionAsset(icon: ActionIcon, tone: Theme | 'brand' | 'accent') {
  assertEnum(icon, functionalIcons, 'icon');
  return tone === 'light' || tone === 'dark' ? `nav-${icon}-${tone === 'light' ? 'surface' : 'overlay'}` : `action-${icon}-${tone}`;
}

/** Same open-ring geometry as the source CSS, with reduced-motion support. */
function Spinner({ color, size = 16 }: { color: string; size?: number }) {
  const progress = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    let alive = true;
    let animation: Animated.CompositeAnimation | undefined;
    const update = (reduced: boolean) => {
      if (!alive) return;
      animation?.stop(); progress.setValue(0);
      if (!reduced && alive) {
        animation = Animated.loop(Animated.timing(progress, { toValue: 1, duration: 800, easing: Easing.linear, useNativeDriver: true }));
        animation.start();
      }
    };
    AccessibilityInfo.isReduceMotionEnabled().then(update).catch(() => update(true));
    const subscription = AccessibilityInfo.addEventListener('reduceMotionChanged', update);
    return () => { alive = false; animation?.stop(); subscription.remove(); };
  }, [progress]);
  return <Animated.View accessible={false} style={{ width: size, height: size, borderRadius: size / 2, borderWidth: 1.5, borderColor: color, borderRightColor: 'transparent', transform: [{ rotate: progress.interpolate({ inputRange: [0, 1], outputRange: ['0deg', '360deg'] }) }] }} />;
}

function ButtonSurface() {
  const [width, setWidth] = useState(0);
  const gradientId = `button-rim-${useId().replace(/:/g, '')}`;
  return <View pointerEvents="none" style={[StyleSheet.absoluteFill, styles.buttonShadow]} onLayout={event => setWidth(event.nativeEvent.layout.width)}>
    {width > 0 && <Svg width={width} height={37} style={StyleSheet.absoluteFill}>
      <Defs><LinearGradient id={gradientId} x1="0" y1="0" x2="0" y2="1"><Stop offset="0" stopColor={tokens.color.white} /><Stop offset="0.45" stopColor={tokens.color.tag} /><Stop offset="1" stopColor={tokens.color.brand} /></LinearGradient></Defs>
      <Rect x={0.5} y={0.4514} width={Math.max(0, width - 1)} height={36.0972} rx={18.0486} fill={`url(#${gradientId})`} stroke={material.rim} strokeWidth={0.666} />
    </Svg>}
    <View style={styles.orange} /><View style={styles.innerRim} />
    <View style={styles.shineClip}><View style={styles.shine} /></View>
    <View style={styles.highlightDot}><Asset name="button-highlight-dot" width={8.909} height={5.8238} fit="stretch" /></View>
    <View style={styles.highlightArc}><Asset name="button-highlight-arc" width={3} height={1.4467} fit="stretch" /></View>
  </View>;
}

export interface ButtonProps { label: string; priority?: Priority; state?: ControlState; showIcon?: boolean; onPress?: () => void }
export function Button(props: ButtonProps) {
  known(props, ['label', 'priority', 'state', 'showIcon', 'onPress'], 'Button');
  const { label, priority = 'primary', state = 'default', showIcon = false, onPress } = props;
  requiredText(label, 'Button.label'); assertEnum(priority, ['primary', 'secondary'], 'Button.priority'); assertState(state); bool(showIcon, 'Button.showIcon'); callback(onPress, 'Button.onPress');
  return <Touch state={state} label={label} onPress={onPress} style={styles.buttonTouch}>
    <View style={styles.buttonVisual}>
      {priority === 'primary' ? <ButtonSurface /> : <View pointerEvents="none" style={styles.secondary} />}
      <View style={styles.buttonContent}>
        {state === 'loading' ? <Spinner color={priority === 'primary' ? tokens.color.white : tokens.color.brand} size={14} /> : showIcon ? <Asset name="button-icon" width={13} height={14} /> : null}
        <View style={styles.shrink}><Label variant="heading14" color={priority === 'primary' ? tokens.color.white : tokens.color.ink} numberOfLines={1}>{label}</Label></View>
      </View>
    </View>
  </Touch>;
}

export interface ButtonGroupItem { id: string; label: string; priority?: Priority; state?: ControlState; showIcon?: boolean }
export interface ButtonGroupProps { actions: readonly ButtonGroupItem[]; onAction?: (id: string, index: number) => void }
export function ButtonGroup(props: ButtonGroupProps) {
  known(props, ['actions', 'onAction'], 'ButtonGroup'); callback(props.onAction, 'ButtonGroup.onAction');
  if (!Array.isArray(props.actions) || props.actions.length < 1 || props.actions.length > 3) throw new TypeError('ButtonGroup requires 1–3 actions');
  const ids = new Set<string>(); let primaryCount = 0;
  const items = props.actions.map((item, index) => {
    if (!item || typeof item !== 'object') throw new TypeError('ButtonGroup action must be an object');
    known(item, ['id', 'label', 'priority', 'state', 'showIcon'], 'ButtonGroup.action'); requiredText(item.id, 'action.id'); requiredText(item.label, 'action.label');
    if (ids.has(item.id)) throw new TypeError('ButtonGroup action IDs must be unique'); ids.add(item.id);
    const priority = item.priority ?? (index === props.actions.length - 1 ? 'primary' : 'secondary');
    assertEnum(priority, ['primary', 'secondary'], 'action.priority'); assertState(item.state ?? 'default'); bool(item.showIcon ?? false, 'action.showIcon');
    if (priority === 'primary') primaryCount++; return { ...item, priority };
  });
  if (primaryCount > 1) throw new TypeError('ButtonGroup allows at most one primary action');
  return <View style={styles.group}>{items.map((item, index) => <View key={item.id} style={styles.groupCell}><Button label={item.label} priority={item.priority} state={item.state} showIcon={item.showIcon} onPress={props.onAction ? () => props.onAction?.(item.id, index) : undefined} /></View>)}</View>;
}

export interface ActionButtonProps { label?: string; icon?: ActionIcon; showLabel?: boolean; showIcon?: boolean; theme?: Theme; appearance?: 'plain' | 'accent' | 'surface'; state?: ControlState; preset?: 'custom' | 'preference-delete' | 'preference-complete'; onPress?: () => void }
export function ActionButton(props: ActionButtonProps) {
  known(props, ['label', 'icon', 'showLabel', 'showIcon', 'theme', 'appearance', 'state', 'preset', 'onPress'], 'ActionButton');
  const { label = '', icon, showLabel = true, showIcon = props.preset !== undefined && props.preset !== 'custom' || icon !== undefined, theme = 'light', appearance = 'plain', state = 'default', preset = 'custom', onPress } = props;
  assertState(state); assertEnum(theme, ['light', 'dark'], 'ActionButton.theme'); assertEnum(appearance, ['plain', 'accent', 'surface'], 'ActionButton.appearance'); assertEnum(preset, ['custom', 'preference-delete', 'preference-complete'], 'ActionButton.preset'); bool(showLabel, 'showLabel'); bool(showIcon, 'showIcon'); callback(onPress, 'ActionButton.onPress');
  if (!showLabel && !showIcon) throw new TypeError('ActionButton requires visible content');
  if (preset !== 'custom') {
    if (label !== '' || icon !== undefined || !showLabel || !showIcon || theme !== 'light' || appearance !== 'plain') throw new TypeError('Preference actions have fixed content and appearance');
    const complete = preset === 'preference-complete';
    return <Touch state={state} label={complete ? '完成删除' : '删除已选偏好'} onPress={onPress} style={styles.iconTouch}><View style={styles.preferenceContent}>
      <Label variant="body12" color={complete ? material.complete : tokens.color.muted}>{complete ? '完成' : '删除'}</Label>
      {state === 'loading' ? <Spinner color={complete ? material.complete : tokens.color.muted} size={12} /> : <Asset name={complete ? 'preference-action-complete' : 'preference-action-delete'} width={12} height={12} />}
    </View></Touch>;
  }
  requiredText(label, 'ActionButton.label');
  if (showIcon || icon !== undefined) assertEnum(icon, functionalIcons, 'ActionButton.icon');
  const tone = appearance === 'accent' ? theme === 'dark' ? 'accent' : 'brand' : theme;
  const color = tone === 'accent' ? material.accent : tone === 'brand' ? tokens.color.brand : theme === 'dark' ? tokens.color.white : tokens.color.ink;
  return <Touch state={state} label={label} onPress={onPress} style={[styles.action, !showLabel && styles.iconTouch, appearance === 'surface' && { backgroundColor: theme === 'light' ? tokens.color.white : tokens.color.dark }]}>
    {state === 'loading' ? <Spinner color={color} /> : <>{showIcon && icon ? <Asset name={actionAsset(icon, tone)} width={16} height={16} /> : null}{showLabel && <View style={styles.shrink}><Label variant="body12" color={color} numberOfLines={1}>{label}</Label></View>}</>}
  </Touch>;
}

export interface NavigationButtonProps { label: string; icon?: ActionIcon; content?: 'icon' | 'icon-label'; appearance?: 'surface' | 'overlay'; state?: ControlState; showDot?: boolean; onPress?: () => void }
export function NavigationButton(props: NavigationButtonProps) {
  known(props, ['label', 'icon', 'content', 'appearance', 'state', 'showDot', 'onPress'], 'NavigationButton');
  const { label, icon = 'back', content = 'icon', appearance = 'surface', state = 'default', showDot = false, onPress } = props;
  requiredText(label, 'NavigationButton.label'); assertEnum(icon, functionalIcons, 'NavigationButton.icon'); assertEnum(content, ['icon', 'icon-label'], 'NavigationButton.content'); assertEnum(appearance, ['surface', 'overlay'], 'NavigationButton.appearance'); assertState(state); bool(showDot, 'NavigationButton.showDot'); callback(onPress, 'NavigationButton.onPress');
  const color = appearance === 'surface' ? tokens.color.ink : tokens.color.white;
  return <Touch state={state} label={label} onPress={onPress} style={[styles.iconTouch, content === 'icon-label' && styles.navWide]}>
    <View style={[styles.navPill, content === 'icon-label' && styles.navPillWide, appearance === 'surface' && styles.white]}>
      {state === 'loading' ? <Spinner color={color} /> : <View style={styles.navContent}><Asset name={`nav-${icon}-${appearance}`} width={16} height={16} />{content === 'icon-label' && <View style={styles.navLabel}><Label variant="body12" color={color} numberOfLines={1}>{label}</Label></View>}</View>}
    </View>{showDot && <View pointerEvents="none" style={styles.dot} />}
  </Touch>;
}

export interface FavoriteButtonProps { saved?: boolean; appearance?: 'photo' | 'surface'; state?: ControlState; accessibilityLabel?: string; onChange?: (saved: boolean) => void }
export function FavoriteButton(props: FavoriteButtonProps) {
  known(props, ['saved', 'appearance', 'state', 'accessibilityLabel', 'onChange'], 'FavoriteButton');
  const { saved = false, appearance = 'surface', state = 'default', accessibilityLabel, onChange } = props;
  bool(saved, 'FavoriteButton.saved'); assertEnum(appearance, ['photo', 'surface'], 'FavoriteButton.appearance'); assertState(state); callback(onChange, 'FavoriteButton.onChange');
  if (accessibilityLabel !== undefined) requiredText(accessibilityLabel, 'FavoriteButton.accessibilityLabel');
  return <Touch state={state} label={accessibilityLabel ?? (saved ? '取消收藏' : '收藏')} selected={saved} onPress={onChange ? () => onChange(!saved) : undefined} style={styles.iconTouch}>
    {state === 'loading' ? <View style={[styles.favoriteVisual, appearance === 'surface' && styles.favoriteSurface]}><Spinner color={appearance === 'photo' ? tokens.color.white : tokens.color.brand} size={12} /></View> : <Asset name={`favorite-${appearance}-${saved ? 'on' : 'off'}`} width={24} height={24} />}
  </Touch>;
}

export interface DetailActionProps { label?: string; tone?: Theme; context?: 'standalone' | 'embedded'; state?: ControlState; onPress?: () => void }
export function DetailAction(props: DetailActionProps) {
  known(props, ['label', 'tone', 'context', 'state', 'onPress'], 'DetailAction');
  const { label = '打开详情', tone = 'light', context = 'standalone', state = 'default', onPress } = props;
  requiredText(label, 'DetailAction.label'); assertEnum(tone, ['light', 'dark'], 'DetailAction.tone'); assertEnum(context, ['standalone', 'embedded'], 'DetailAction.context'); assertState(state); callback(onPress, 'DetailAction.onPress');
  if (context === 'embedded') {
    if (onPress) throw new TypeError('Embedded DetailAction is decorative; bind the containing card action');
    return <View accessible={false} pointerEvents="none" style={[styles.detailSlot, state === 'disabled' && styles.disabled, state === 'pressed' && styles.pressed, state === 'loading' && styles.loading]}><Asset name={`detail-${tone}`} width={16} height={16} /></View>;
  }
  return <Touch state={state} label={label} onPress={onPress} style={[styles.iconTouch, state === 'loading' && styles.loading]}><Asset name={`detail-${tone}`} width={16} height={16} /></Touch>;
}

export interface AvatarActionProps { userId: string; isSelf: boolean; relation?: 'unknown' | 'not-following' | 'following'; state?: ControlState; onEditAvatar?: (userId: string) => void; onFollow?: (userId: string) => void; onManageFollow?: (userId: string) => void }
export function AvatarAction(props: AvatarActionProps) {
  known(props, ['userId', 'isSelf', 'relation', 'state', 'onEditAvatar', 'onFollow', 'onManageFollow'], 'AvatarAction');
  const { userId, isSelf, relation = 'unknown', state = 'loading', onEditAvatar, onFollow, onManageFollow } = props;
  requiredText(userId, 'AvatarAction.userId'); bool(isSelf, 'AvatarAction.isSelf'); assertEnum(relation, ['unknown', 'not-following', 'following'], 'AvatarAction.relation'); assertState(state);
  callback(onEditAvatar, 'onEditAvatar'); callback(onFollow, 'onFollow'); callback(onManageFollow, 'onManageFollow');
  if (isSelf && relation !== 'unknown') throw new TypeError('Self avatar has no follow relation');
  if (!isSelf && relation === 'unknown' && state !== 'loading' && state !== 'disabled') throw new TypeError('Unknown follow relation must remain loading or disabled');
  const follow = !isSelf && relation === 'not-following';
  const label = isSelf ? '编辑头像' : relation === 'unknown' ? '正在查询关注关系' : follow ? '关注此用户' : '已关注，管理关注';
  const activate = () => { if (isSelf) onEditAvatar?.(userId); else if (follow) onFollow?.(userId); else if (relation === 'following') onManageFollow?.(userId); };
  const hasHandler = isSelf ? !!onEditAvatar : follow ? !!onFollow : relation === 'following' && !!onManageFollow;
  return <Touch state={state} label={label} onPress={hasHandler ? activate : undefined} style={styles.iconTouch}><View style={[styles.avatarVisual, follow && styles.followSurface]}>
    {follow ? state === 'loading' ? <Spinner color={tokens.color.white} size={12} /> : <Asset name="avatar-action-follow" width={26} height={26} /> : <><View pointerEvents="none" style={StyleSheet.absoluteFill}><Asset name="avatar-action-base" width={26} height={26} /></View>{state === 'loading' ? <Spinner color={tokens.color.muted} size={12} /> : <View style={{zIndex:1}}><Asset name={isSelf ? 'avatar-action-edit' : 'avatar-action-check'} width={12} height={12} /></View>}</>}
  </View></Touch>;
}

export interface ReplyActionProps { label: string; appearance?: 'solid' | 'inline'; state?: ControlState; onPress?: () => void }
/** Light follow-up action inside a conversation reply (2.0). */
export function ReplyAction(props: ReplyActionProps) {
  known(props, ['label', 'appearance', 'state', 'onPress'], 'ReplyAction');
  const { label, appearance = 'solid', state = 'default', onPress } = props;
  requiredText(label, 'ReplyAction.label'); assertEnum(appearance, ['solid', 'inline'], 'ReplyAction.appearance'); assertState(state); callback(onPress, 'ReplyAction.onPress');
  const color = appearance === 'solid' ? tokens.color.ink : tokens.color.brand;
  return <Touch state={state} label={label} onPress={onPress} style={[styles.replyAction, appearance === 'solid' ? styles.replyActionSolid : styles.replyActionInline]}>
    {state === 'loading' ? <Spinner color={color} /> : <><View style={styles.shrink}><Label variant="body12" color={color} numberOfLines={1}>{label}</Label></View>{appearance === 'solid' && <DetailAction tone="light" context="embedded" />}</>}
  </Touch>;
}

const styles = StyleSheet.create({
  shrink: { flexShrink: 1, minWidth: 0 }, white: { backgroundColor: tokens.color.white },
  buttonTouch: { width: '100%', minHeight: 44, justifyContent: 'center', alignItems: 'center' },
  buttonVisual: { height: 37, width: '100%' },
  buttonContent: { height: '100%', flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: tokens.space[8], paddingHorizontal: tokens.space[12] },
  buttonShadow: { borderRadius: tokens.radius.full, boxShadow: '0px 3px 1px rgba(0,0,0,0.16)' },
  orange: { position: 'absolute', top: '6.1%', bottom: '7.32%', left: 3, right: 3, backgroundColor: tokens.color.brand, borderWidth: 0.888, borderColor: tokens.color.white, borderRadius: tokens.radius.full },
  innerRim: { position: 'absolute', top: '12.2%', bottom: '13.41%', left: 6, right: 6, borderWidth: 0.533, borderColor: tokens.color.brand, borderRadius: tokens.radius.full },
  shineClip: { position: 'absolute', top: '9.76%', bottom: '52.41%', left: 7.5, right: 7.5, overflow: 'hidden' },
  shine: { position: 'absolute', top: 0, left: 0, right: 0, height: 30, borderWidth: 0.888, borderColor: tokens.color.white, borderRadius: tokens.radius.full },
  highlightDot: { position: 'absolute', left: 11.5, top: '14.63%' }, highlightArc: { position: 'absolute', left: 23, top: '12.68%' },
  secondary: { position: 'absolute', top: 0, bottom: 0, left: 0, right: 0, backgroundColor: tokens.color.white, borderColor: tokens.color.send, borderWidth: 0.7, borderRadius: tokens.radius.full },
  group: { flexDirection: 'row', alignItems: 'center', width: '100%', gap: tokens.space[8] }, groupCell: { flex: 1, minWidth: 0 },
  action: { width: 72, maxWidth: '100%', height: 44, gap: tokens.space[8], paddingHorizontal: tokens.space[12], borderRadius: tokens.radius.full, flexDirection: 'row', alignItems: 'center', justifyContent: 'center' },
  iconTouch: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  preferenceContent: { width: 40, height: 18, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 4 },
  navWide: { width: 112 }, navPill: { width: 28, height: 28, paddingHorizontal: 6, borderRadius: tokens.radius.full, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' }, navPillWide: { width: 96 },
  navContent: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 4, maxWidth: '100%' }, navLabel: { maxWidth: 64, flexShrink: 1 },
  dot: { position: 'absolute', left: 29, top: 9, width: 6, height: 6, borderRadius: tokens.radius.full, backgroundColor: tokens.color.danger },
  favoriteVisual: { width: 24, height: 24, alignItems: 'center', justifyContent: 'center' }, favoriteSurface: { borderRadius: tokens.radius.full, backgroundColor: tokens.color.page },
  detailSlot: { width: 24, height: 24, alignItems: 'center', justifyContent: 'center' }, disabled: { opacity: 0.4 }, pressed: { opacity: 0.8 }, loading: { opacity: 0.6 },
  avatarVisual: { width: 26, height: 26, alignItems: 'center', justifyContent: 'center' }, followSurface: { backgroundColor: tokens.color.send, borderRadius: tokens.radius.full },
  replyAction: { minHeight: 45, borderRadius: 12, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 4 }, replyActionSolid: { width: '100%', paddingHorizontal: 12, backgroundColor: tokens.color.white, borderWidth: 0.5, borderColor: tokens.color.border }, replyActionInline: { width: 96, maxWidth: '100%' },
});
