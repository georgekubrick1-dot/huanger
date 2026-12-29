import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
  useWindowDimensions,
} from 'react-native';
import Svg, { Path } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  Button,
  NavigationButton,
} from '../../../vendor/xianhuang/design-rn/src';
import { bizApi, errorText, ME, useLoadable } from '../../api';
import type { UserInfo } from '../../api';
import { ProfileRules } from '../../biz/copy';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import {
  LoadableView,
  NetImage,
  Spinner,
  XhBackButton,
  toast,
  useKeyboardTop,
} from '../../ui';
import {
  DefaultAvatar,
  GlassPill,
  Hairline,
  WhiteNavIcon,
  XFormRow,
  look,
  EDIT_DARK,
} from './design';
import type { Look } from './design';
import { TagEditor } from './TagEditor';
import { BasicInfoSheet, basicValue } from './BasicInfo';
import type { BasicField } from './BasicInfo';
import { pickPicture, uploadPicked } from './upload';

type Field = 'name' | 'tags' | 'bio';

/** 主页完整度的八项(小程序 completenessOf 去掉照片墙,产品已不做照片墙)。 */
export function completeness(u: {
  avatarUrl: string | null;
  coverUrl?: string | null;
  displayName: string;
  signature: string | null;
  tags: string[];
  gender?: string | null;
  birthday?: string | null;
  birthDecade?: string | null;
  region?: unknown;
}): { done: number; total: number } {
  const items = [
    !!u.avatarUrl,
    !!u.displayName.trim(),
    !!u.signature?.trim(),
    !!u.gender,
    !!(u.birthday || u.birthDecade),
    !!u.region,
    u.tags.length > 0,
    !!u.coverUrl, // 封面
  ];
  return { done: items.filter(Boolean).length, total: items.length };
}

/** 保存前核对一个字段:不合规返回给用户看的一句(昵称为空用原型的「请填一个昵称」)。 */
export function fieldProblem(
  field: Field,
  value: { name: string; bio: string; tags: string[] },
): string | null {
  if (field === 'name' && !value.name.trim()) {
    return '请填一个昵称';
  }
  return ProfileRules.problem(
    field === 'name' ? value.name : 'x',
    field === 'bio' ? value.bio : '',
    field === 'tags' ? value.tags : [],
  );
}

/*
 * 编辑资料(登记名 XhEditProfile),最终版照 Figma 定稿「编辑资料」(DQraXcxb3jE2SSWiaMJLzy 983:2624),
 * 小程序 subpackages/account/edit 是还原起点(规格表 analysis/spec-edit-profile.md):
 * 顶上 240 高深色封面(有自己的封面就铺上;更换封面:选图→传 PROFILE_COVER→PATCH coverMediaId)、顶栏居中的预览主页(去自己的用户主页)、103 白圈头像点了换头像(选图→上传→保存);
 * 主页完整度卡;FormRow 昵称 / 个性标签 / 个性签名,点进去是单项编辑(输入框 + 底部「保存资料」);
 * 「基本信息」性别 / 生日 / 地区点了弹底部选择层(BasicInfo.tsx),保存走 PATCH /account/me。
 */
export function EditProfilePage() {
  const me = useLoadable(() => bizApi.myProfile(), [], {
    key: 'my-profile',
    persist: true,
  });
  const [field, setField] = useState<Field | null>(null);
  if (me.value.kind !== 'ready') {
    return (
      <Frame>
        <LoadableView value={me.value} onRetry={me.reload}>
          {() => null}
        </LoadableView>
      </Frame>
    );
  }
  const u = me.value.value;
  return field ? (
    <FieldEditor
      user={u}
      field={field}
      onDone={next => {
        if (next) {
          me.set({ kind: 'ready', value: next });
        }
        setField(null);
      }}
    />
  ) : (
    <Overview
      user={u}
      onField={setField}
      onAvatar={next => me.set({ kind: 'ready', value: next })}
    />
  );
}

function Frame({ children }: { children: React.ReactNode }) {
  const L = look(useBiz());
  const insets = useSafeAreaInsets();
  return (
    <View
      testID="edit-profile"
      style={[styles.fill, { backgroundColor: L.page }]}
    >
      <View style={[styles.frameTop, { paddingTop: insets.top }]}>
        <XhBackButton />
      </View>
      {children}
    </View>
  );
}

