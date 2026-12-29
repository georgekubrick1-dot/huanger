import React, { useEffect, useMemo, useState } from 'react';
import {
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
} from 'react-native';
import { bizApi, errorText } from '../../api';
import type { RegionNode, UserInfo } from '../../api';
import { useBiz } from '../../theme';
import { Spinner, XhBottomSheet, XhButton, toast } from '../../ui';
import { look } from './design';

/*
 * 编辑资料「基本信息」三项的选择弹层(性别 / 生日 / 地区),走 PATCH /account/me:
 * gender: MALE | FEMALE | null;birthday: YYYY-MM-DD | null;region: {type:'MAINLAND',code} | {type:'OVERSEAS',countryName} | null。
 * 地区树来自 GET /v1/regions(后端 regions 只读副本);只选到市(省 → 市两级,不选区县):
 * 港澳台、没有下级的省直接选省;直辖市只有一个“城区”市级节点,点省即选它。
 */

export type BasicField = 'gender' | 'birthday' | 'region';

export const genderText = (g: UserInfo['gender']): string =>
  g === 'MALE' ? '男' : g === 'FEMALE' ? '女' : '';

export function basicValue(u: UserInfo, f: BasicField): string {
  if (f === 'gender') {
    return genderText(u.gender);
  }
  if (f === 'birthday') {
    return u.birthday ?? (u.birthDecade ? `${u.birthDecade} 后` : '');
  }
  return u.region?.text ?? '';
}

type Patch = Parameters<typeof bizApi.updateProfile>[0];

export function BasicInfoSheet({
  field,
  user,
  onClose,
  onSaved,
}: {
  field: BasicField | null;
  user: UserInfo;
  onClose: () => void;
  onSaved: (u: UserInfo) => void;
}) {
  const [saving, setSaving] = useState(false);
  const save = async (p: Patch) => {
    if (saving) {
      return;
    }
    setSaving(true);
    try {
      onSaved(await bizApi.updateProfile(p));
      toast('资料已保存');
      onClose();
    } catch (e) {
      toast(errorText(e));
    } finally {
      setSaving(false);
    }
  };
  const title =
    field === 'gender' ? '性别' : field === 'birthday' ? '生日' : '地区';
  return (
    <XhBottomSheet
      open={field !== null}
      onClose={onClose}
      title={title}
      testID={`basic-${field ?? 'none'}`}
    >
      {field === 'gender' ? (
        <GenderPicker user={user} saving={saving} onSave={save} />
      ) : null}
      {field === 'birthday' ? (
        <BirthdayPicker user={user} saving={saving} onSave={save} />
      ) : null}
      {field === 'region' ? (
        <RegionPicker user={user} saving={saving} onSave={save} />
      ) : null}
    </XhBottomSheet>
  );
}

type PickerProps = {
  user: UserInfo;
  saving: boolean;
  onSave: (p: Patch) => void;
};

function Option({
  label,
  selected,
  onPress,
  testID,
  disabled,
}: {
  label: string;
  selected: boolean;
  onPress: () => void;
  testID?: string;
  disabled?: boolean;
}) {
  const L = look(useBiz());
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityState={{ selected, disabled: !!disabled }}
      disabled={disabled}
      onPress={onPress}
      style={[
        styles.option,
        {
          borderColor: selected ? L.brand : L.cardBorder,
          backgroundColor: L.card,
        },
      ]}
    >
      <Text
        numberOfLines={1}
        style={[styles.optionText, { color: selected ? L.brand : L.ink }]}
      >
        {label}
      </Text>
    </Pressable>
  );
}

function GenderPicker({ user, saving, onSave }: PickerProps) {
  return (
    <View style={styles.gap}>
      {(
        [
          ['MALE', '男'],
          ['FEMALE', '女'],
        ] as const
      ).map(([v, label]) => (
        <Option
          key={v}
          testID={`gender-${v}`}
          label={label}
          selected={user.gender === v}
          disabled={saving}
          onPress={() => onSave({ gender: v })}
        />
      ))}
      {user.gender ? (
        <XhButton
          variant="text"
          label="清空"
          disabled={saving}
          onPress={() => onSave({ gender: null })}
        />
      ) : null}
    </View>
  );
}

