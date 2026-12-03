import React, { useEffect, useRef, useState } from 'react';
import { Image, Pressable, StyleSheet, Text, View } from 'react-native';
import Svg, { Path } from 'react-native-svg';
import {
  ActionButton,
  ButtonGroup,
  tokens,
} from '../../../vendor/xianhuang/design-rn/src';
import type {
  ButtonGroupItem,
  ControlState,
} from '../../../vendor/xianhuang/design-rn/src';
import { bizApi, errorText, newIdempotencyKey, useLoadable } from '../../api';
import type { PersonaInfo, PersonaItem, PersonaMode } from '../../api';
import { nav } from '../../nav';
import { useBiz } from '../../theme';
import type { Biz } from '../../theme';
import { Asset } from '../../../vendor/xianhuang/design-rn/src/primitives';
import { LoadableView, XhDialog, XhScreen, toast } from '../../ui';
import { pickPicture, takePicture, uploadPicked } from './upload';

/** 生成中多久问一次后端(生成要几十秒)。 */
export const PERSONA_POLL_MS = 4000;

/** 《闲晃 App 隐私政策》,同 app `HuangerLinks.APP_PRIVACY`。 */
export const PRIVACY_URL = 'https://xianhuang.fun/app-privacy.html';

export const isGenerating = (p: PersonaItem | null): boolean =>
  p?.status === 'QUEUED' || p?.status === 'PROCESSING';

/**
 * 照片区下面那行状态提示(小程序 face 页的 identity-status 提示条,换成后端的生成状态);
 * action 是提示条右边的轻操作。
 */
export function personaStatusLine(info: PersonaInfo): {
  text: string;
  action: 'adopt' | null;
} {
  const p = info.latest;
  if (!info.available) {
    return { text: 'AI 形象服务暂不可用，请稍后再来。', action: null };
  }
  if (isGenerating(p)) {
    return {
      text:
        p?.status === 'PROCESSING'
          ? 'AI 形象正在生成，大约一分钟，可以先离开本页。'
          : 'AI 形象排队中，大约一分钟，可以先离开本页。',
      action: null,
    };
  }
  if (info.remainingToday <= 0) {
    return { text: '今天的生成次数已用完，明天再来。', action: null };
  }
  if (p?.status === 'READY') {
    return {
      text: `AI 形象已生成，新照片提交后将更新AI形象（今天还能生成 ${info.remainingToday} 次）。`,
      action: p.avatarMediaId ? 'adopt' : null,
    };
  }
  if (p?.status === 'FAILED') {
    return {
      text: `上次没有生成成功，换一张清晰的正面照再试（今天还能生成 ${info.remainingToday} 次）。`,
      action: null,
    };
  }
  return { text: `今天还能生成 ${info.remainingToday} 次`, action: null };
}

/**
 * 创建AI形象(登记名 XhPersona),「我的」顶栏「创建AI形象」进来。版式一比一照小程序的
 * subpackages/route/face(人脸资料页):顶栏「人脸资料」、大标题与副标题、照片预览、「拍照 / 选择照片」、
 * 状态提示条、确认说明与「暂时跳过 / 同意用途并创建」、照片用途与隐私政策、单独的「暂时跳过」。
 * 按钮全用设计库(与小程序同一套 xh-design 的 Button / ButtonGroup / ActionButton)。
 * 后端是生成真人写真头像(GET/POST /account/persona,后端 docs/persona.md):「暂时跳过」= 随机生成,
 * 生成好了在预览区显示,用户点「设为头像」才换(PATCH /account/me avatarMediaId)。自拍用途 PERSONA_FACE。
 */
export function PersonaPage({
  pollMs = PERSONA_POLL_MS,
}: {
  /** 生成中轮询间隔;只有单测会改。 */
  pollMs?: number;
}) {
  // 不用缓存:生成状态、今天剩几次随时在变,PersonaBody 又只认第一份,摆旧的会停在过期状态
  const s = useLoadable(() => bizApi.personaState(), []);
  return (
    <XhScreen title="人脸资料" testID="persona" scroll={false}>
      <LoadableView value={s.value} onRetry={s.reload}>
        {info => <PersonaBody initial={info} pollMs={pollMs} />}
      </LoadableView>
    </XhScreen>
  );
}