function Overview({
  user,
  onField,
  onAvatar,
}: {
  user: UserInfo;
  onField: (f: Field) => void;
  onAvatar: (u: UserInfo) => void;
}) {
  const b = useBiz();
  const L = look(b);
  // 深色照「编辑资料 · 深色」稿;浅色维持原样
  const cardBg = L.dark ? EDIT_DARK.card : L.card;
  const sub = L.dark ? EDIT_DARK.sub : L.muted;
  const insets = useSafeAreaInsets();
  const { width } = useWindowDimensions();
  const [uploading, setUploading] = useState(false);
  const [coverUploading, setCoverUploading] = useState(false);
  const [basic, setBasic] = useState<BasicField | null>(null);
  const { done, total } = completeness(user);

  const changeAvatar = async () => {
    if (uploading) {
      return;
    }
    let uri: string | null;
    try {
      uri = await pickPicture();
    } catch (e) {
      toast(errorText(e));
      return;
    }
    if (!uri) {
      return;
    }
    setUploading(true);
    try {
      const id = await uploadPicked(uri, 'AVATAR');
      onAvatar(await bizApi.updateProfile({ avatarMediaId: id }));
      toast('头像已更新');
    } catch (e) {
      toast(errorText(e));
    } finally {
      setUploading(false);
    }
  };

  const changeCover = async () => {
    if (coverUploading) {
      return;
    }
    let uri: string | null;
    try {
      uri = await pickPicture();
    } catch (e) {
      toast(errorText(e));
      return;
    }
    if (!uri) {
      return;
    }
    setCoverUploading(true);
    try {
      const id = await uploadPicked(uri, 'PROFILE_COVER');
      onAvatar(await bizApi.updateProfile({ coverMediaId: id }));
      toast('封面已更新');
    } catch (e) {
      toast(errorText(e));
    } finally {
      setCoverUploading(false);
    }
  };

  const k = width / 375;
  return (
    <View
      testID="edit-profile"
      style={[styles.fill, { backgroundColor: L.page }]}
    >
      <ScrollView style={styles.fill} bounces={false}>
        <View
          style={[styles.cover, L.dark && { backgroundColor: EDIT_DARK.cover }]}
          testID="edit-cover-area"
        >
          {user.coverUrl ? (
            <NetImage
              testID="edit-cover-image"
              url={user.coverUrl}
              style={StyleSheet.absoluteFill}
            />
          ) : null}
          <Pressable
            testID="edit-cover"
            accessibilityRole="button"
            accessibilityLabel="更换封面"
            onPress={changeCover}
            style={styles.coverAction}
          >
            <CameraPlus />
            <Text style={styles.coverText}>
              {coverUploading ? '上传中…' : '更换封面'}
            </Text>
          </Pressable>
        </View>
        <View style={[styles.avatarBox, { left: 136.2 * k }]}>
          <Pressable
            testID="edit-avatar"
            accessibilityRole="button"
            accessibilityLabel="更换头像"
            onPress={changeAvatar}
            style={styles.avatarRing}
          >
            <View style={styles.avatar}>
              <DefaultAvatar size={97} seed={user.accountId} />
              {user.avatarUrl ? (
                <NetImage
                  url={user.avatarUrl}
                  radius={48.5}
                  style={StyleSheet.absoluteFill}
                />
              ) : null}
              <View style={[StyleSheet.absoluteFill, styles.avatarShade]}>
                <Camera />
                <Text style={styles.avatarText}>更换头像</Text>
              </View>
            </View>
          </Pressable>
          <View pointerEvents="none" style={styles.accent}>
            <Svg width={20} height={31} viewBox="0 0 20 31">
              <Path
                d="M3 15L11 1M9 20L19 14M11 26L12 29"
                strokeWidth={3.5}
                strokeLinecap="round"
                stroke="#FD6715"
                fill="none"
              />
            </Svg>
          </View>
        </View>
        <View testID="edit-body" style={styles.body}>
          <View
            testID="edit-completeness"
            style={[styles.card, styles.complete, { backgroundColor: cardBg }]}
          >
            <View style={styles.row}>
              <Text style={[styles.title16, styles.fill, { color: L.ink }]}>
                主页完整度
              </Text>
              <Text style={[styles.t13, { color: sub }]}>
                {`${done}/${total}`}
              </Text>
            </View>
            <View
              style={[
                styles.track,
                { backgroundColor: L.dark ? EDIT_DARK.track : L.waveBack },
              ]}
            >
              <View
                style={[
                  styles.progress,
                  {
                    width: `${(done / total) * 100}%`,
                    backgroundColor: L.brand,
                  },
                ]}
              />
            </View>
            <Text style={[styles.t10, styles.center, { color: sub }]}>
              完善更多信息，让更多同好发现你～
            </Text>
          </View>
          <Group L={L}>
            <XFormRow
              testID="edit-row-name"
              fieldId="name"
              label="昵称"
              icon="profile-pencil"
              value={user.displayName}
              onPress={() => onField('name')}
            />
            {L.dark ? null : <Hairline left={14} />}
            <XFormRow
              testID="edit-row-tags"
              fieldId="tags"
              label="个性标签"
              icon="profile-tag"
              value={user.tags.length ? `${user.tags.length} 个` : ''}
              onPress={() => onField('tags')}
            />
            {L.dark ? null : <Hairline left={14} />}
            <XFormRow
              testID="edit-row-bio"
              fieldId="bio"
              label="个性签名"
              icon="profile-signature"
              value={user.signature?.trim() || ''}
              placeholder="一句话介绍自己"
              onPress={() => onField('bio')}
            />
          </Group>
          <View style={styles.sectionHead}>
            <View style={[styles.bar, { backgroundColor: L.brand }]} />
            <Text style={[styles.title16, { color: L.ink }]}>基本信息</Text>
            <View style={styles.fill} />
            <Text style={[styles.t10, { color: sub }]}>
              完善信息，遇见更多有趣的人
            </Text>
          </View>
          <Group L={L}>
            {(
              [
                ['gender', '性别', 'profile-gender'],
                ['birthday', '生日', 'profile-birthday'],
                ['region', '地区', 'profile-location'],
              ] as const
            ).map(([id, label, icon], i) => (
              <React.Fragment key={id}>
                {i && !L.dark ? <Hairline left={14} /> : null}
                <XFormRow
                  testID={`edit-row-${id}`}
                  fieldId={id}
                  label={label}
                  icon={icon}
                  value={basicValue(user, id) || ''}
                  placeholder="未填写"
                  onPress={() => setBasic(id)}
                />
              </React.Fragment>
            ))}
          </Group>
        </View>
        <View style={{ height: 32 + insets.bottom }} />
      </ScrollView>
      <BasicInfoSheet
        field={basic}
        user={user}
        onClose={() => setBasic(null)}
        onSaved={onAvatar}
      />
      <View testID="edit-top-bar" style={[styles.top, { top: insets.top }]}>
        {/* 预览主页在整条顶栏水平居中,不受返回键宽度影响(同 ProfileTopBar 的居中层) */}
        <View
          testID="edit-top-bar-center"
          pointerEvents="box-none"
          style={styles.topCenter}
        >
          {/* 深浅色都用原来的透明玻璃胶囊(用户定:不照深色稿改成白底) */}
          <GlassPill
            label="预览主页"
            width={96}
            height={28}
            touchWidth={112}
            icon={<WhiteNavIcon name="preview" />}
            onPress={() => nav.open(bizPage.user(ME))}
          />
        </View>
        <NavigationButton label="返回" icon="back" onPress={nav.back} />
      </View>
      {/* 换头像/换封面上传中:圈圈放屏幕正中,不挤在按钮里;盖一层透明拦截,上传完前不让再点 */}
      {uploading || coverUploading ? (
        <View testID="edit-uploading" style={styles.uploading}>
          <Spinner />
        </View>
      ) : null}
    </View>
  );
}