const pad = (n: number) => String(n).padStart(2, '0');
const daysIn = (y: number, m: number) => new Date(y, m, 0).getDate();

/** 一列可滚动的选项(年 / 月 / 日)。 */
function Column({
  items,
  value,
  onPick,
  suffix,
  testID,
}: {
  items: number[];
  value: number;
  onPick: (v: number) => void;
  suffix: string;
  testID: string;
}) {
  const L = look(useBiz());
  const index = Math.max(0, items.indexOf(value));
  return (
    <ScrollView
      testID={testID}
      style={styles.column}
      nestedScrollEnabled
      contentOffset={{ x: 0, y: Math.max(0, (index - 2) * ROW) }}
    >
      {items.map(v => (
        <Pressable
          key={v}
          accessibilityRole="button"
          accessibilityState={{ selected: v === value }}
          onPress={() => onPick(v)}
          style={[styles.cell, v === value && { backgroundColor: L.waveBack }]}
        >
          <Text
            style={[
              styles.optionText,
              { color: v === value ? L.brand : L.ink },
            ]}
          >
            {`${v}${suffix}`}
          </Text>
        </Pressable>
      ))}
    </ScrollView>
  );
}

const ROW = 40;

function BirthdayPicker({ user, saving, onSave }: PickerProps) {
  const today = new Date();
  const thisYear = today.getFullYear();
  const init = /^(\d{4})-(\d{2})-(\d{2})$/.exec(user.birthday ?? '');
  const [y, setY] = useState(init ? Number(init[1]) : 2000);
  const [m, setM] = useState(init ? Number(init[2]) : 1);
  const [d, setD] = useState(init ? Number(init[3]) : 1);
  const years = useMemo(() => {
    const out: number[] = [];
    for (let i = thisYear; i >= 1900; i--) {
      out.push(i);
    }
    return out;
  }, [thisYear]);
  const maxMonth = y === thisYear ? today.getMonth() + 1 : 12;
  const maxDay =
    y === thisYear && m === today.getMonth() + 1
      ? today.getDate()
      : daysIn(y, m);
  const month = Math.min(m, maxMonth);
  const day = Math.min(d, maxDay);
  const range = (n: number) => Array.from({ length: n }, (_, i) => i + 1);
  return (
    <View style={styles.gap}>
      <View style={styles.columns}>
        <Column
          testID="birthday-year"
          items={years}
          value={y}
          onPick={setY}
          suffix="年"
        />
        <Column
          testID="birthday-month"
          items={range(maxMonth)}
          value={month}
          onPick={setM}
          suffix="月"
        />
        <Column
          testID="birthday-day"
          items={range(maxDay)}
          value={day}
          onPick={setD}
          suffix="日"
        />
      </View>
      <XhButton
        testID="birthday-save"
        label={saving ? '保存中' : '保存'}
        busy={saving}
        fullWidth
        onPress={() => onSave({ birthday: `${y}-${pad(month)}-${pad(day)}` })}
      />
      {user.birthday ? (
        <XhButton
          variant="text"
          label="清空"
          disabled={saving}
          onPress={() => onSave({ birthday: null })}
        />
      ) : null}
    </View>
  );
}

/** 港澳台:只选到省(后端 kind sar / taiwan),不往下列区。 */
const PROVINCE_ONLY = new Set(['810000', '820000', '710000']);