function PersonaBody({
  initial,
  pollMs,
}: {
  initial: PersonaInfo;
  pollMs: number;
}) {
  const b = useBiz();
  const c = b.c;
  const k = colorsOf(b);
  const [info, setInfo] = useState(initial);
  const [photo, setPhoto] = useState<string | null>(null);
  const [photoFailed, setPhotoFailed] = useState(false);
  const [busy, setBusy] = useState<PersonaMode | 'adopt' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [adopted, setAdopted] = useState<string | null>(null);
  const [confirmClear, setConfirmClear] = useState(false);
  const alive = useRef(true);
  const busyRef = useRef(false);
  // 同一张照片(或同一次随机)重试用同一个幂等键与同一个已传的 mediaId
  const attempt = useRef<{
    key: string;
    photo: string | null;
    mediaId: string | null;
  } | null>(null);
  useEffect(
    () => () => {
      alive.current = false;
    },
    [],
  );

  const latest = info.latest;
  const generating = isGenerating(latest);
  useEffect(() => {
    if (!generating) {
      return;
    }
    const t = setTimeout(() => {
      bizApi
        .personaState()
        .then(next => {
          if (!alive.current) {
            return;
          }
          if (next.latest?.status === 'READY') {
            toast('AI 形象已生成');
          } else if (next.latest?.status === 'FAILED') {
            toast('AI 形象生成失败，请重试');
          }
          setInfo(next);
        })
        // 网络抖动:保持当前状态,下一轮再问
        .catch(() => alive.current && setInfo(x => ({ ...x })));
    }, pollMs);
    return () => clearTimeout(t);
  }, [generating, info, pollMs]);

  const ready = latest?.status === 'READY';
  const noQuota = info.remainingToday <= 0;
  const blocked = !info.available || generating || noQuota || busy != null;
  const status = personaStatusLine(info);

  const take = async (source: 'camera' | 'album') => {
    if (busyRef.current) {
      return;
    }
    setError(null);
    try {
      const uri = await (source === 'camera' ? takePicture() : pickPicture());
      if (uri && alive.current) {
        setPhoto(uri);
        setPhotoFailed(false);
      }
    } catch (e) {
      if (alive.current) {
        setError(errorText(e));
      }
    }
  };

  const start = async (mode: PersonaMode) => {
    if (busyRef.current || blocked) {
      return;
    }
    if (mode === 'FACE' && !photo) {
      setError('请先拍摄或选择一张清晰的正面照片');
      return;
    }
    busyRef.current = true;
    setBusy(mode);
    setError(null);
    const want = mode === 'FACE' ? photo : null;
    if (!attempt.current || attempt.current.photo !== want) {
      attempt.current = {
        key: newIdempotencyKey(),
        photo: want,
        mediaId: null,
      };
    }
    const a = attempt.current;
    try {
      if (mode === 'FACE' && want && !a.mediaId) {
        a.mediaId = await uploadPicked(want, 'PERSONA_FACE');
      }
      const started = await bizApi.startPersona(mode, a.mediaId, a.key);
      attempt.current = null;
      if (!alive.current) {
        return;
      }
      setPhoto(null);
      setAdopted(null);
      setInfo(x => ({
        ...x,
        latest: started,
        remainingToday: Math.max(0, x.remainingToday - 1),
      }));
      toast(mode === 'FACE' ? '已加入生成队列' : '已选择随机AI形象');
    } catch (e) {
      if (alive.current) {
        setError(errorText(e) || '提交失败，请重试');
      }
    } finally {
      busyRef.current = false;
      if (alive.current) {
        setBusy(null);
      }
    }
  };

  const adopt = async () => {
    const id = latest?.avatarMediaId;
    if (!id || busyRef.current) {
      return;
    }
    busyRef.current = true;
    setBusy('adopt');
    try {
      await bizApi.updateProfile({ avatarMediaId: id });
      if (alive.current) {
        setAdopted(id);
      }
      toast('已设为头像');
    } catch (e) {
      toast(errorText(e));
    } finally {
      busyRef.current = false;
      if (alive.current) {
        setBusy(null);
      }
    }
  };

  const ctl = (on: boolean, loading = false): ControlState =>
    loading ? 'loading' : on ? 'default' : 'disabled';
  const captureActions: ButtonGroupItem[] = [
    {
      id: 'camera',
      label: '拍照',
      priority: 'secondary',
      state: ctl(busy == null),
    },
    {
      id: 'album',
      label: photo ? '更换照片' : '选择照片',
      priority: photo ? 'secondary' : 'primary',
      state: ctl(busy == null),
    },
  ];
  // 小程序:没有专属形象、也没有随机形象时才有「暂时跳过」(这里 = 随机生成)
  const canSkip = !ready;
  const submitActions: ButtonGroupItem[] = [
    ...(canSkip
      ? [
          {
            id: 'skip',
            label: '暂时跳过',
            priority: 'secondary' as const,
            state: ctl(!blocked, busy === 'RANDOM'),
          },
        ]
      : []),
    {
      id: 'submit',
      label:
        busy === 'FACE'
          ? '正在上传照片'
          : ready
          ? '确认更新照片'
          : '同意用途并创建',
      priority: 'primary',
      state: ctl(!blocked && photo != null, busy === 'FACE'),
    },
  ];
  // 预览区:选了新照片显示照片;没选但已生成好,显示生成的形象
  const shown = photo ?? (ready ? latest?.imageUrl ?? null : null);
  const adoptedNow = adopted != null && adopted === latest?.avatarMediaId;

  const body12 = [styles.body12, { color: k.muted }];
  return (
    <XhScreen
      testID="persona-body"
      contentStyle={styles.page}
      bottom={
        <XhDialog
          open={confirmClear}
          onClose={() => setConfirmClear(false)}
          title="删除本次照片？"
          message="只会清除尚未提交的本地照片，不会影响已生成的 AI 形象。"
          confirmLabel="删除"
          danger
          testID="persona-clear-dialog"
          onConfirm={() => {
            setConfirmClear(false);
            setPhoto(null);
            setError(null);
          }}
        />
      }
    >
      <View style={styles.intro}>
        <Text
          accessibilityRole="header"
          style={[styles.title, { color: c.text.primary }]}
        >
          {ready ? '更新AI形象' : '创建AI形象'}
        </Text>
        <Text style={[styles.subtitle, { color: c.text.secondary }]}>
          选一张照片，生成你的专属形象
        </Text>
      </View>

      <View style={styles.section} testID="persona-capture">
        <View style={styles.section}>
          <View
            style={styles.preview}
            accessibilityLabel={
              photo
                ? '已选择的人脸照片预览'
                : shown
                ? '生成的 AI 形象'
                : '尚未选择照片'
            }
          >
            {shown ? (
              <Image
                fadeDuration={0}
                testID={photo ? 'persona-photo' : 'persona-result'}
                source={{ uri: shown }}
                resizeMode="contain"
                onError={() => setPhotoFailed(true)}
                style={[styles.photo, { backgroundColor: k.placeholder }]}
              />
            ) : (
              <View
                style={[
                  styles.placeholder,
                  { backgroundColor: k.placeholder, borderColor: k.dash },
                ]}
              >
                <ImageAddIcon color={k.dash} />
                <Text style={[styles.heading14, { color: k.muted }]}>
                  上传一张正面照
                </Text>
                <Text style={body12}>光线均匀 · 面部无遮挡</Text>
                <Text style={body12}>确认提交后上传 · 最大 10 MB</Text>
              </View>
            )}
            {photoFailed ? (
              <Text accessibilityRole="alert" style={body12}>
                照片预览失败，请重新选择照片。
              </Text>
            ) : null}
            {busy === 'FACE' ? (
              <View style={styles.upload} accessibilityRole="progressbar">
                <Text style={body12}>正在上传照片</Text>
                <Text style={body12}>请保持页面开启</Text>
              </View>
            ) : null}
          </View>
          <View testID="persona-pick">
            <ButtonGroup
              actions={captureActions}
              onAction={id => take(id === 'camera' ? 'camera' : 'album')}
            />
          </View>
          {photo ? (
            <View style={styles.tools}>
              {/* 设计库 ActionButton 固定宽 72,四个字会被截断;照它的样子(16 号关闭图标 + 12 号字)自适应宽度 */}
              <Pressable
                testID="persona-clear"
                accessibilityRole="button"
                accessibilityLabel="移除照片"
                disabled={busy != null}
                onPress={() => setConfirmClear(true)}
                style={({ pressed }) => [
                  styles.textAction,
                  { opacity: busy != null ? 0.4 : pressed ? 0.6 : 1 },
                ]}
              >
                <Asset name="nav-close-surface" width={16} height={16} />
                <Text style={[styles.body12, { color: c.text.primary }]}>
                  移除照片
                </Text>
              </Pressable>
            </View>
          ) : null}
        </View>

        <View
          testID="persona-status"
          accessibilityRole="text"
          style={styles.status}
        >
          <View style={styles.fill}>
            <Text testID="persona-quota" style={body12}>
              {status.text}
            </Text>
          </View>
          {status.action === 'adopt' && !photo ? (
            <View testID="persona-adopt">
              <ActionButton
                label={adoptedNow ? '已设为头像' : '设为头像'}
                showIcon={false}
                appearance="accent"
                state={ctl(!adoptedNow && busy == null, busy === 'adopt')}
                onPress={adopt}
              />
            </View>
          ) : null}
        </View>

        {error ? (
          <Text
            testID="persona-error"
            accessibilityRole="alert"
            style={[styles.body12, { color: k.danger }]}
          >
            {error}
          </Text>
        ) : null}
      </View>

      <View style={styles.section} testID="persona-actions">
        {photo ? (
          <>
            <Text style={body12}>
              {ready
                ? '请确认照片属于你本人'
                : '确认照片后，同意用途并创建专属形象'}
            </Text>
            <View testID="persona-submit-group">
              <ButtonGroup
                actions={submitActions}
                onAction={id => start(id === 'skip' ? 'RANDOM' : 'FACE')}
              />
            </View>
          </>
        ) : null}
        <View style={styles.privacy}>
          <Text style={[body12, styles.center]}>
            照片仅用于生成你的 AI 形象，生成结束即删除，原图不公开。
          </Text>
          <View testID="persona-privacy">
            <ActionButton
              label="隐私政策"
              showIcon={false}
              onPress={() => nav.external(PRIVACY_URL)}
            />
          </View>
        </View>
        {!photo && canSkip ? (
          <View style={styles.skip} testID="persona-random">
            <ActionButton
              label="暂时跳过"
              showIcon={false}
              state={ctl(!blocked, busy === 'RANDOM')}
              onPress={() => start('RANDOM')}
            />
          </View>
        ) : null}
      </View>
    </XhScreen>
  );
}