function Group({ L, children }: { L: Look; children: React.ReactNode }) {
  return (
    <View
      style={[
        styles.card,
        styles.group,
        L.dark
          ? [styles.groupDark, { backgroundColor: EDIT_DARK.card }]
          : { backgroundColor: L.card, borderColor: L.cardBorder },
      ]}
    >
      {children}
    </View>
  );
}

const FIELD_TITLE: Record<Field, string> = {
  name: '昵称',
  tags: '个性标签',
  bio: '个性签名',
};

/** 单项编辑(小程序 edit?field=…):输入卡、说明与字数、底部「保存资料」。只提交这一项。 */
function FieldEditor({
  user,
  field,
  onDone,
}: {
  user: UserInfo;
  field: Field;
  onDone: (next: UserInfo | null) => void;
}) {
  const b = useBiz();
  const L = look(b);
  const insets = useSafeAreaInsets();
  const R = ProfileRules;
  const [name, setName] = useState(user.displayName);
  const [bio, setBio] = useState(user.signature ?? '');
  const [tags, setTags] = useState(user.tags);
  const [genderHidden, setGenderHidden] = useState(user.genderTagHidden);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const value = useMemo(() => ({ name, bio, tags }), [name, bio, tags]);
  // 页面铺满屏幕(透明状态栏,从 y=0 开始):被键盘盖住的高度垫在保存栏下面,保存栏和可滚区域整体让到键盘上方。
  // 系统已把窗口缩到键盘上方时根视图底边就是键盘顶边,算出来是 0,不重复让。
  const keyboardTop = useKeyboardTop();
  const [rootHeight, setRootHeight] = useState(0);
  const keyboard =
    keyboardTop === null ? 0 : Math.max(0, rootHeight - keyboardTop);
  const scroll = useRef<ScrollView>(null);
  const content = useRef<View>(null);
  const offset = useRef(0);
  const [viewport, setViewport] = useState(0);
  // 键盘弹起、可视区变矮后,把正在输入的框(如个性标签里的自定义输入框)滚到可视区内。
  useEffect(() => {
    const focused = TextInput.State.currentlyFocusedInput();
    if (keyboardTop === null || !viewport || !focused || !content.current) {
      return;
    }
    focused.measureLayout(content.current, (_x, y, _w, h) => {
      const top = y - 8;
      const bottom = y + h + 16 - viewport;
      const next =
        top < offset.current
          ? top
          : bottom > offset.current
          ? bottom
          : offset.current;
      if (next !== offset.current) {
        scroll.current?.scrollTo({ y: Math.max(0, next), animated: true });
      }
    });
  }, [keyboardTop, viewport]);

  const save = async () => {
    const p = fieldProblem(field, value);
    if (p) {
      setError(p);
      return;
    }
    if (saving) {
      return;
    }
    setSaving(true);
    try {
      const next = await bizApi.updateProfile(
        field === 'name'
          ? { displayName: name.trim() }
          : field === 'bio'
          ? { signature: bio.trim() }
          : {
              tags,
              ...(genderHidden !== user.genderTagHidden
                ? { genderTagHidden: genderHidden }
                : {}),
            },
      );
      toast('资料已保存');
      onDone(next);
    } catch (e) {
      setError(errorText(e));
      setSaving(false);
    }
  };

  const input = (
    v: string,
    set: (s: string) => void,
    max: number,
    placeholder: string,
  ) => (
    <TextInput
      testID={`edit-${field}`}
      value={v}
      onChangeText={t => {
        set(t);
        setError(null);
      }}
      placeholder={placeholder}
      placeholderTextColor={L.muted}
      selectionColor={L.brand}
      maxLength={max}
      autoFocus
      style={[
        styles.input,
        { color: L.ink, backgroundColor: L.card, borderColor: L.cardBorder },
      ]}
    />
  );

  return (
    <View
      testID="edit-profile"
      style={[styles.fill, { backgroundColor: L.page }]}
      onLayout={e => setRootHeight(e.nativeEvent.layout.height)}
    >
      <View style={[styles.editorTop, { paddingTop: insets.top }]}>
        <XhBackButton onPress={() => onDone(null)} />
        <Text style={[styles.title16, styles.editorTitle, { color: L.ink }]}>
          {field === 'tags' ? '' : FIELD_TITLE[field]}
        </Text>
        <View style={styles.slot} />
      </View>
      <ScrollView
        ref={scroll}
        testID="edit-scroll"
        style={styles.fill}
        keyboardShouldPersistTaps="handled"
        scrollEventThrottle={16}
        onScroll={e => {
          offset.current = e.nativeEvent.contentOffset.y;
        }}
        onLayout={e => setViewport(e.nativeEvent.layout.height)}
      >
        <View ref={content} collapsable={false} style={styles.editor}>
          {field === 'name'
            ? input(name, setName, R.NAME_MAX, '请输入昵称')
            : null}
          {field === 'bio'
            ? input(bio, setBio, R.SIGNATURE_MAX, '用一句话介绍自己')
            : null}
          {field !== 'tags' ? (
            <View style={styles.help}>
              <Text style={[styles.t12, styles.fill, { color: L.muted }]}>
                {field === 'name'
                  ? '支持中英文、数字、_、·'
                  : '说说你的旅行偏好和个性'}
              </Text>
              <Text style={[styles.t12, { color: L.muted }]}>
                {`${R.len(field === 'name' ? name : bio)}/${
                  field === 'name' ? R.NAME_MAX : R.SIGNATURE_MAX
                }`}
              </Text>
            </View>
          ) : (
            <TagEditor
              tags={tags}
              onTags={setTags}
              genderLabel={
                user.gender === 'MALE'
                  ? '男生'
                  : user.gender === 'FEMALE'
                  ? '女生'
                  : null
              }
              genderHidden={genderHidden}
              onGenderHidden={setGenderHidden}
              error={error}
              onError={setError}
              disabled={saving}
            />
          )}
          {field === 'name' ? (
            <Text style={[styles.t12, styles.helpDetail, { color: L.muted }]}>
              不支持空格、Emoji 和其他特殊符号
            </Text>
          ) : null}
          {error && field !== 'tags' ? (
            <Text
              testID="edit-problem"
              style={[
                styles.t12,
                styles.error,
                { color: b.c.status.danger.onLight },
              ]}
            >
              {error}
            </Text>
          ) : null}
        </View>
      </ScrollView>
      <View
        testID="edit-save-bar"
        style={[
          styles.saveBar,
          { paddingBottom: 8 + (keyboard > 0 ? keyboard : insets.bottom) },
        ]}
      >
        <Button
          label={saving ? '保存中' : field === 'tags' ? '保存' : '保存资料'}
          state={saving ? 'loading' : 'default'}
          onPress={save}
        />
      </View>
    </View>
  );
}

