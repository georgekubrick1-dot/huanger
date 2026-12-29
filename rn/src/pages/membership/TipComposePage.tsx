import React, { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import {
  BizError,
  asBizError,
  bizApi,
  errorText,
  newIdempotencyKey,
  useLoadable,
} from '../../api';
import type { TipKind, TipOptionsInfo, TipRule } from '../../api';
import { host } from '../../bridge/host';
import { DEFAULT_CITY, nav } from '../../nav';
import { alpha, useBiz } from '../../theme';
import {
  LoadableView,
  NetImage,
  Spinner,
  XhButton,
  XhChip,
  XhIcon,
  XhScreen,
  toast,
} from '../../ui';
import { Input } from '../me/EditProfilePage';
import { pickPicture, uploadPicked } from '../me/upload';
import {
  EXTRA_MAX,
  NAME_MAX,
  cityName,
  emptyForm,
  tipForms,
  tipLabel,
} from './tipForms';
import type { TipFormState } from './tipForms';
import { DiningComposeForm } from './DiningComposeForm';
import type { DiningPrefill } from './DiningComposeForm';

type Ready = {
  options: TipOptionsInfo;
  rule: TipRule;
  form: TipFormState;
  /** 干饭雷达重提时沿用的原视频。 */
  videos: DiningPrefill['videos'];
};

/** 先取表单规则;重提时把原投稿填回来(同 TipComposeState.load)。 */
async function setup(
  kind: TipKind,
  resubmissionOfId: string | null,
): Promise<Ready> {
  const options = await bizApi.tipOptions();
  const rule = options.rules.find(r => r.kind === kind);
  if (!rule) {
    throw new BizError(0, 'UNKNOWN', '暂时不能投这类情报');
  }
  let form = emptyForm(DEFAULT_CITY);
  let videos: DiningPrefill['videos'] = [];
  if (resubmissionOfId) {
    const t = await bizApi.tip(resubmissionOfId);
    const f = tipForms.prefill(t);
    form = { ...f, cityCode: f.cityCode ?? DEFAULT_CITY };
    videos = t.videos.map(v => ({
      videoId: v.videoId,
      slot: v.slot,
      coverUrl: v.coverUrl,
      durationMs: v.durationMs,
    }));
  }
  return { options, rule, form, videos };
}

/**
 * 写投稿(RN 版),照 Compose `TipComposeScreen` / `TipComposeState`:名称、位置(新投进来先定一次位,可重新定位)、
 * 正文、图片(选好就传,传完才能提交)、按类型的推荐理由 / 人均 / 推荐菜、场所分类 / 门票、最佳拍摄时间;
 * 提交前本地检查(第一条问题红字显示),同一份内容重试用同一个幂等键,成功提示「已提交，审核结果会发到消息盒子」并返回。
 * 登记名 XhTipCompose,属性 `kind`(Dining / Fun / Photo)、`resubmissionOfId`。
 */
export function TipComposePage({
  kind,
  resubmissionOfId,
}: {
  kind: TipKind;
  resubmissionOfId?: string | null;
}) {
  const re = resubmissionOfId || null;
  const s = useLoadable(() => setup(kind, re), [kind, re]);
  const title = re ? `重新提交 · ${tipLabel(kind)}` : tipLabel(kind);
  return (
    <XhScreen
      title={title}
      testID="tip-compose"
      scroll={s.value.kind === 'ready'}
    >
      <LoadableView value={s.value} onRetry={s.reload}>
        {r =>
          kind === 'Dining' ? (
            <DiningComposeForm
              rule={r.rule}
              options={r.options}
              resubmissionOfId={re}
              prefill={{
                body: r.form.body,
                reasons: r.form.reasons,
                price: r.form.price,
                extra: r.form.extra,
                images: r.form.images,
                videos: r.videos,
                cityCode: r.form.cityCode ?? DEFAULT_CITY,
              }}
            />
          ) : (
            <ComposeForm kind={kind} resubmissionOfId={re} ready={r} />
          )
        }
      </LoadableView>
    </XhScreen>
  );
}

function ComposeForm({
  kind,
  resubmissionOfId,
  ready,
}: {
  kind: TipKind;
  resubmissionOfId: string | null;
  ready: Ready;
}) {
  const b = useBiz();
  const c = b.c;
  const { rule, options } = ready;
  const [f, setF] = useState<TipFormState>(ready.form);
  const [problem, setProblem] = useState<string | null>(null);
  const [locating, setLocating] = useState(false);
  const [uploading, setUploading] = useState(0);
  const [submitting, setSubmitting] = useState(false);
  const key = useRef<{ key: string; form: TipFormState } | null>(null);
  const alive = useRef(true);
  useEffect(
    () => () => {
      alive.current = false;
    },
    [],
  );

  const edit = (t: (x: TipFormState) => TipFormState) => {
    setF(t);
    setProblem(null);
  };

  const locate = async () => {
    if (locating) {
      return;
    }
    setLocating(true);
    const spot = await host.tipSpot();
    if (!alive.current) {
      return;
    }
    if (spot == null) {
      toast('没有拿到位置，请在系统设置里允许定位后再试');
    } else {
      edit(x => ({ ...x, spot }));
    }
    setLocating(false);
  };

  // 新投进来先定一次位(重提时沿用原来的位置)
  useEffect(() => {
    if (!resubmissionOfId && ready.form.spot == null) {
      locate();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const addImage = async () => {
    if (f.images.length >= rule.imagesMax) {
      toast(`最多 ${rule.imagesMax} 张图片`);
      return;
    }
    let uri: string | null;
    try {
      uri = await pickPicture();
    } catch (e) {
      toast(errorText(e));
      return;
    }
    if (!uri || !alive.current) {
      return;
    }
    const local = uri;
    edit(x => ({
      ...x,
      images: [...x.images, { localUri: local, mediaId: null }],
    }));
    setUploading(n => n + 1);
    try {
      const id = await uploadPicked(local, 'SHOP_TIP_IMAGE');
      if (alive.current) {
        edit(x => ({
          ...x,
          images: x.images.map(i =>
            i.localUri === local && i.mediaId == null
              ? { ...i, mediaId: id }
              : i,
          ),
        }));
      }
    } catch (e) {
      if (alive.current) {
        edit(x => ({
          ...x,
          images: x.images.filter(
            i => !(i.localUri === local && i.mediaId == null),
          ),
        }));
        toast(`图片没传上去：${errorText(e)}`);
      }
    } finally {
      if (alive.current) {
        setUploading(n => n - 1);
      }
    }
  };

  const toggleReason = (code: string) => {
    if (f.reasons.includes(code)) {
      edit(x => ({ ...x, reasons: x.reasons.filter(r => r !== code) }));
    } else if (f.reasons.length >= options.maxReasons) {
      toast(`最多选 ${options.maxReasons} 个推荐理由`);
    } else {
      edit(x => ({ ...x, reasons: [...x.reasons, code] }));
    }
  };

  const submit = async () => {
    if (submitting) {
      return;
    }
    const p = tipForms.problem(rule, options.maxReasons, f);
    if (p) {
      setProblem(p);
      return;
    }
    // 同一份内容重试用同一个幂等键,内容改了换新键
    if (!key.current || key.current.form !== f) {
      key.current = { key: newIdempotencyKey(), form: f };
    }
    setSubmitting(true);
    try {
      await bizApi.submitTip(
        tipForms.submission(kind, f, resubmissionOfId),
        key.current.key,
      );
      toast('已提交，审核结果会发到消息盒子');
      nav.back();
    } catch (e) {
      const err = asBizError(e);
      if (alive.current) {
        setProblem(tipForms.submitError(err.code, errorText(err)));
        setSubmitting(false);
      }
    }
  };

  const chars = tipForms.chars;
  return (
    <View testID="tip-form" style={styles.form}>
      <Hero kind={kind} title={rule.title} />
      <Panel step="01" title="基本信息">
        <Field
          testID="tip-name"
          label={kind === 'Dining' ? '店名' : '地点名称'}
          required={rule.nameRequired}
          counter={`${chars(f.name)}/${NAME_MAX}`}
          value={f.name}
          onChange={v => edit(x => ({ ...x, name: v }))}
        />
        <View style={styles.gap6}>
          <Text style={b.type.caption}>位置 *</Text>
          <View style={styles.row}>
            <Text
              testID="tip-spot"
              style={[
                b.type.body,
                styles.fill,
                { color: f.spot ? c.text.primary : c.text.muted },
              ]}
            >
              {f.spot
                ? f.spot.address ??
                  `已定位（${f.spot.lat.toFixed(5)}, ${f.spot.lng.toFixed(5)}）`
                : '还没有位置，请在现场获取'}
            </Text>
            <XhButton
              testID="tip-locate"
              analyticsAction="action.rn.tip_locate"
              label={f.spot ? '重新定位' : '获取位置'}
              variant="secondary"
              busy={locating}
              onPress={locate}
            />
          </View>
          <Text style={b.type.hint}>{`城市：${cityName(f.cityCode)}`}</Text>
        </View>
      </Panel>
      <Panel step="02" title={tipForms.bodyLabel(kind)} required>
        <Field
          testID="tip-body"
          label={tipForms.bodyLabel(kind)}
          required
          multiline
          counter={`${chars(f.body)}/${rule.bodyMax}`}
          placeholder={`至少 ${rule.bodyMin} 个字`}
          value={f.body}
          onChange={v => edit(x => ({ ...x, body: v }))}
        />
      </Panel>
      <Panel step="03" title="体验照片" required>
        <View style={styles.gap6}>
          <Text style={b.type.caption}>
            {`图片 *（${f.images.length}/${rule.imagesMax}，至少 ${rule.imagesMin} 张）`}
          </Text>
          <View style={styles.flow}>
            {f.images.map((img, i) => (
              <View key={`${img.localUri}-${i}`} style={styles.image}>
                <NetImage
                  url={img.localUri || null}
                  radius={b.theme.radius.sm}
                  style={StyleSheet.absoluteFill}
                />
                {img.mediaId == null ? (
                  <View style={[StyleSheet.absoluteFill, styles.center]}>
                    <Spinner size="small" />
                  </View>
                ) : null}
                <Pressable
                  testID={`tip-image-remove-${i}`}
                  accessibilityRole="button"
                  accessibilityLabel="删掉这张"
                  onPress={() =>
                    edit(x => ({
                      ...x,
                      images: x.images.filter((_, j) => j !== i),
                    }))
                  }
                  style={styles.remove}
                >
                  {/* Compose 是 55% 正文色底白叉;深色下正文色是白的,这里取 surface.chrome(两套都是深灰) */}
                  <View
                    style={[
                      styles.removeDot,
                      { backgroundColor: alpha(c.surface.chrome, 0.75) },
                    ]}
                  >
                    <XhIcon name="close" color={c.text.inverse} size={12} />
                  </View>
                </Pressable>
              </View>
            ))}
            {f.images.length < rule.imagesMax ? (
              <Pressable
                testID="tip-image-add"
                accessibilityRole="button"
                accessibilityLabel="添加图片"
                onPress={addImage}
                style={[
                  styles.image,
                  styles.center,
                  {
                    backgroundColor: c.background.accentSoft,
                    borderRadius: b.theme.radius.sm,
                  },
                ]}
              >
                <XhIcon name="plus" color={c.brand.primary} size={24} />
              </Pressable>
            ) : null}
          </View>
        </View>
      </Panel>
      <Panel step="04" title="补充信息">
        {kind === 'Dining' ? (
          <>
            <View style={styles.gap6}>
              <Text style={b.type.caption}>
                {`推荐理由 *（${f.reasons.length}/${options.maxReasons}）`}
              </Text>
              <View style={styles.flow}>
                {options.reasons.map(r => (
                  <XhChip
                    key={r.code}
                    testID={`tip-reason-${r.code}`}
                    label={r.name}
                    selected={f.reasons.includes(r.code)}
                    onPress={() => toggleReason(r.code)}
                  />
                ))}
              </View>
            </View>
            <Field
              testID="tip-price"
              label="人均（元，选填）"
              numeric
              value={f.price}
              onChange={v => edit(x => ({ ...x, price: v }))}
            />
            <Field
              testID="tip-extra"
              label="推荐菜（选填）"
              counter={`${chars(f.extra)}/${EXTRA_MAX}`}
              value={f.extra}
              onChange={v => edit(x => ({ ...x, extra: v }))}
            />
          </>
        ) : kind === 'Fun' ? (
          <>
            <View style={styles.gap6}>
              <Text style={b.type.caption}>场所分类 *</Text>
              <View style={styles.flow}>
                {options.categories.map(cat => (
                  <XhChip
                    key={cat.code}
                    testID={`tip-category-${cat.code}`}
                    label={cat.name}
                    selected={f.category === cat.code}
                    onPress={() => edit(x => ({ ...x, category: cat.code }))}
                  />
                ))}
              </View>
            </View>
            <Field
              testID="tip-price"
              label="门票（元，免费填 0，不清楚不填）"
              numeric
              value={f.price}
              onChange={v => edit(x => ({ ...x, price: v }))}
            />
          </>
        ) : (
          <Field
            testID="tip-extra"
            label="最佳拍摄时间（选填）"
            counter={`${chars(f.extra)}/${EXTRA_MAX}`}
            placeholder="如：傍晚日落前后"
            value={f.extra}
            onChange={v => edit(x => ({ ...x, extra: v }))}
          />
        )}
      </Panel>
      {problem ? (
        <Text
          testID="tip-problem"
          style={[b.type.caption, { color: c.status.danger.onLight }]}
        >
          {problem}
        </Text>
      ) : null}
      <XhButton
        testID="tip-submit"
        analyticsAction="action.rn.tip_submit"
        label={uploading > 0 ? '图片上传中…' : '提交'}
        fullWidth
        disabled={uploading > 0}
        busy={submitting}
        onPress={submit}
      />
      <Text style={b.type.hint}>
        {`提交后由运营人工审核，采纳后给「${tipLabel(kind)}」成长线加分`}
      </Text>
    </View>
  );
}

/** 页眉下面那句话(小程序 TRACKS.description)。 */
const HERO_COPY: Record<TipKind, string> = {
  Dining: '把私藏的好味道，分享给同城的人。',
  Fun: '发现城市的另一面，让周末有新去处。',
  Photo: '留下你的拍摄坐标，让美好被更多人看见。',
};

/** 页眉(小程序 dining-hero):「干饭雷达 · 城市发现」、标题、一句话、三步引导。 */
function Hero({ kind, title }: { kind: TipKind; title: string }) {
  const b = useBiz();
  const c = b.c;
  return (
    <View
      testID="tip-hero"
      style={[styles.hero, { backgroundColor: c.background.accentSoft }]}
    >
      <Text style={[styles.eyebrow, { color: c.brand.onSoft }]}>
        {`${tipLabel(kind)} · 城市发现`}
      </Text>
      <Text style={[styles.heroTitle, { color: c.text.primary }]}>{title}</Text>
      <Text style={[styles.heroCopy, { color: c.text.secondary }]}>
        {HERO_COPY[kind]}
      </Text>
      <View style={styles.guide}>
        {['01 填信息', '02 分享体验', '03 提交报料'].map(g => (
          <Text
            key={g}
            style={[
              styles.guideItem,
              { color: c.brand.onSoft, backgroundColor: c.surface.default },
            ]}
          >
            {g}
          </Text>
        ))}
      </View>
    </View>
  );
}

/** 白卡分区(小程序 dining-panel):橙色步骤号 + 标题(必填带 *)。 */
function Panel({
  step,
  title,
  required = false,
  children,
}: {
  step: string;
  title: string;
  required?: boolean;
  children: React.ReactNode;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <View style={[styles.panel, { backgroundColor: c.surface.default }]}>
      <View style={styles.row}>
        <Text style={[styles.step, { color: c.brand.primary }]}>{step}</Text>
        <Text style={[styles.panelTitle, { color: c.text.primary }]}>
          {title}
          {required ? <Text style={{ color: c.brand.primary }}> *</Text> : null}
        </Text>
      </View>
      {children}
    </View>
  );
}

function Field({
  label,
  value,
  onChange,
  required = false,
  multiline = false,
  numeric = false,
  counter,
  placeholder,
  testID,
}: {
  label: string;
  value: string;
  onChange: (v: string) => void;
  required?: boolean;
  multiline?: boolean;
  numeric?: boolean;
  counter?: string;
  placeholder?: string;
  testID?: string;
}) {
  const b = useBiz();
  return (
    <View style={styles.gap6}>
      <View style={styles.row}>
        <Text style={[b.type.caption, styles.fill]}>
          {label + (required ? ' *' : '')}
        </Text>
        {counter ? <Text style={b.type.hint}>{counter}</Text> : null}
      </View>
      <Input
        testID={testID}
        value={value}
        onChange={onChange}
        placeholder={placeholder}
        multiline={multiline}
        numeric={numeric}
        minHeight={multiline ? 120 : undefined}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  form: { gap: 12 },
  hero: { padding: 16, borderRadius: 16, gap: 4 },
  eyebrow: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  heroTitle: { fontSize: 16, lineHeight: 24, fontWeight: '600' },
  heroCopy: { fontSize: 13, lineHeight: 20 },
  guide: { flexDirection: 'row', gap: 8, marginTop: 8 },
  guideItem: {
    fontSize: 11,
    lineHeight: 16,
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 999,
    overflow: 'hidden',
  },
  panel: { padding: 16, borderRadius: 16, gap: 12 },
  step: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  panelTitle: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  fill: { flex: 1 },
  gap6: { gap: 6 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  flow: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  center: { alignItems: 'center', justifyContent: 'center' },
  image: { width: 84, height: 84 },
  remove: {
    position: 'absolute',
    top: 0,
    right: 0,
    width: 28,
    height: 28,
    alignItems: 'center',
    justifyContent: 'center',
  },
  removeDot: {
    width: 16,
    height: 16,
    borderRadius: 8,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