function RegionPicker({ user, saving, onSave }: PickerProps) {
  const L = look(useBiz());
  const [tree, setTree] = useState<RegionNode[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [path, setPath] = useState<RegionNode[]>([]);
  const [overseas, setOverseas] = useState(false);
  const [country, setCountry] = useState(user.region?.countryName ?? '');

  useEffect(() => {
    let live = true;
    bizApi
      .regions()
      .then(t => live && setTree(t))
      .catch(e => live && setError(errorText(e)));
    return () => {
      live = false;
    };
  }, []);

  if (overseas) {
    return (
      <View style={styles.gap}>
        <TextInput
          testID="region-country"
          value={country}
          onChangeText={setCountry}
          placeholder="国家或地区(可不填)"
          placeholderTextColor={L.muted}
          maxLength={40}
          style={[
            styles.input,
            {
              color: L.ink,
              borderColor: L.cardBorder,
              backgroundColor: L.card,
            },
          ]}
        />
        <XhButton
          testID="region-overseas-save"
          label={saving ? '保存中' : '保存'}
          busy={saving}
          fullWidth
          onPress={() =>
            onSave({
              region: { type: 'OVERSEAS', countryName: country.trim() || null },
            })
          }
        />
        <XhButton
          variant="text"
          label="返回国内"
          onPress={() => setOverseas(false)}
        />
      </View>
    );
  }

  if (error) {
    return (
      <View style={styles.gap}>
        <Text style={[styles.optionText, { color: L.muted }]}>
          {`地区数据暂时取不到:${error}`}
        </Text>
        <XhButton
          variant="text"
          label="选海外"
          onPress={() => setOverseas(true)}
        />
      </View>
    );
  }
  if (!tree) {
    return <Spinner />;
  }
  if (!tree.length) {
    return (
      <View style={styles.gap}>
        <Text style={[styles.optionText, { color: L.muted }]}>
          国内地区数据还没同步,暂时只能选海外
        </Text>
        <XhButton
          variant="text"
          label="选海外"
          onPress={() => setOverseas(true)}
        />
      </View>
    );
  }

  // 只到市:第一层省,第二层市,点市直接保存
  const current = path.length ? path[path.length - 1] : undefined;
  const level = current ? current.children : tree;
  const save = (code: string) => onSave({ region: { type: 'MAINLAND', code } });
  const pick = (n: RegionNode) => {
    if (current) {
      save(n.code);
    } else if (PROVINCE_ONLY.has(n.code) || !n.children.length) {
      save(n.code);
    } else if (n.children[0] && n.children.every(c => c.name === n.name)) {
      // 直辖市:北京市 > 北京城区、重庆城区 / 郊县都显示为直辖市名,一步选上
      save(n.children[0].code);
    } else {
      setPath([n]);
    }
  };
  /** 已选的地区(可能是旧数据里的区县)落在哪个省 / 市上:按编号前缀高亮。 */
  const mine = user.region?.code ?? '';
  const selected = (n: RegionNode) =>
    !!mine &&
    (current
      ? mine.slice(0, 4) === n.code.slice(0, 4)
      : mine.slice(0, 2) === n.code.slice(0, 2));

  return (
    <View style={styles.gap}>
      <Text style={[styles.optionText, { color: L.muted }]}>
        {current ? `${current.name} / 选择城市` : '选择省份'}
      </Text>
      {path.length ? (
        <View style={styles.row}>
          <XhButton
            variant="text"
            label="上一级"
            onPress={() => setPath(path.slice(0, -1))}
          />
        </View>
      ) : (
        <View style={styles.row}>
          <XhButton
            variant="text"
            label="海外"
            onPress={() => setOverseas(true)}
          />
          {user.region ? (
            <XhButton
              variant="text"
              label="清空"
              disabled={saving}
              onPress={() => onSave({ region: null })}
            />
          ) : null}
        </View>
      )}
      {level.map(n => (
        <Option
          key={n.code}
          testID={`region-${n.code}`}
          label={n.name}
          selected={selected(n)}
          disabled={saving}
          onPress={() => pick(n)}
        />
      ))}
    </View>
  );
}

const styles = StyleSheet.create({
  gap: { gap: 10 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  option: {
    height: 44,
    borderRadius: 12,
    borderWidth: 1,
    justifyContent: 'center',
    paddingHorizontal: 16,
  },
  optionText: { fontSize: 14, lineHeight: 20 },
  columns: { flexDirection: 'row', height: ROW * 5, gap: 8 },
  column: { flex: 1 },
  cell: {
    height: ROW,
    alignItems: 'center',
    justifyContent: 'center',
    borderRadius: 8,
  },
  input: {
    height: 44,
    borderWidth: 0.5,
    borderRadius: 12,
    paddingHorizontal: 16,
    fontSize: 15,
  },
});