function Camera() {
  return (
    <Svg width={24} height={24} viewBox="0 0 24 24">
      <Path
        d="M4 6H7L9 3H15L17 6H20C22 6 23 7 23 9V19C23 21 22 22 20 22H4C2 22 1 21 1 19V9C1 7 2 6 4 6ZM12 7.5C10.4087 7.5 8.88258 8.13214 7.75736 9.25736C6.63214 10.3826 6 11.9087 6 13.5C6 15.0913 6.63214 16.6174 7.75736 17.7426C8.88258 18.8679 10.4087 19.5 12 19.5C13.5913 19.5 15.1174 18.8679 16.2426 17.7426C17.3679 16.6174 18 15.0913 18 13.5C18 11.9087 17.3679 10.3826 16.2426 9.25736C15.1174 8.13214 13.5913 7.5 12 7.5Z"
        fillRule="evenodd"
        fill="#FFFFFF"
      />
      <Path
        d="M12 17.3C14.0987 17.3 15.8 15.5987 15.8 13.5C15.8 11.4013 14.0987 9.7 12 9.7C9.90133 9.7 8.20001 11.4013 8.20001 13.5C8.20001 15.5987 9.90133 17.3 12 17.3Z"
        fill="#FFFFFF"
      />
    </Svg>
  );
}

