import React, { useState } from 'react';
import { Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { ProfileRules, TAG_CATEGORIES } from '../../biz/copy';
import { useBiz } from '../../theme';
import { look } from './design';

/*
 * 个性标签编辑卡,照线上小程序 subpackages/account/tags(screen.wxml / screen.wxss / screen.ts):
 * 说明 → 性别标签(可单独隐藏,不占名额) → 六类目录标签 → 自定义标签(最多 4 字) → 已选标签(右上角 × 移除) → 错误条。
 * 规则:共 10 个,前四类(性格、出行、口味、日常)合计最多 8 个;到上限的目录标签置灰不可点。
 * 尺寸按小程序 rpx / 2 换成 dp,浅色取小程序令牌原值,深色取 semantic。
 */
export function TagEditor({
  tags,
  onTags,
  genderLabel,
  genderHidden,
  onGenderHidden,
  error,
  onError,
  disabled = false,
}: {
  tags: string[];
  onTags: (next: string[]) => void;
  /** 「男生」「女生」;没填性别时为 null,不画性别标签段。 */
  genderLabel: string | null;
  genderHidden: boolean;
  onGenderHidden: (hidden: boolean) => void;
  error: string | null;
  onError: (e: string | null) => void;
  disabled?: boolean;
}) {
  const b = useBiz();
  const L = look(b);
  const R = ProfileRules;
  const [input, setInput] = useState('');
  const k = {
    card: L.card,
    border: L.dark ? L.cardBorder : '#EAEAEA',
    ink: L.ink,
    body: L.dark ? L.body : '#625F57',
    muted: L.dark ? L.muted : '#999999',
    accent: L.brand,
    wash: 'rgba(253,103,21,0.12)',
    soft: L.dark ? L.page : '#FFF0E7',
    danger: b.c.status.danger.onLight,
  };
  const canAdd = !disabled && R.customProblem(tags, input) === null;

  const toggle = (tag: string) => {
    if (disabled) {
      return;
    }
    const why = R.blocked(tags, tag);
    if (why) {
      onError(why);
      return;
    }
    onError(null);
    onTags(R.toggle(tags, tag));
  };
  const add = () => {
    if (disabled) {
      return;
    }
    const why = R.customProblem(tags, input);
    if (why) {
      onError(why);
      return;
    }
    onError(null);
    onTags(R.addTag(tags, input));
    setInput('');
  };

  const option = (
    key: string,
    label: string,
    selected: boolean,
    off: boolean,
    onPress: () => void,
    a11y: string,
  ) => (
    <Pressable
      key={key}
      testID={`tag-option-${key}`}
      accessibilityRole="checkbox"
      accessibilityState={{ checked: selected, disabled: off }}
      accessibilityLabel={a11y}
      disabled={off || disabled}
      onPress={onPress}
      style={({ pressed }) => [
        s.option,
        { backgroundColor: k.card, borderColor: k.border },
        selected && { backgroundColor: k.wash, borderColor: k.accent },
        off && { backgroundColor: k.soft, borderColor: k.border },
        pressed && s.pressed,
      ]}
    >
      <Text
        style={[
          s.t12m,
          { color: selected ? k.accent : off ? k.muted : k.body },
        ]}
      >
        {label}
      </Text>
    </Pressable>
  );

  return (
    <View
      testID="tag-editor"
      style={[s.card, { backgroundColor: k.card, borderColor: k.border }]}
    >
      <Text style={[s.title, { color: k.ink }]}>选择你的个性标签</Text>
      <Text style={[s.desc, { color: k.muted }]}>
        性别、年龄和所在城市由个人资料自动生成。性别标签可单独隐藏，不影响资料和实名认证。
      </Text>
      <Text style={[s.desc, { color: k.muted }]}>
        {`共可选择 ${R.TAGS_MAX} 个标签，前四类合计最多 ${R.PRESET_LIMITED_MAX} 个。`}
      </Text>

      {genderLabel ? (
        <View style={s.category}>
          <Text style={[s.title, s.categoryTitle, { color: k.ink }]}>
            性别标签（不占自选名额）
          </Text>
          <View style={s.grid}>
            {option(
              'gender',
              `${genderLabel} · ${genderHidden ? '恢复显示' : '隐藏'}`,
              !genderHidden,
              false,
              () => {
                onError(null);
                onGenderHidden(!genderHidden);
              },
              `${genderLabel}，${
                genderHidden ? '已隐藏，点击恢复显示' : '已显示，点击隐藏'
              }`,
            )}
          </View>
        </View>
      ) : null}

      {TAG_CATEGORIES.map(c => (
        <View key={c.id} style={s.category}>
          <Text style={[s.title, s.categoryTitle, { color: k.ink }]}>
            {c.title}
          </Text>
          <View style={s.grid}>
            {c.labels.map(t => {
              const selected = tags.includes(t);
              const why = R.blocked(tags, t);
              return option(
                t,
                t,
                selected,
                !!why,
                () => toggle(t),
                `${t}，${
                  selected ? '已选择，点击取消' : why ?? '未选择，点击选择'
                }`,
              );
            })}
          </View>
        </View>
      ))}

      <View style={s.category}>
        <Text style={[s.t12m, s.lh16, { color: k.body }]}>
          {`自定义标签（最多 ${R.CUSTOM_TAG_MAX} 字）`}
        </Text>
        <View style={s.controls}>
          <TextInput
            testID="edit-new-tag"
            value={input}
            onChangeText={v => {
              setInput(v);
              onError(null);
            }}
            onSubmitEditing={add}
            returnKeyType="done"
            maxLength={R.CUSTOM_TAG_MAX * 2}
            placeholder="输入标签"
            placeholderTextColor={k.muted}
            selectionColor={k.accent}
            accessibilityLabel="自定义标签，最多四个字"
            style={[
              s.input,
              { color: k.ink, backgroundColor: k.card, borderColor: k.border },
            ]}
          />
          <Pressable
            testID="edit-add-tag"
            accessibilityRole="button"
            accessibilityLabel="添加"
            disabled={!canAdd}
            onPress={add}
            style={({ pressed }) => [
              s.add,
              { backgroundColor: k.wash },
              !canAdd && s.dim,
              pressed && s.pressed,
            ]}
          >
            <Text style={[s.t14m, { color: k.accent }]}>添加</Text>
          </Pressable>
        </View>
      </View>

      <View style={s.category} accessibilityLiveRegion="polite">
        <Text style={[s.t12m, s.lh16, { color: k.body }]}>
          {`已选标签 ${tags.length}/${R.TAGS_MAX}`}
        </Text>
        {tags.length ? (
          <View style={[s.grid, s.selectedList]}>
            {tags.map(t => (
              <View
                key={t}
                style={[s.selected, { backgroundColor: k.soft }]}
                testID={`selected-tag-${t}`}
              >
                <Text numberOfLines={1} style={[s.t12m, { color: k.ink }]}>
                  {t}
                </Text>
                <Pressable
                  testID={`edit-tag-${t}`}
                  accessibilityRole="button"
                  accessibilityLabel={`移除标签 ${t}`}
                  disabled={disabled}
                  hitSlop={8}
                  onPress={() => {
                    onError(null);
                    onTags(tags.filter(x => x !== t));
                  }}
                  style={[s.remove, { backgroundColor: k.body }]}
                >
                  <Text style={s.removeText}>×</Text>
                </Pressable>
              </View>
            ))}
          </View>
        ) : (
          <Text style={[s.t12, s.lh16, s.empty, { color: k.muted }]}>
            从上方选择标签，或添加自定义标签
          </Text>
        )}
      </View>

      {error ? (
        <View
          testID="edit-problem"
          accessibilityRole="alert"
          style={[s.error, { borderColor: k.danger }]}
        >
          <Text style={[s.t12m, s.lh16, { color: k.danger }]}>{error}</Text>
        </View>
      ) : null}
    </View>
  );
}

const s = StyleSheet.create({
  card: { padding: 12, borderWidth: 0.5, borderRadius: 16 },
  title: { fontSize: 14, lineHeight: 16 * 1.25, fontWeight: '600' },
  desc: { fontSize: 12, lineHeight: 18, marginTop: 4 },
  category: { marginTop: 16 },
  categoryTitle: { marginBottom: 8 },
  grid: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  option: {
    minHeight: 40,
    paddingHorizontal: 12,
    borderWidth: 0.5,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  pressed: { opacity: 0.66 },
  dim: { opacity: 0.56 },
  t12: { fontSize: 12 },
  t12m: { fontSize: 12, fontWeight: '500' },
  t14m: { fontSize: 14, fontWeight: '500' },
  lh16: { lineHeight: 16 },
  controls: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    marginTop: 8,
  },
  input: {
    flex: 1,
    minWidth: 0,
    minHeight: 44,
    paddingHorizontal: 12,
    fontSize: 14,
    borderWidth: 0.5,
    borderRadius: 12,
  },
  add: {
    width: 64,
    minHeight: 44,
    borderRadius: 12,
    alignItems: 'center',
    justifyContent: 'center',
  },
  selectedList: { marginTop: 12 },
  selected: {
    minHeight: 40,
    paddingHorizontal: 12,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  remove: {
    position: 'absolute',
    top: -8,
    right: -8,
    width: 16,
    height: 16,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
  removeText: {
    color: '#FFFFFF',
    fontSize: 12,
    lineHeight: 14,
    fontWeight: '500',
  },
  empty: { marginTop: 8 },
  error: {
    marginTop: 12,
    paddingVertical: 8,
    paddingHorizontal: 12,
    borderWidth: 0.5,
    borderRadius: 12,
    backgroundColor: 'rgba(214,64,52,0.08)',
  },
});
