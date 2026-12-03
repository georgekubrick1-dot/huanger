/* Vendored from design-library-rn by rn/scripts/sync-design-rn.mjs. Do not edit; re-run the script. */
// @ts-nocheck
import React, { useEffect, useRef, useState } from 'react';
import {Image, StyleSheet} from 'react-native';
import {Pressable, Text, TextInput, View} from '../skin';
import { Asset, Label, Touch } from '../primitives';
import { tokens } from '../tokens';
import { getDecorativeFontFamily } from '../fonts';
import { assertEnum, assertKnownProps, assertState, requiredText, type ControlState } from '../types';

const { color, typography } = tokens;
export type InputActionState = 'default' | 'pressed' | 'disabled';
const actionStates = ['default', 'pressed', 'disabled'] as const;
const fieldStates = ['default', 'focused', 'error', 'disabled'] as const;
const searchStates = ['default', 'focused', 'loading', 'disabled'] as const;

function check(props: object, names: readonly string[], name: string) {
  assertKnownProps(props, names, name);
  for (const [key, value] of Object.entries(props)) {
    if (/^on[A-Z]/.test(key) && value !== undefined && typeof value !== 'function') {
      throw new TypeError(`${name}.${key} must be a callback`);
    }
  }
}
function text(value: unknown, name: string): asserts value is string {
  if (typeof value !== 'string') throw new TypeError(`${name} must be text`);
}
function boolean(value: unknown, name: string): asserts value is boolean {
  if (typeof value !== 'boolean') throw new TypeError(`${name} must be boolean`);
}
function https(value: string, name: string) {
  if (value && (!/^https:\/\/[^/\s?#]+\/[^\s]*$/.test(value) || /figma\.com\/api\/mcp/i.test(value))) {
    throw new TypeError(`${name} must be an empty string or permanent HTTPS URL`);
  }
}

let reportedMissingTagFont = false;
export interface TagProps { label?: string; showIcon?: boolean; icon?: 'verified' | 'medal' }
export function Tag(props: TagProps) {
  check(props, ['label', 'showIcon', 'icon'], 'Tag');
  const { label = '标签', showIcon = false, icon = 'verified' } = props;
  requiredText(label, 'Tag.label');
  boolean(showIcon, 'Tag.showIcon');
  assertEnum(icon, ['verified', 'medal'], 'Tag.icon');
  const family = getDecorativeFontFamily();
  useEffect(() => {
    if (!family && !reportedMissingTagFont) {
      reportedMissingTagFont = true;
      console.warn('[design-rn] Tag is using a temporary system-font preview. Load the full licensed LXGW WenKai TC font and call configureTypography({tagFontFamily}) before mounting the app for the intended visual.');
    }
  }, [family]);
  return <View accessible accessibilityRole="text" accessibilityLabel={label} style={s.tag}>
    <View pointerEvents="none" style={s.tagArtwork}>
      {['tag-paper', 'tag-tint', 'tag-outline', 'tag-outline-second'].map(name =>
        <View key={name} style={StyleSheet.absoluteFill}><Asset name={name} width="100%" height="100%" fit="stretch" /></View>)}
    </View>
    {showIcon ? <View style={s.tagIcon}><Asset name={icon === 'medal' ? 'level-medal' : 'tag-check'} width={icon === 'medal' ? 12 : 9.8} height={icon === 'medal' ? 12 : 9.8} /></View> : null}
    <Text numberOfLines={1} style={[s.tagText, family ? { fontFamily: family } : undefined]}>{label}</Text>
  </View>;
}

export interface AvatarProps { src?: string; alt: string; onError?: () => void }
export function Avatar(props: AvatarProps) {
  check(props, ['src', 'alt', 'onError'], 'Avatar');
  const { src = '', alt, onError } = props;
  text(src, 'Avatar.src'); requiredText(alt, 'Avatar.alt'); https(src, 'Avatar.src');
  const [image, setImage] = useState<{ src: string; status: 'loaded' | 'failed' }>();
  const currentSource = useRef(src); currentSource.current = src;
  const reported = useRef(new Set<string>());
  const loaded = image?.src === src && image.status === 'loaded';
  const failed = image?.src === src && image.status === 'failed';
  return <View accessible accessibilityRole="image" accessibilityLabel={alt} style={s.avatar}>
    {src && !failed ? <Image key={src} source={{ uri: src }} resizeMode="cover" accessible={false}
      style={[s.avatarImage, !loaded && s.transparent]}
      onLoad={() => { if (currentSource.current === src) setImage({ src, status: 'loaded' }); }}
      onError={() => {
        if (currentSource.current !== src) return;
        setImage({ src, status: 'failed' });
        if (!reported.current.has(src)) { reported.current.add(src); onError?.(); }
      }} /> : null}
    {!loaded || !src ? <Asset name="avatar-fallback" width={44} height={44} /> : null}
  </View>;
}

export interface FormFieldProps {
  fieldId: string; kind?: 'date' | 'select'; value?: string; placeholder?: string;
  errorMessage?: string; state?: typeof fieldStates[number];
  onActivate?: (event: { fieldId: string; kind: 'date' | 'select' }) => void;
}
export function FormField(props: FormFieldProps) {
  check(props, ['fieldId', 'kind', 'value', 'placeholder', 'errorMessage', 'state', 'onActivate'], 'FormField');
  const { fieldId, kind = 'date', value = '', placeholder = '请选择', errorMessage = '', state = 'default', onActivate } = props;
  requiredText(fieldId, 'FormField.fieldId'); assertEnum(kind, ['date', 'select'], 'FormField.kind');
  assertEnum(state, fieldStates, 'FormField.state'); text(value, 'FormField.value');
  requiredText(placeholder, 'FormField.placeholder'); text(errorMessage, 'FormField.errorMessage');
  if (state === 'error') requiredText(errorMessage, 'FormField.errorMessage');
  return <View style={s.fullWidth}>
    <Touch label={value || placeholder} state={state === 'disabled' ? 'disabled' : 'default'} style={s.fieldTouch}
      onPress={() => onActivate?.({ fieldId, kind })}>
      <View style={[s.fieldBox, kind === 'select' && s.selectBox, state === 'focused' && s.focusedField, state === 'error' && s.errorField]}>
        <View style={s.flex}><Label variant="body12" numberOfLines={1}>{value || placeholder}</Label></View>
        <Asset name={kind === 'date' ? 'field-next' : 'field-select'} width={5.76923} height={5.76923} />
      </View>
    </Touch>
    {state === 'error' ? <View accessibilityLiveRegion="polite"><Label variant="body10" color={color.danger}>{errorMessage}</Label></View> : null}
  </View>;
}

export interface StepperProps { value?: number; min?: number; max?: number; disabled?: boolean; onChange?: (event: { value: number }) => void }
export function Stepper(props: StepperProps) {
  check(props, ['value', 'min', 'max', 'disabled', 'onChange'], 'Stepper');
  const { value = 2, min = 1, max = 6, disabled = false, onChange } = props;
  for (const [name, number] of Object.entries({ value, min, max })) {
    if (!Number.isInteger(number) || number < 1 || number > 6) throw new RangeError(`Stepper.${name} must be an integer from 1 to 6`);
  }
  if (min > max || value < min || value > max) throw new RangeError('Stepper requires min <= value <= max');
  boolean(disabled, 'Stepper.disabled');
  return <View style={s.stepper}>
    <Touch label="减少人数" state={disabled || value <= min ? 'disabled' : 'default'} style={s.stepperMinus}
      onPress={() => { if (!disabled && value > min) onChange?.({ value: value - 1 }); }}>
      <View style={s.stepperSquare}><Text style={s.stepperSymbol}>−</Text></View>
    </Touch>
    <View style={s.stepperNumber} accessible accessibilityLabel={`${value}人`} accessibilityLiveRegion="polite">
      <Label variant="body12">{String(value)}</Label>
    </View>
    <Touch label="增加人数" state={disabled || value >= max ? 'disabled' : 'default'} style={s.stepperPlus}
      onPress={() => { if (!disabled && value < max) onChange?.({ value: value + 1 }); }}>
      <View style={s.stepperSquare}><Text style={s.stepperSymbol}>+</Text></View>
    </Touch>
  </View>;
}

const categoryIcons = {
  home: ['category-route', 'category-buddy', 'category-photo', 'category-event'],
  search: ['search-shop', 'search-food', 'search-route', 'search-photo', 'search-buddy'],
  tool: ['tool-settings', 'tool-scan', 'tool-weather'],
} as const;
export type CategoryContext = keyof typeof categoryIcons;
export type CategoryIcon = typeof categoryIcons[CategoryContext][number];
export interface CategoryEntryProps { id: string; label: string; icon: CategoryIcon; context?: CategoryContext; state?: InputActionState; onOpen?: (event: { id: string; context: CategoryContext }) => void }
export function CategoryEntry(props: CategoryEntryProps) {
  check(props, ['id', 'label', 'icon', 'context', 'state', 'onOpen'], 'CategoryEntry');
  const { id, label, icon, context = 'home', state = 'default', onOpen } = props;
  requiredText(id, 'CategoryEntry.id'); requiredText(label, 'CategoryEntry.label');
  assertEnum(context, ['home', 'search', 'tool'], 'CategoryEntry.context');
  assertEnum(icon, categoryIcons[context], 'CategoryEntry.icon'); assertEnum(state, actionStates, 'CategoryEntry.state');
  return <Touch label={label} state={state} onPress={() => onOpen?.({ id, context })}
    style={[s.category, context === 'home' ? s.categoryHome : context === 'search' ? s.categorySearch : s.categoryTool]}>
    <View style={context === 'home' ? s.homeIcon : context === 'search' ? s.searchCategoryIcon : s.toolIcon}>
      {icon === 'category-route' ? <View style={s.routeCrop}><View style={s.routeAtlas}>
        <Asset name="category-route" width={307.0008} height={102.3321} fit="stretch" />
      </View></View> : <Asset name={icon} width={context === 'home' ? 54 : context === 'search' ? 26 : 24} height={context === 'home' ? 43 : context === 'search' ? 26 : 24} />}
    </View>
    <View style={s.categoryLabel}><Label variant={context === 'tool' ? 'body12' : 'heading12'} color={context === 'search' ? color.white : context === 'tool' ? color.dark : color.ink} numberOfLines={1}>{label}</Label></View>
  </Touch>;
}

export interface SectionHeaderProps { title: string; icon?: 'section-route' | ''; showIcon?: boolean; showMore?: boolean; moreLabel?: string; onMore?: () => void }
export function SectionHeader(props: SectionHeaderProps) {
  check(props, ['title', 'icon', 'showIcon', 'showMore', 'moreLabel', 'onMore'], 'SectionHeader');
  const { title, icon = 'section-route', showIcon = true, showMore = true, moreLabel = '查看更多', onMore } = props;
  requiredText(title, 'SectionHeader.title'); assertEnum(icon, ['', 'section-route'], 'SectionHeader.icon');
  boolean(showIcon, 'SectionHeader.showIcon'); boolean(showMore, 'SectionHeader.showMore'); requiredText(moreLabel, 'SectionHeader.moreLabel');
  return <View style={s.sectionHeader}>
    <View style={s.sectionTitleRow}>
      {showIcon && icon ? <View style={s.sectionIcon}><View style={s.sectionIconStroke}><Asset name={icon} width={10.6} height={24.5} /></View></View> : null}
      <View style={s.sectionTitle}>
        <Label variant="heading16" numberOfLines={1}>{title}</Label>
        <View pointerEvents="none" style={s.sectionUnderline}><Asset name="section-underline" width="100%" height={5.25008} fit="stretch" /></View>
      </View>
    </View>
    {showMore ? <Touch label={moreLabel} onPress={() => onMore?.()} style={s.sectionMore}>
      <View style={s.flex}><Label variant="body10" color={color.placeholder} numberOfLines={1}>{moreLabel}</Label></View>
      <Asset name="rn-section-chevron" width={5} height={9} />
    </Touch> : null}
  </View>;
}

const profileIcons = ['profile-pencil', 'profile-tag', 'profile-signature', 'profile-gender', 'profile-birthday', 'profile-location'] as const;
export type ProfileIcon = typeof profileIcons[number];
export interface EditRowProps { id: string; title: string; hint?: string; icon: ProfileIcon; state?: InputActionState; onPress?: (event: { id: string }) => void }
export function EditRow(props: EditRowProps) {
  check(props, ['id', 'title', 'hint', 'icon', 'state', 'onPress'], 'EditRow');
  const { id, title, hint = '', icon, state = 'default', onPress } = props;
  requiredText(id, 'EditRow.id'); requiredText(title, 'EditRow.title'); text(hint, 'EditRow.hint');
  assertEnum(icon, profileIcons, 'EditRow.icon'); assertEnum(state, actionStates, 'EditRow.state');
  return <Touch label={hint ? `${title}，${hint}` : title} state={state} onPress={() => onPress?.({ id })} style={s.editRow}>
    <View style={s.editLeading}><Asset name={icon} width={16} height={16} /></View>
    <View style={s.editCopy}><Label variant="heading13" numberOfLines={1}>{title}</Label>
      {hint ? <View style={s.hint}><Label variant="body10" color={color.placeholder} numberOfLines={2}>{hint}</Label></View> : null}
    </View>
    <View style={s.editTrailing}><Asset name="edit-add" width={14} height={14} /></View>
  </Touch>;
}

export interface FormRowProps { fieldId: string; label: string; value?: string; icon: ProfileIcon; state?: InputActionState; onPress?: (event: { fieldId: string }) => void }
export function FormRow(props: FormRowProps) {
  check(props, ['fieldId', 'label', 'value', 'icon', 'state', 'onPress'], 'FormRow');
  const { fieldId, label, value = '', icon, state = 'default', onPress } = props;
  requiredText(fieldId, 'FormRow.fieldId'); requiredText(label, 'FormRow.label'); text(value, 'FormRow.value');
  assertEnum(icon, profileIcons, 'FormRow.icon'); assertEnum(state, actionStates, 'FormRow.state');
  return <Touch label={`${label}，${value || '未设置'}`} state={state} onPress={() => onPress?.({ fieldId })} style={s.formRow}>
    <View style={s.formIcon}><Asset name={icon} width={icon === 'profile-pencil' || icon === 'profile-tag' ? 18 : 28} height={icon === 'profile-pencil' || icon === 'profile-tag' ? 18 : 28} /></View>
    <View style={s.formLabel}><Label variant="body13" numberOfLines={1}>{label}</Label></View>
    <View style={s.formValue}><Label variant="body13" numberOfLines={1}>{value || '未设置'}</Label></View>
    <Asset name="rn-form-row-chevron" width={5} height={10} />
  </Touch>;
}

const menuIcons = ['menu-message', 'menu-order', 'menu-route', 'menu-history', 'menu-favorite', 'menu-member', 'menu-intelligence', 'menu-invite'] as const;
export type MenuIcon = typeof menuIcons[number];
export interface MenuRowProps { id: string; label: string; icon: MenuIcon; badgeCount?: number; showChevron?: boolean; state?: InputActionState; onPress?: (event: { id: string }) => void }
export function MenuRow(props: MenuRowProps) {
  check(props, ['id', 'label', 'icon', 'badgeCount', 'showChevron', 'state', 'onPress'], 'MenuRow');
  const { id, label, icon, badgeCount = 0, showChevron = false, state = 'default', onPress } = props;
  requiredText(id, 'MenuRow.id'); requiredText(label, 'MenuRow.label'); assertEnum(icon, menuIcons, 'MenuRow.icon');
  assertEnum(state, actionStates, 'MenuRow.state'); boolean(showChevron, 'MenuRow.showChevron');
  if (!Number.isSafeInteger(badgeCount) || badgeCount < 0) throw new RangeError('MenuRow.badgeCount must be a non-negative integer');
  if (badgeCount > 0 && showChevron) throw new TypeError('MenuRow badge and chevron are mutually exclusive');
  return <Touch label={badgeCount ? `${label}，${badgeCount}条未读` : label} state={state} onPress={() => onPress?.({ id })}
    style={[s.menuRow, state === 'pressed' && s.menuPressed]}>
    <View style={s.menuIcon}><Asset name={icon} width={24} height={24} /></View>
    <View style={s.flex}><Text numberOfLines={1} style={s.menuLabel}>{label}</Text></View>
    {badgeCount > 0 ? <View style={s.badge}><Label variant="heading12" color={color.white}>{badgeCount > 99 ? '99+' : String(badgeCount)}</Label></View>
      : showChevron ? <Asset name="detail-light" width={16} height={16} /> : null}
  </Touch>;
}

export interface HeaderSearchProps { placeholder?: string; state?: ControlState; onOpen?: () => void }
export function HeaderSearch(props: HeaderSearchProps) {
  check(props, ['placeholder', 'state', 'onOpen'], 'HeaderSearch');
  const { placeholder = '搜索地标、店铺、路线…', state = 'default', onOpen } = props;
  requiredText(placeholder, 'HeaderSearch.placeholder'); assertState(state);
  return <Touch label={placeholder} state={state} onPress={() => onOpen?.()} style={s.headerSearch}>
    <View style={[s.headerCapsule, state === 'loading' && s.loading]}><Asset name="nav-search-surface" width={16} height={16} />
      <View style={s.flex}><Label variant="body10" color={color.placeholder} numberOfLines={1}>{placeholder}</Label></View>
    </View>
  </Touch>;
}

const bubbles = {
  festival: { width: 76.775, height: 76.775, symbolY: 12.43, captionY: 37.28, checkX: 55.03, checkY: 49.7 },
  niche: { width: 77.219, height: 77.219, symbolY: 12.43, captionY: 37.28, checkX: 54.59, checkY: 49.7 },
  cloudy: { width: 77.219, height: 77.219, symbolY: 12.43, captionY: 37.28, checkX: 55.47, checkY: 49.7 },
  portrait: { width: 77.219, height: 75.444, symbolY: 13.31, captionY: 35.95, checkX: 56.8, checkY: 47.93 },
  cycling: { width: 77.663, height: 75.444, symbolY: 13.31, captionY: 35.95, checkX: 55.47, checkY: 47.93 },
  flat: { width: 77.663, height: 75.444, symbolY: 13.31, captionY: 35.95, checkX: 55.47, checkY: 47.93 },
} as const;
export type PreferenceTheme = keyof typeof bubbles;
export interface PreferenceBubbleProps { id: string; label: string; theme?: PreferenceTheme; selected?: boolean; state?: InputActionState; onChange?: (event: { id: string; selected: boolean }) => void }
export function PreferenceBubble(props: PreferenceBubbleProps) {
  check(props, ['id', 'label', 'theme', 'selected', 'state', 'onChange'], 'PreferenceBubble');
  const { id, label, theme = 'festival', selected = false, state = 'default', onChange } = props;
  requiredText(id, 'PreferenceBubble.id'); requiredText(label, 'PreferenceBubble.label');
  assertEnum(theme, ['festival', 'niche', 'cloudy', 'portrait', 'cycling', 'flat'], 'PreferenceBubble.theme');
  assertEnum(state, actionStates, 'PreferenceBubble.state'); boolean(selected, 'PreferenceBubble.selected');
  const g = bubbles[theme];
  return <Pressable accessibilityRole="checkbox" accessibilityLabel={label} accessibilityState={{ checked: selected, disabled: state === 'disabled' }}
    disabled={state === 'disabled'} onPress={event => { event.stopPropagation(); if (state !== 'disabled') onChange?.({ id, selected: !selected }); }}
    style={({ pressed }) => [{ width: g.width, height: g.height }, { opacity: state === 'disabled' ? 0.4 : state === 'pressed' || pressed ? 0.8 : 1 }]}>
    <View pointerEvents="none" style={StyleSheet.absoluteFill}><Asset name={`preference-${theme}-bg`} width={g.width} height={g.height} /></View>
    <View pointerEvents="none" style={[s.bubbleSymbol, { top: g.symbolY }]}><Asset name={`preference-${theme}`} width={23.077} height={23.077} /></View>
    <View pointerEvents="none" style={[s.bubbleLabel, { top: g.captionY }]}><Label variant="body11" numberOfLines={1}>{label}</Label></View>
    {selected ? <View pointerEvents="none" style={{ position: 'absolute', left: g.checkX, top: g.checkY }}><Asset name="preference-check" width={19.527} height={19.527} /></View> : null}
  </Pressable>;
}

export interface SearchFieldProps {
  value?: string; placeholder?: string; theme?: 'light' | 'dark'; state?: typeof searchStates[number];
  onChange?: (event: { value: string }) => void; onSubmit?: (event: { value: string }) => void;
  onClear?: (event: { value: '' }) => void; onFocus?: () => void; onBlur?: () => void;
}
export function SearchField(props: SearchFieldProps) {
  check(props, ['value', 'placeholder', 'theme', 'state', 'onChange', 'onSubmit', 'onClear', 'onFocus', 'onBlur'], 'SearchField');
  const { value = '', placeholder = '搜索地标、店铺、路线…', theme = 'light', state = 'default', onChange, onSubmit, onClear, onFocus, onBlur } = props;
  text(value, 'SearchField.value'); requiredText(placeholder, 'SearchField.placeholder');
  assertEnum(theme, ['light', 'dark'], 'SearchField.theme'); assertEnum(state, searchStates, 'SearchField.state');
  const input = useRef<TextInput>(null);
  const [focused, setFocused] = useState(false);
  const blocked = state === 'loading' || state === 'disabled';
  useEffect(() => { if (state === 'focused') input.current?.focus(); }, [state]);
  const clear = () => { if (blocked || !value) return; onChange?.({ value: '' }); onClear?.({ value: '' }); };
  return <View style={[s.search, state === 'disabled' ? s.disabled : state === 'loading' ? s.loading : undefined]}>
    <View style={[s.searchField, theme === 'dark' && s.searchDark, (focused || state === 'focused') && s.focusedSearch]}>
      <Asset name="search-field" width={16} height={16} />
      <TextInput ref={input} value={value} placeholder={placeholder} editable={!blocked} accessibilityLabel={placeholder}
        accessibilityState={{ disabled: blocked, busy: state === 'loading' }} returnKeyType="search" autoCorrect={false}
        placeholderTextColor={theme === 'dark' ? color.subtle : color.placeholder}
        style={[s.searchInput, { color: theme === 'dark' ? color.white : color.ink }]}
        onChangeText={next => { if (!blocked) onChange?.({ value: next }); }}
        onSubmitEditing={event => { const submitted = event.nativeEvent.text.trim(); if (!blocked && submitted) onSubmit?.({ value: submitted }); }}
        onFocus={() => { setFocused(true); onFocus?.(); }} onBlur={() => { setFocused(false); onBlur?.(); }} />
      {value ? <Touch label="清除搜索" state={blocked ? 'disabled' : 'default'} onPress={clear} style={s.searchClear}>
        <Asset name={theme === 'dark' ? 'rn-search-clear-dark' : 'search-clear'} width={16} height={16} />
      </Touch> : null}
    </View>
  </View>;
}

export interface QuickRequirement { id: string; label: string }
export interface CompanionRequirementsSheetProps {
  value?: string; placeholder?: string; title?: string; description?: string; quickOptions?: readonly QuickRequirement[];
  defaultValue?: string; errorMessage?: string; onChange?: (event: { value: string }) => void;
  onCollapse?: () => void; onSetDefault?: (event: { value: string }) => void; onEditDefault?: () => void;
  onQuickSelect?: (event: { id: string }) => void;
}
export function CompanionRequirementsSheet(props: CompanionRequirementsSheetProps) {
  check(props, ['value', 'placeholder', 'title', 'description', 'quickOptions', 'defaultValue', 'errorMessage', 'onChange', 'onCollapse', 'onSetDefault', 'onEditDefault', 'onQuickSelect'], 'CompanionRequirementsSheet');
  const { value = '', placeholder = '请输入要求', title = '搭子要求', description = '', quickOptions = [], defaultValue = '', errorMessage = '', onChange, onCollapse, onSetDefault, onEditDefault, onQuickSelect } = props;
  for (const [name, v] of Object.entries({ value, placeholder, title, description, defaultValue, errorMessage })) text(v, `CompanionRequirementsSheet.${name}`);
  requiredText(title, 'CompanionRequirementsSheet.title'); requiredText(placeholder, 'CompanionRequirementsSheet.placeholder');
  if (Array.from(value).length > 20) throw new RangeError('CompanionRequirementsSheet.value exceeds 20 Unicode code points');
  if (!Array.isArray(quickOptions) || quickOptions.length > 12) throw new RangeError('CompanionRequirementsSheet.quickOptions allows up to 12 items');
  const seen = new Set<string>();
  for (const option of quickOptions) {
    assertKnownProps(option, ['id', 'label'], 'QuickRequirement'); requiredText(option.id, 'QuickRequirement.id'); requiredText(option.label, 'QuickRequirement.label');
    if (seen.has(option.id)) throw new TypeError('QuickRequirement IDs must be unique'); seen.add(option.id);
  }
  const [editorHeight, setEditorHeight] = useState(24);
  const canSave = !!value.trim() && !errorMessage;
  return <View style={s.sheet}>
    <View pointerEvents="none" style={s.sheetGlow} /><View pointerEvents="none" style={s.sheetInnerEdge} />
    <View pointerEvents="none" style={s.sheetStar}><Asset name="rn-requirements-star" width={10} height={10} /></View>
    <View pointerEvents="none" style={s.sheetSmallStar}><Asset name="requirements-decoration" width={6} height={6} /></View>
    <View style={s.sheetHeader}>
      <Asset name="requirements-people" width={36} height={36} />
      <View style={s.flex}><Label variant="heading16" color="#321A0B" numberOfLines={1}>{title}</Label></View>
      <Touch label="收起搭子要求" onPress={() => onCollapse?.()} style={s.sheetCollapse}>
        <View style={s.sheetCollapseCapsule}>
          <View style={s.sheetCollapseIcon}><View style={s.sheetCollapseArrow}><Asset name="rn-requirements-collapse" width={5} height={8} /></View></View>
          <Label variant="body12">收起</Label>
        </View>
      </Touch>
    </View>
    {description ? <View style={s.sheetDescription}><Label variant="body11" color={color.placeholder}>{description}</Label></View> : null}
    <View style={[s.sheetEditor, !!errorMessage && s.errorEditor]}>
      <TextInput value={value} multiline scrollEnabled={false} editable accessibilityLabel="搭子要求" placeholder={placeholder}
        placeholderTextColor={color.placeholder} textAlignVertical="top" style={[s.sheetInput, { height: editorHeight }]}
        onContentSizeChange={event => setEditorHeight(Math.max(24, event.nativeEvent.contentSize.height))}
        onChangeText={next => onChange?.({ value: Array.from(next).slice(0, 20).join('') })} />
      <View style={s.sheetEditorFooter}>
        <View style={s.flex} accessibilityLiveRegion="polite"><Label variant="body10" color={errorMessage ? color.danger : color.muted}>{errorMessage || `${Array.from(value).length}/20`}</Label></View>
        <Touch label="设为默认要求" state={canSave ? 'default' : 'disabled'} onPress={() => { if (canSave) onSetDefault?.({ value }); }} style={s.sheetSetDefault}>
          <Tag label="设为默认要求" />
        </Touch>
      </View>
    </View>
    <View style={s.sheetSection}><Label variant="heading12">快捷要求</Label></View>
    <View style={s.quickOptions}>{quickOptions.map(option => <Touch key={option.id} label={option.label} onPress={() => onQuickSelect?.({ id: option.id })} style={s.quickOption}>
      <Tag label={option.label} />
    </Touch>)}</View>
    <View style={s.defaultHeader}><View style={s.flex}><Label variant="heading12">默认要求</Label></View>
      <Touch label="编辑默认要求" onPress={() => onEditDefault?.()} style={s.editDefault}>
        <Label variant="body12" color={color.muted}>编辑</Label><Asset name="requirements-edit" width={12} height={12} />
      </Touch>
    </View>
    {defaultValue ? <Tag label={defaultValue} /> : null}
  </View>;
}

const s = StyleSheet.create({
  flex: { flex: 1, minWidth: 0 }, fullWidth: { width: '100%', minWidth: 0 },
  transparent: { opacity: 0 }, disabled: { opacity: 0.4 }, loading: { opacity: 0.6 },
  tag: { alignSelf: 'flex-start', maxWidth: '100%', minHeight: 18, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', paddingTop: 1.7, paddingBottom: 2.3, paddingHorizontal: 6, gap: 3, overflow: 'visible' },
  tagArtwork: { position: 'absolute', top: 0, right: 0, bottom: -0.33, left: 0 },
  tagIcon: { width: 12, height: 12, alignItems: 'center', justifyContent: 'center' },
  tagText: { fontSize: 10, lineHeight: 14, fontWeight: '700', color: color.muted, textAlign: 'center', includeFontPadding: false, flexShrink: 1 },
  avatar: { position: 'relative', width: 44, height: 44, borderRadius: 22, overflow: 'hidden', backgroundColor: color.border },
  avatarImage: { position: 'absolute', width: 44, height: 44, top: 0, left: 0 },
  fieldTouch: { width: '100%', height: 44 },
  fieldBox: { width: '100%', height: 23.9645, paddingLeft: 6, paddingRight: 8, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 6, backgroundColor: color.white, borderColor: color.ink, borderWidth: 0.7, borderRadius: 4 },
  selectBox: { height: 20.858 }, focusedField: { borderColor: color.brand, borderWidth: 1.5 }, errorField: { borderColor: color.danger, borderWidth: 1 },
  stepper: { position: 'relative', width: 107.302, height: 44 },
  stepperMinus: { position: 'absolute', left: 0, top: 0, width: 44, height: 44 }, stepperPlus: { position: 'absolute', right: 0, top: 0, width: 44, height: 44 },
  stepperSquare: { width: 21.302, height: 22.189, alignItems: 'center', justifyContent: 'center', backgroundColor: color.tag, borderRadius: 3.55 },
  stepperSymbol: { color: color.ink, fontSize: 16, lineHeight: 22, includeFontPadding: false, fontWeight: '400' },
  stepperNumber: { position: 'absolute', left: 42.651, top: 11, width: 22, height: 22, borderWidth: 0.7, borderColor: color.ink, borderRadius: 4, backgroundColor: color.white, alignItems: 'center', justifyContent: 'center' },
  category: { alignItems: 'center', justifyContent: 'center' },
  categoryHome: { width: 74, height: 70, backgroundColor: color.page, borderRadius: 24, paddingTop: 6.5, paddingBottom: 1.5, gap: 1 },
  categorySearch: { width: 60, height: 76, paddingHorizontal: 10, paddingVertical: 8, backgroundColor: color.dark, borderRadius: 12, gap: 8 },
  categoryTool: { width: 88, height: 56, gap: 6 }, categoryLabel: { minWidth: 0, maxWidth: '100%' },
  homeIcon: { width: 54, height: 43, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  searchCategoryIcon: { width: 34, height: 34, borderRadius: 12, backgroundColor: color.page, alignItems: 'center', justifyContent: 'center', overflow: 'hidden' },
  toolIcon: { width: 24, height: 24 },
  routeCrop: { position: 'absolute', width: 54, height: 39, left: 0.5, top: 4, overflow: 'hidden' },
  routeAtlas: { position: 'absolute', left: -9.0018, top: -24.1683 },
  sectionHeader: { width: '100%', minHeight: 44, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8 },
  sectionTitleRow: { flexDirection: 'row', alignItems: 'flex-start', minWidth: 0, flexShrink: 1, gap: 5 },
  sectionIcon: { width: 9.5, height: 24.5 }, sectionIconStroke: { position: 'absolute', left: -0.55, top: 0 },
  sectionTitle: { maxWidth: 231, minWidth: 0, flexShrink: 1, paddingBottom: 2.5, paddingRight: 1 },
  sectionUnderline: { position: 'absolute', left: -1.625, right: -0.625, bottom: -0.625, height: 5.25008 },
  sectionMore: { minWidth: 44, maxWidth: 110, height: 44, flexDirection: 'row', gap: 4.5, flexShrink: 0 },
  editRow: { width: '100%', minHeight: 44, flexDirection: 'row', alignItems: 'flex-start', gap: 8, paddingVertical: 4 },
  editLeading: { width: 16, height: 16 }, editTrailing: { width: 14, height: 14 }, editCopy: { flex: 1, minWidth: 0 }, hint: { marginTop: 4 },
  formRow: { width: '100%', minHeight: 44, flexDirection: 'row', paddingHorizontal: 12, gap: 12 },
  formIcon: { width: 28, height: 28, alignItems: 'center', justifyContent: 'center' }, formLabel: { maxWidth: 78, flexShrink: 1 },
  formValue: { flex: 1, minWidth: 0, maxWidth: 154, marginLeft: 'auto', alignItems: 'flex-end' },
  menuRow: { width: '100%', minHeight: 44, flexDirection: 'row', paddingHorizontal: 16, gap: 16 },
  menuPressed: { backgroundColor: color.border }, menuIcon: { width: 27.993, height: 27.993, alignItems: 'center', justifyContent: 'center' },
  menuLabel: { ...typography.body13, fontSize: 14, lineHeight: 20, color: color.ink, includeFontPadding: false },
  badge: { minWidth: 26, height: 22, paddingHorizontal: 8, paddingVertical: 2, borderRadius: 999, backgroundColor: color.danger, alignItems: 'center', justifyContent: 'center' },
  headerSearch: { width: '100%', minWidth: 96, height: 44 },
  headerCapsule: { width: '100%', height: 28, paddingHorizontal: 12, borderRadius: 999, backgroundColor: color.white, flexDirection: 'row', alignItems: 'center', gap: 8 },
  bubbleSymbol: { position: 'absolute', left: 27.07, width: 23.077, height: 23.077 }, bubbleLabel: { position: 'absolute', left: 8, right: 8, alignItems: 'center' },
  search: { width: '100%', height: 44, justifyContent: 'center' },
  searchField: { height: 39, width: '100%', backgroundColor: color.white, borderRadius: 999, paddingLeft: 16, borderWidth: 1, borderColor: 'transparent', flexDirection: 'row', alignItems: 'center', gap: 9 },
  searchDark: { backgroundColor: color.dark }, focusedSearch: { borderColor: color.brand },
  searchInput: { ...typography.body13, minWidth: 0, flex: 1, height: 39, paddingTop: 0, paddingBottom: 0, paddingLeft: 0, paddingRight: 12, includeFontPadding: false },
  searchClear: { width: 44, height: 44, flexShrink: 0 },
  sheet: { width: '100%', minHeight: 335, backgroundColor: color.page, borderWidth: 1, borderColor: '#EED5BB', borderTopLeftRadius: 24, borderTopRightRadius: 24, paddingTop: 6, paddingHorizontal: 15, paddingBottom: 24, shadowColor: '#000000', shadowOffset: { width: 0, height: 1.5 }, shadowOpacity: 0.16, shadowRadius: 4 },
  sheetGlow: { position: 'absolute', top: 12, left: 0, right: 0, height: 67, backgroundColor: color.white, opacity: 0.5, borderRadius: 24 },
  sheetInnerEdge: { position: 'absolute', top: -1, left: 0, right: 1, bottom: 20, borderColor: color.white, borderWidth: 1, borderTopLeftRadius: 23, borderTopRightRadius: 23 },
  sheetStar: { position: 'absolute', left: 115, top: 29 }, sheetSmallStar: { position: 'absolute', left: 124, top: 39 },
  sheetHeader: { height: 44, flexDirection: 'row', alignItems: 'center' }, sheetCollapse: { width: 60, height: 44 },
  sheetCollapseCapsule: { width: 60, height: 28, borderWidth: 0.7, borderColor: color.send, backgroundColor: color.white, borderRadius: 999, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 4 },
  sheetCollapseIcon: { width: 12, height: 12, alignItems: 'center', justifyContent: 'center' }, sheetCollapseArrow: { transform: [{ rotate: '-90deg' }] },
  sheetDescription: { marginTop: 8, marginBottom: 10 },
  sheetEditor: { minHeight: 68, backgroundColor: color.white, borderWidth: 0.5, borderColor: color.subtle, borderRadius: 8, paddingHorizontal: 10, paddingTop: 10 },
  errorEditor: { borderColor: color.danger },
  sheetInput: { ...typography.body12, color: color.ink, minHeight: 24, width: '100%', padding: 0, includeFontPadding: false },
  sheetEditorFooter: { flexDirection: 'row', alignItems: 'center', gap: 8, minHeight: 44 }, sheetSetDefault: { minWidth: 80, minHeight: 44 },
  sheetSection: { marginTop: 10 }, quickOptions: { flexDirection: 'row', flexWrap: 'wrap', columnGap: 6, rowGap: 0 },
  quickOption: { minWidth: 44, minHeight: 44 }, defaultHeader: { flexDirection: 'row', alignItems: 'center' },
  editDefault: { width: 60, height: 44, flexDirection: 'row', gap: 6 },
});