function CameraPlus() {
  return (
    <Svg width={16} height={16} viewBox="0 0 16 16" fill="none">
      <Path
        d="M1.84616 4.30769H4.3077L5.53847 2.46154H9.84616L11.0769 4.30769H12.9231V13.5385H1.84616V4.30769Z"
        strokeWidth={1.10769}
        strokeLinecap="round"
        strokeLinejoin="round"
        stroke="#FFFFFF"
      />
      <Path
        d="M10.4616 8.61538C10.4616 10.3147 9.08397 11.6923 7.38463 11.6923C5.68529 11.6923 4.30771 10.3147 4.30771 8.61538C4.30771 6.91605 5.68529 5.53846 7.38463 5.53846C9.08397 5.53846 10.4616 6.91605 10.4616 8.61538Z"
        strokeWidth={1.10769}
        stroke="#FFFFFF"
      />
      <Path
        d="M13.5385 11.0769V14.7692M11.6923 12.9231H15.3846"
        strokeWidth={1.10769}
        strokeLinecap="round"
        stroke="#FFFFFF"
      />
    </Svg>
  );
}

/** 输入框:卡片底、细边、圆角,聚焦时品牌色边(投稿页也用)。 */
export function Input({
  value,
  onChange,
  placeholder,
  multiline = false,
  numeric = false,
  minHeight,
  style,
  testID,
}: {
  value: string;
  onChange: (v: string) => void;
  placeholder?: string;
  multiline?: boolean;
  numeric?: boolean;
  minHeight?: number;
  style?: object;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  const [focused, setFocused] = useState(false);
  return (
    <TextInput
      testID={testID}
      value={value}
      onChangeText={onChange}
      placeholder={placeholder}
      placeholderTextColor={c.text.muted}
      multiline={multiline}
      keyboardType={numeric ? 'decimal-pad' : 'default'}
      onFocus={() => setFocused(true)}
      onBlur={() => setFocused(false)}
      selectionColor={c.brand.primary}
      textAlignVertical={multiline ? 'top' : 'center'}
      style={[
        b.type.body,
        styles.legacyInput,
        {
          color: c.text.primary,
          backgroundColor: c.surface.default,
          borderColor: focused ? c.border.selected : c.border.subtle,
          borderRadius: b.theme.radius.sm,
          minHeight: minHeight ?? (multiline ? 64 : 48),
        },
        style,
      ]}
    />
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  row: { flexDirection: 'row', alignItems: 'center' },
  center: { textAlign: 'center' },
  t10: { fontSize: 10, lineHeight: 14 },
  t12: { fontSize: 12, lineHeight: 22 },
  t13: { fontSize: 13, lineHeight: 20 },
  t14m: { fontSize: 14, lineHeight: 20, fontWeight: '500' },
  title16: { fontSize: 16, lineHeight: 22, fontWeight: '600' },
  top: {
    position: 'absolute',
    left: 4,
    right: 4,
    height: 44,
    flexDirection: 'row',
    alignItems: 'center',
  },
  topCenter: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    bottom: 0,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
  },
  coverAction: {
    position: 'absolute',
    right: 15.6,
    top: 155.2,
    height: 30,
    width: 91,
    borderRadius: 999,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.38)',
    backgroundColor: 'rgba(35,35,35,0.38)',
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
  },
  coverText: {
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '600',
    color: '#FFFFFF',
  },
  // 头像压在完整度卡上(设计稿:头像底边 282.4,卡片顶 271,压住约 11),所以要叠在卡片上层
  avatarBox: {
    position: 'absolute',
    top: 179.4,
    width: 103,
    height: 103,
    zIndex: 2,
    elevation: 2,
  },
  avatarRing: {
    width: 103,
    height: 103,
    borderRadius: 51.5,
    backgroundColor: '#FFFFFF',
    alignItems: 'center',
    justifyContent: 'center',
  },
  avatar: {
    width: 97,
    height: 97,
    borderRadius: 48.5,
    overflow: 'hidden',
    backgroundColor: '#FFF0E7',
    alignItems: 'center',
    justifyContent: 'center',
  },
  avatarShade: {
    backgroundColor: 'rgba(35,35,35,0.25)',
    alignItems: 'center',
    justifyContent: 'center',
    paddingTop: 10,
    gap: 8,
  },
  avatarText: { fontSize: 12, lineHeight: 18, color: '#FFFFFF' },
  uploading: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    bottom: 0,
    alignItems: 'center',
    justifyContent: 'center',
  },
  accent: { position: 'absolute', left: 87.8, top: -10.4 },
  // 照设计稿:完整度卡顶在 271(封面 240 下 31),头像底边 282.4 压住卡片约 11;卡片间距 11。
  body: { paddingHorizontal: 17.6, marginTop: 271 - 240, gap: 11 },
  card: { borderRadius: 12, overflow: 'hidden' },
  complete: { padding: 14, paddingBottom: 9, gap: 4 },
  track: { height: 8, borderRadius: 999, marginTop: 4, overflow: 'hidden' },
  progress: {
    height: 8,
    borderRadius: 999,
    borderWidth: 0.6,
    borderColor: 'rgba(255,255,255,1)',
  },
  group: { borderWidth: 0.5 },
  groupDark: { borderWidth: 0 },
  sectionHead: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    height: 23,
  },
  bar: { width: 3.5, height: 15, borderRadius: 999 },
  editorTop: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 4,
  },
  editorTitle: { flex: 1, textAlign: 'center' },
  editor: { paddingHorizontal: 16, paddingTop: 8 },
  input: {
    minHeight: 44,
    borderWidth: 0.5,
    borderRadius: 16,
    paddingHorizontal: 16,
    fontSize: 16,
  },
  help: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    marginTop: 4,
  },
  helpDetail: { paddingHorizontal: 16, marginTop: 4 },
  error: { marginTop: 8, paddingHorizontal: 16 },
  saveBar: { paddingHorizontal: 16, paddingTop: 8 },
  slot: { width: 44 },
  frameTop: { paddingLeft: 4 },
  // 定稿的深色封面底,深浅两种模式一样(上面压白字)
  cover: { height: 240, backgroundColor: '#232323' },
  dim: { opacity: 0.5 },
  legacyInput: { borderWidth: 1, paddingHorizontal: 12, paddingVertical: 10 },
});