/** 小程序 persona-photo-preview 的颜色(xh-design 令牌);设计库只有浅色,深色取 semantic。 */
function colorsOf(b: Biz) {
  const c = b.c;
  return b.isDark
    ? {
        muted: c.text.secondary,
        placeholder: c.surface.neutral,
        dash: c.border.subtle,
        danger: c.status.danger.onLight,
      }
    : {
        muted: tokens.color.muted,
        placeholder: tokens.color.border,
        dash: tokens.color.subtle,
        danger: tokens.color.danger,
      };
}

/** TDesign `image-add`(小程序占位图里的 48 号图标)。 */
function ImageAddIcon({ color }: { color: string }) {
  return (
    <Svg width={48} height={48} viewBox="0 0 24 24" fill="none">
      <Path
        d="M20 13V5H4v14h9"
        stroke={color}
        strokeWidth={1.5}
        strokeLinejoin="round"
      />
      <Path
        d="M4 16l4.5-4.5 4 4M13 13.5l2-2 2.5 2.5"
        stroke={color}
        strokeWidth={1.5}
        strokeLinejoin="round"
      />
      <Path
        d="M15 8.5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0M18 16v6M15 19h6"
        stroke={color}
        strokeWidth={1.5}
        strokeLinecap="round"
      />
    </Svg>
  );
}

// 小程序 rpx ÷ 2 = dp:face/screen.wxss、persona-photo-preview、actions/content 的 wxss
const styles = StyleSheet.create({
  fill: { flex: 1, minWidth: 0 },
  center: { textAlign: 'center' },
  /** .face-page:padding 32rpx、底 40rpx、gap 48rpx。 */
  page: { padding: 16, paddingTop: 16, paddingBottom: 20, gap: 24 },
  /** .persona-intro:gap 16rpx、上 32rpx。 */
  intro: { gap: 8, paddingTop: 16 },
  /** display 56rpx / bold / 1.3。 */
  title: { fontSize: 28, lineHeight: 36, fontWeight: '700' },
  /** assist 28rpx / 1.6。 */
  subtitle: { fontSize: 14, lineHeight: 22 },
  /** xh-layout section:gap 32rpx。 */
  section: { gap: 16 },
  preview: { gap: 12, borderRadius: 12 },
  photo: { width: '100%', height: 240, borderRadius: 12 },
  placeholder: {
    alignItems: 'center',
    justifyContent: 'center',
    gap: 8,
    padding: 16,
    minHeight: 100,
    borderWidth: 0.5,
    borderStyle: 'dashed',
    borderRadius: 12,
  },
  upload: { gap: 8 },
  tools: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  status: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  privacy: { alignItems: 'center', gap: 4 },
  textAction: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    height: 44,
    paddingHorizontal: 8,
  },
  skip: { flexDirection: 'row', justifyContent: 'center' },
  heading14: {
    ...tokens.typography.heading14,
  },
  body12: {
    ...tokens.typography.body12,
  },
});
