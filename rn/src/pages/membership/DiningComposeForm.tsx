/**
 * 干饭雷达写投稿,照小程序情报站的干饭雷达表单(`intelligence-station/index.wxml` 的 dining-form):
 * 01 搜索商户(当前位置 3 公里内,点选候选) → 02 推荐理由(两列,先显示 6 个可展开) → 03 体验视频(选填,9 个拍摄建议格,
 * 分片直传) → 04 体验照片(4–9 张) → 05 补充描述;人均、推荐菜放在补充描述下面(新后端支持、选填)。
 * 店名、地址、坐标以候选凭证为准(docs/tips.md 4.1),视频只有处理到 READY 才能提交。
 */
import React, { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { asBizError, bizApi, errorText, newIdempotencyKey } from '../../api';
import type { TipOptionsInfo, TipPlace, TipRule, TipSpot } from '../../api';
import { host } from '../../bridge/host';
import { nav } from '../../nav';
import { alpha, useBiz } from '../../theme';
import { NetImage, Spinner, XhButton, XhIcon, toast } from '../../ui';
import { Input } from '../me/EditProfilePage';
import { pickPicture, uploadPicked } from '../me/upload';
import { EXTRA_MAX, tipForms } from './tipForms';
import type { TipFormImage } from './tipForms';
import {
  durationText,
  uploadTipVideo,
  videoStatusText,
} from './tipVideoUpload';

/** 推荐理由收起时显示几个(同小程序 diningReasonState)。 */
const REASONS_FOLDED = 6;
const RADIUS_M = 3000;

export type DiningVideo = {
  localId: string;
  handle: string | null;
  requestKey: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  thumbnail: string | null;
  slot: string | null;
  videoId: string | null;
  state: 'LOCAL' | 'UPLOADING' | 'PROCESSING' | 'READY' | 'FAILED' | 'REMOVED';
  progress: number;
  durationMs: number | null;
  error: string | null;
};

/** 选中的店(带候选凭证)。 */
type Merchant = TipPlace;

export type DiningPrefill = {
  body: string;
  reasons: string[];
  price: string;
  extra: string;
  images: TipFormImage[];
  videos: Array<{
    videoId: string;
    slot: string | null;
    coverUrl: string | null;
    durationMs: number | null;
  }>;
  cityCode: string;
};

export function distanceText(m: number | null): string {
  if (m == null) return '';
  return m < 1000 ? `${Math.round(m)}米` : `${(m / 1000).toFixed(2)}公里`;
}

/** 提交前的检查,返回第一条问题(同小程序 validateDiningForm,规则以后端 options 为准)。 */
export function diningProblem(
  rule: TipRule,
  merchant: Merchant | null,
  reasons: string[],
  images: TipFormImage[],
  videos: DiningVideo[],
  body: string,
  price: string,
  extra: string,
): string | null {
  if (!merchant) return '请开启定位，并选择3公里内的具体商户';
  if (reasons.length === 0) return '请至少选择一个推荐理由';
  if (videos.some(v => v.state !== 'READY'))
    return '请等待全部视频上传及确认完成，失败的可重试或删除';
  if (images.length < rule.imagesMin || images.length > rule.imagesMax)
    return `请添加${rule.imagesMin}至${rule.imagesMax}张照片`;
  if (images.some(i => i.mediaId == null)) return '请等待全部照片上传完成';
  const n = tipForms.chars(body);
  if (n < rule.bodyMin) return '请填写实际用餐体验及推荐依据';
  if (n > rule.bodyMax) return `补充描述最多 ${rule.bodyMax} 个字`;
  if (tipForms.cents(price) === -1) return '人均请填数字';
  if (tipForms.chars(extra) > EXTRA_MAX) return `推荐菜最多 ${EXTRA_MAX} 个字`;
  return null;
}

/** 9 个建议格 + 「更多体验」(按 3 个一行补齐空格),同小程序 diningVideoCells。 */
export function videoCells(
  slots: Array<{ code: string; name: string }>,
  videos: DiningVideo[],
): Array<{
  key: string;
  slot: string | null;
  label: string;
  video: DiningVideo | null;
}> {
  const cells = slots.map(s => ({
    key: s.code,
    slot: s.code as string | null,
    label: s.name,
    video: videos.find(v => v.slot === s.code) ?? null,
  }));
  const extra = videos.filter(v => v.slot == null);
  const n = Math.ceil(extra.length / 3) * 3;
  for (let i = 0; i < n; i++) {
    cells.push({
      key: extra[i]?.localId ?? `extra-${i}`,
      slot: null,
      label: '更多体验',
      video: extra[i] ?? null,
    });
  }
  return cells;
}

export function DiningComposeForm({
  rule,
  options,
  resubmissionOfId,
  prefill,
}: {
  rule: TipRule;
  options: TipOptionsInfo;
  resubmissionOfId: string | null;
  prefill: DiningPrefill;
}) {
  const b = useBiz();
  const c = b.c;
  const cityCode = prefill.cityCode;
  const [keyword, setKeyword] = useState('');
  const [at, setAt] = useState<TipSpot | null>(null);
  const [locating, setLocating] = useState(false);
  const [searching, setSearching] = useState(false);
  const [searched, setSearched] = useState(false);
  const [searchError, setSearchError] = useState<string | null>(null);
  const [candidates, setCandidates] = useState<TipPlace[]>([]);
  const [page, setPage] = useState(1);
  const [hasMore, setHasMore] = useState(false);
  const [merchant, setMerchant] = useState<Merchant | null>(null);
  const [reasons, setReasons] = useState<string[]>(prefill.reasons);
  const [expanded, setExpanded] = useState(false);
  const [videos, setVideos] = useState<DiningVideo[]>(
    prefill.videos.map(v => ({
      localId: `old-${v.videoId}`,
      handle: null,
      requestKey: '',
      fileName: '原投稿视频',
      mimeType: '',
      sizeBytes: 0,
      thumbnail: v.coverUrl,
      slot: v.slot,
      videoId: v.videoId,
      state: 'READY',
      progress: 100,
      durationMs: v.durationMs,
      error: null,
    })),
  );
  const [images, setImages] = useState<TipFormImage[]>(prefill.images);
  const [body, setBody] = useState(prefill.body);
  const [price, setPrice] = useState(prefill.price);
  const [extra, setExtra] = useState(prefill.extra);
  const [choosing, setChoosing] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const key = useRef<{ key: string; sig: string } | null>(null);
  const alive = useRef(true);
  const videosRef = useRef(videos);
  videosRef.current = videos;
  const busyUpload = useRef(false);
  useEffect(
    () => () => {
      alive.current = false;
    },
    [],
  );

  const patchVideo = (id: string, p: Partial<DiningVideo>) =>
    setVideos(vs => vs.map(v => (v.localId === id ? { ...v, ...p } : v)));
  const exists = (id: string) =>
    alive.current && videosRef.current.some(v => v.localId === id);

  // ---- 01 搜索商户 ----
  const locate = async (): Promise<TipSpot | null> => {
    if (at) return at;
    setLocating(true);
    const spot = await host.tipSpot();
    if (!alive.current) return null;
    setLocating(false);
    if (spot == null) {
      setSearchError('请开启定位权限后再搜索商户');
      return null;
    }
    setAt(spot);
    return spot;
  };

  const search = async (more = false) => {
    const k = keyword.trim();
    if (!k || searching || locating) return;
    setSearchError(null);
    const here = await locate();
    if (!here) return;
    const p = more ? page + 1 : 1;
    setSearching(true);
    if (!more) {
      setCandidates([]);
      setMerchant(null);
    }
    try {
      const r = await bizApi.tipPlaces('Dining', cityCode, k, here, p);
      if (!alive.current) return;
      const rows = r.items.filter(
        i => i.distanceM == null || i.distanceM <= RADIUS_M,
      );
      setCandidates(cs => {
        const all = more ? [...cs, ...rows] : rows;
        const seen = new Set<string>();
        return all.filter(x =>
          seen.has(x.mapPoiId) ? false : (seen.add(x.mapPoiId), true),
        );
      });
      setPage(p);
      setHasMore(r.hasMore);
      setSearched(true);
    } catch (e) {
      if (alive.current) setSearchError(errorText(e));
    } finally {
      if (alive.current) setSearching(false);
    }
  };

  // ---- 03 视频 ----
  const pump = async () => {
    if (busyUpload.current) return;
    busyUpload.current = true;
    try {
      for (;;) {
        const v = videosRef.current.find(x => x.state === 'LOCAL' && x.handle);
        if (!v || !alive.current) break;
        patchVideo(v.localId, { state: 'UPLOADING', error: null });
        try {
          const s = await uploadTipVideo(
            {
              handle: v.handle!,
              requestKey: v.requestKey,
              fileName: v.fileName,
              mimeType: v.mimeType,
              sizeBytes: v.sizeBytes,
              videoId: v.videoId,
            },
            () => exists(v.localId),
            pct =>
              exists(v.localId) && patchVideo(v.localId, { progress: pct }),
            id => exists(v.localId) && patchVideo(v.localId, { videoId: id }),
          );
          if (!exists(v.localId)) continue;
          patchVideo(v.localId, {
            state: s.state === 'UPLOADING' ? 'FAILED' : s.state,
            durationMs: s.durationMs,
            thumbnail: s.coverUrl ?? v.thumbnail,
            error: s.state === 'FAILED' ? s.failReason : null,
          });
          if (s.state === 'PROCESSING') poll(v.localId, s.videoId, 2000);
        } catch (e) {
          if (exists(v.localId))
            patchVideo(v.localId, { state: 'FAILED', error: errorText(e) });
        }
      }
    } finally {
      busyUpload.current = false;
    }
  };

  const poll = (localId: string, videoId: string, delay: number) => {
    setTimeout(async () => {
      if (!exists(localId)) return;
      try {
        const s = await bizApi.tipVideo(videoId);
        if (!exists(localId)) return;
        if (s.state === 'PROCESSING') {
          poll(localId, videoId, Math.min(15000, delay * 1.5));
          return;
        }
        patchVideo(localId, {
          state: s.state === 'UPLOADING' ? 'FAILED' : s.state,
          durationMs: s.durationMs,
          thumbnail: s.coverUrl ?? undefined,
          error:
            s.state === 'READY'
              ? null
              : s.failReason ?? videoStatusText(s.state, null),
        });
      } catch {
        poll(localId, videoId, Math.min(15000, delay * 2));
      }
    }, delay);
  };

  useEffect(() => {
    if (videos.some(v => v.state === 'LOCAL')) pump();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [videos]);

  const addVideo = async (slot: string | null, replace?: DiningVideo) => {
    if (choosing || submitting) return;
    if (!replace && videos.length >= options.video.maxPerTip) {
      toast(`最多 ${options.video.maxPerTip} 个视频`);
      return;
    }
    setChoosing(true);
    try {
      const p = await host.pickVideo();
      if (!p || !alive.current) return;
      if (p.sizeBytes > options.video.maxBytes) {
        toast(
          `单个视频不超过 ${Math.round(
            options.video.maxBytes / 1024 / 1024,
          )}MB`,
        );
        return;
      }
      if (p.durationMs != null && p.durationMs > options.video.maxDurationMs) {
        toast(
          `单个视频不超过 ${Math.round(
            options.video.maxDurationMs / 60000,
          )} 分钟`,
        );
        return;
      }
      const mime =
        options.video.mimeTypes.length &&
        !options.video.mimeTypes.includes(p.mimeType)
          ? 'video/mp4'
          : p.mimeType;
      const row: DiningVideo = {
        localId: newIdempotencyKey(),
        handle: p.handle,
        requestKey: newIdempotencyKey(),
        fileName: p.fileName,
        mimeType: mime,
        sizeBytes: p.sizeBytes,
        thumbnail: p.thumbnail,
        slot: replace ? replace.slot : slot,
        videoId: null,
        state: 'LOCAL',
        progress: 0,
        durationMs: p.durationMs,
        error: null,
      };
      if (replace) removeVideo(replace);
      setVideos(vs => [...vs.filter(v => v.localId !== replace?.localId), row]);
      setProblem(null);
    } catch (e) {
      toast(errorText(e));
    } finally {
      if (alive.current) setChoosing(false);
    }
  };

  const removeVideo = (v: DiningVideo) => {
    setVideos(vs => vs.filter(x => x.localId !== v.localId));
    // 本次新传的、还没被投稿引用的删掉;重提沿用的原视频不删
    if (v.videoId && v.handle) bizApi.removeTipVideo(v.videoId).catch(() => {});
  };

  const retryVideo = (v: DiningVideo) => {
    if (v.state === 'PROCESSING' && v.videoId) {
      poll(v.localId, v.videoId, 0);
      return;
    }
    if (!v.handle) {
      toast('本机视频已失效，请删除后重新选择');
      return;
    }
    patchVideo(v.localId, { state: 'LOCAL', error: null });
  };

  // ---- 04 照片 ----
  const addImage = async () => {
    if (images.length >= rule.imagesMax) {
      toast(`最多 ${rule.imagesMax} 张照片`);
      return;
    }
    let uri: string | null;
    try {
      uri = await pickPicture();
    } catch (e) {
      toast(errorText(e));
      return;
    }
    if (!uri || !alive.current) return;
    const local = uri;
    setImages(x => [...x, { localUri: local, mediaId: null }]);
    setProblem(null);
    try {
      const id = await uploadPicked(local, 'SHOP_TIP_IMAGE');
      if (alive.current)
        setImages(x =>
          x.map(i =>
            i.localUri === local && i.mediaId == null
              ? { ...i, mediaId: id }
              : i,
          ),
        );
    } catch (e) {
      if (alive.current) {
        setImages(x =>
          x.filter(i => !(i.localUri === local && i.mediaId == null)),
        );
        toast(`图片没传上去：${errorText(e)}`);
      }
    }
  };

  // ---- 提交 ----
  const submit = async () => {
    if (submitting) return;
    const p = diningProblem(
      rule,
      merchant,
      reasons,
      images,
      videos,
      body,
      price,
      extra,
    );
    if (p) {
      setProblem(p);
      return;
    }
    const s = tipForms.submission(
      'Dining',
      {
        name: merchant!.name,
        body,
        spot: {
          lat: merchant!.lat,
          lng: merchant!.lng,
          address: merchant!.address,
        },
        cityCode,
        images,
        reasons,
        price,
        extra,
        category: null,
      },
      resubmissionOfId,
    );
    const sub = {
      ...s,
      poiSelectionToken: merchant!.selectionToken,
      videos: videos.map(v => ({ videoId: v.videoId!, slot: v.slot })),
    };
    const sig = JSON.stringify(sub);
    if (!key.current || key.current.sig !== sig)
      key.current = { key: newIdempotencyKey(), sig };
    setSubmitting(true);
    try {
      await bizApi.submitTip(sub, key.current.key);
      toast('已提交，审核结果会发到消息盒子');
      nav.back();
    } catch (e) {
      const err = asBizError(e);
      if (alive.current) {
        setProblem(
          err.code === 'TIP_PLACE_SELECTION_INVALID'
            ? '选的商户已失效或超出3公里，请重新搜索选择'
            : tipForms.submitError(err.code, errorText(err)),
        );
        setSubmitting(false);
      }
    }
  };

  const shownReasons = options.reasons.filter(
    (r, i) => expanded || i < REASONS_FOLDED || reasons.includes(r.code),
  );
  const hidden = options.reasons.length - shownReasons.length;
  const uploading =
    images.some(i => i.mediaId == null) ||
    videos.some(v => v.state === 'LOCAL' || v.state === 'UPLOADING');
  const totalMs = videos.reduce(
    (n, v) => n + (v.state === 'READY' ? v.durationMs ?? 0 : 0),
    0,
  );
  const muted = { color: c.text.secondary };
  const brand = { color: c.brand.primary };
  const tag = { backgroundColor: c.background.accentSoft };

  return (
    <View testID="tip-form" style={styles.form}>
      <View testID="tip-hero" style={styles.hero}>
        <View style={styles.between}>
          <Text style={[styles.eyebrow, brand]}>干饭雷达 · 城市发现</Text>
          <Pressable
            testID="dining-records"
            onPress={() => nav.openRn('XhTipRecords')}
            style={styles.row}
          >
            <Text style={[styles.small, muted]}>报料记录</Text>
            <XhIcon name="chevron" color={c.text.secondary} size={14} />
          </Pressable>
        </View>
        <Text style={[styles.heroTitle, { color: c.text.primary }]}>
          {rule.title || '推荐宝藏店铺'}
        </Text>
        <Text style={[styles.body13, muted]}>
          把私藏的好味道，分享给同城的人。
        </Text>
        <View style={styles.guide}>
          {['01 选店铺', '02 分享体验', '03 提交报料'].map(g => (
            <Text
              key={g}
              style={[
                styles.guideItem,
                muted,
                { backgroundColor: c.surface.default },
              ]}
            >
              {g}
            </Text>
          ))}
        </View>
      </View>

      <Panel step="01" title="搜索商户" required>
        <View style={styles.searchRow}>
          <Input
            testID="dining-keyword"
            value={keyword}
            onChange={v => {
              setKeyword(v);
              setMerchant(null);
              setCandidates([]);
              setSearched(false);
              setHasMore(false);
              setProblem(null);
            }}
            placeholder="输入店名后点击查询"
            style={styles.fill}
          />
          <XhButton
            testID="dining-search"
            label="查询"
            disabled={!keyword.trim() || submitting}
            busy={searching || locating}
            onPress={() => search(false)}
          />
        </View>
        <Text style={[styles.foot, { color: c.text.muted }]}>
          仅展示直线距离不超过3公里的商户。
        </Text>
        {locating ? <Text style={[styles.foot, muted]}>正在定位…</Text> : null}
        {searchError ? (
          <View style={styles.gap6}>
            <Text
              testID="dining-search-error"
              style={[styles.small, { color: c.status.danger.onLight }]}
            >
              {searchError}
            </Text>
            <Pressable onPress={() => search(false)}>
              <Text style={[styles.small, brand]}>点击重试</Text>
            </Pressable>
          </View>
        ) : null}
        {merchant ? (
          <View testID="dining-merchant" style={[styles.selected, tag]}>
            <Text
              style={[styles.label, brand]}
            >{`已选择：${merchant.name}`}</Text>
            <Text style={[styles.small, muted]}>
              {[merchant.address, distanceText(merchant.distanceM)]
                .filter(Boolean)
                .join(' · ')}
            </Text>
          </View>
        ) : (
          <>
            {candidates.length ? (
              <View style={[styles.list, { borderColor: c.border.subtle }]}>
                {candidates.map((m, i) => (
                  <Pressable
                    key={m.mapPoiId}
                    testID={`dining-candidate-${m.mapPoiId}`}
                    accessibilityRole="button"
                    onPress={() => {
                      setMerchant(m);
                      setKeyword(m.name);
                      setProblem(null);
                    }}
                    style={[
                      styles.candidate,
                      i > 0 && {
                        borderTopWidth: StyleSheet.hairlineWidth,
                        borderColor: c.border.subtle,
                      },
                    ]}
                  >
                    <View style={styles.fill}>
                      <Highlight text={m.name} keyword={keyword} />
                      <Text style={[styles.small, muted]}>
                        {[m.address, m.category?.split(';').pop()]
                          .filter(Boolean)
                          .join(' · ')}
                      </Text>
                    </View>
                    <Text style={[styles.distance, brand, tag]}>
                      {distanceText(m.distanceM)}
                    </Text>
                  </Pressable>
                ))}
              </View>
            ) : null}
            {searched && !searching && !searchError && !candidates.length ? (
              <Text testID="dining-empty" style={[styles.foot, muted]}>
                3公里内未找到相关商户
              </Text>
            ) : null}
            {hasMore && candidates.length ? (
              <XhButton
                testID="dining-more"
                label="加载更多商户"
                variant="secondary"
                busy={searching}
                onPress={() => search(true)}
              />
            ) : null}
          </>
        )}
      </Panel>

      <Panel
        step="02"
        title="推荐理由"
        required
        right={
          reasons.length ? (
            <Text
              style={[styles.counter, brand, tag]}
            >{`已选 ${reasons.length} 项`}</Text>
          ) : null
        }
      >
        <Text style={[styles.small, muted]}>可多选，至少选择一项。</Text>
        <View style={styles.grid2}>
          {shownReasons.map(r => {
            const on = reasons.includes(r.code);
            return (
              <Pressable
                key={r.code}
                testID={`tip-reason-${r.code}`}
                accessibilityRole="button"
                accessibilityState={{ selected: on }}
                onPress={() => {
                  setReasons(x =>
                    on ? x.filter(y => y !== r.code) : [...x, r.code],
                  );
                  setProblem(null);
                }}
                style={[
                  styles.chip,
                  on
                    ? {
                        borderColor: c.brand.primary,
                        backgroundColor: c.background.accentSoft,
                      }
                    : {
                        borderColor: c.border.subtle,
                        backgroundColor: c.background.page,
                      },
                ]}
              >
                <XhIcon
                  name={on ? 'checkCircle' : 'plus'}
                  color={on ? c.brand.primary : c.text.secondary}
                  size={14}
                />
                <Text
                  numberOfLines={1}
                  style={[
                    styles.small,
                    { color: on ? c.brand.primary : c.text.secondary },
                  ]}
                >
                  {r.name}
                </Text>
              </Pressable>
            );
          })}
        </View>
        {expanded || hidden > 0 ? (
          <Pressable
            testID="dining-reasons-toggle"
            onPress={() => setExpanded(x => !x)}
            style={styles.toggle}
          >
            <Text style={[styles.small, brand]}>
              {expanded ? '收起推荐理由' : `展开更多理由（${hidden}）`}
            </Text>
          </Pressable>
        ) : null}
      </Panel>

      <Panel step="03" title="体验视频" hint="（选填）">
        <Text style={[styles.small, muted]}>
          {`分享门头、环境和菜品的真实样子。格子仅作拍摄参考，无需填满；单个不超过 ${Math.round(
            options.video.maxDurationMs / 60000,
          )} 分钟。`}
        </Text>
        <View style={[styles.summary, { backgroundColor: c.background.page }]}>
          <View>
            <Text style={[styles.tiny, muted]}>已确认总时长</Text>
            <Text style={[styles.heroTitle, brand]}>
              {durationText(totalMs) || '0:00'}
            </Text>
          </View>
          <Text
            style={[styles.tiny, muted]}
          >{`已添加 ${videos.length} 个视频`}</Text>
        </View>
        <View style={styles.grid3}>
          {videoCells(options.videoSlots, videos).map(cell => (
            <View key={cell.key} style={styles.cell}>
              <Text style={[styles.tiny, muted]}>{cell.label}</Text>
              {cell.video ? (
                <VideoTile
                  v={cell.video}
                  onRemove={() => removeVideo(cell.video!)}
                  onRetry={() => retryVideo(cell.video!)}
                  onReplace={() => addVideo(cell.slot, cell.video!)}
                />
              ) : (
                <Pressable
                  testID={`dining-video-add-${cell.key}`}
                  accessibilityRole="button"
                  accessibilityLabel={`添加视频，${cell.label}仅作拍摄建议`}
                  onPress={() => addVideo(cell.slot)}
                  style={[
                    styles.square,
                    styles.center,
                    styles.dashed,
                    {
                      borderColor: c.border.subtle,
                      backgroundColor: c.background.page,
                    },
                  ]}
                >
                  <XhIcon name="plus" color={c.brand.primary} size={18} />
                  <Text style={[styles.tiny, brand]}>添加视频</Text>
                </Pressable>
              )}
            </View>
          ))}
        </View>
        <XhButton
          testID="dining-video-batch"
          label={choosing ? '正在选择…' : '添加更多视频'}
          variant="secondary"
          fullWidth
          disabled={choosing}
          onPress={() => addVideo(null)}
        />
        <Text style={[styles.foot, { color: c.text.muted }]}>
          超过9个自动扩展到「更多体验」。视频只给运营审核看。
        </Text>
      </Panel>

      <Panel
        step="04"
        title="体验照片"
        required
        right={
          <Text
            style={[styles.counter, brand, tag]}
          >{`${images.length} / ${rule.imagesMax}`}</Text>
        }
      >
        <Text
          style={[styles.small, muted]}
        >{`至少${rule.imagesMin}张，建议包含门头、环境和菜品。`}</Text>
        <View style={styles.grid3}>
          {images.map((img, i) => (
            <View key={`${img.localUri}-${i}`} style={styles.cell}>
              <View style={styles.square}>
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
                <RemoveDot
                  testID={`tip-image-remove-${i}`}
                  onPress={() => setImages(x => x.filter((_, j) => j !== i))}
                />
              </View>
            </View>
          ))}
          {images.length < rule.imagesMax ? (
            <View style={styles.cell}>
              <Pressable
                testID="tip-image-add"
                accessibilityRole="button"
                accessibilityLabel="添加照片"
                onPress={addImage}
                style={[
                  styles.square,
                  styles.center,
                  styles.dashed,
                  {
                    borderColor: c.border.subtle,
                    backgroundColor: c.background.page,
                  },
                ]}
              >
                <XhIcon name="plus" color={c.brand.primary} size={18} />
                <Text style={[styles.tiny, brand]}>添加照片</Text>
              </Pressable>
            </View>
          ) : null}
        </View>
      </Panel>

      <Panel step="05" title="补充描述" required>
        <Text style={[styles.small, muted]}>
          哪道菜值得点？口味、服务或环境有什么惊喜？写下你的亲身体验。
        </Text>
        <Input
          testID="tip-body"
          value={body}
          onChange={v => {
            setBody(v);
            setProblem(null);
          }}
          placeholder="从你最想推荐的一点开始写…"
          multiline
          minHeight={120}
        />
        <Text
          style={[styles.tiny, styles.right, { color: c.text.muted }]}
        >{`${tipForms.chars(body)}/${rule.bodyMax}`}</Text>
        <Text style={[styles.small, muted]}>人均（元，选填）</Text>
        <Input
          testID="tip-price"
          value={price}
          onChange={v => {
            setPrice(v);
            setProblem(null);
          }}
          numeric
        />
        <Text style={[styles.small, muted]}>推荐菜（选填）</Text>
        <Input
          testID="tip-extra"
          value={extra}
          onChange={v => {
            setExtra(v);
            setProblem(null);
          }}
          placeholder={`最想推荐哪一道？最多 ${EXTRA_MAX} 字`}
        />
      </Panel>

      {problem ? (
        <Text
          testID="tip-problem"
          style={[styles.small, { color: c.status.danger.onLight }]}
        >
          {problem}
        </Text>
      ) : null}
      <View style={[styles.panel, { backgroundColor: c.surface.default }]}>
        <XhButton
          testID="tip-submit"
          analyticsAction="action.rn.tip_submit"
          label={uploading ? '材料上传中…' : '提交报料'}
          fullWidth
          disabled={uploading}
          busy={submitting}
          onPress={submit}
        />
        <Text style={[styles.foot, styles.centerText, { color: c.text.muted }]}>
          提交后审核推荐理由、体验材料与补充描述，结果会发到消息盒子，也可在报料记录中查看。
        </Text>
      </View>
    </View>
  );
}

function Highlight({ text, keyword }: { text: string; keyword: string }) {
  const b = useBiz();
  const k = keyword.trim();
  const i = k ? text.toLowerCase().indexOf(k.toLowerCase()) : -1;
  return (
    <Text style={[styles.label, { color: b.c.text.primary }]}>
      {i < 0 ? (
        text
      ) : (
        <>
          {text.slice(0, i)}
          <Text style={{ color: b.c.brand.primary }}>
            {text.slice(i, i + k.length)}
          </Text>
          {text.slice(i + k.length)}
        </>
      )}
    </Text>
  );
}

function VideoTile({
  v,
  onRemove,
  onRetry,
  onReplace,
}: {
  v: DiningVideo;
  onRemove: () => void;
  onRetry: () => void;
  onReplace: () => void;
}) {
  const b = useBiz();
  const c = b.c;
  const failed = v.state === 'FAILED' || v.state === 'REMOVED';
  return (
    <View testID={`dining-video-${v.localId}`} style={styles.gap6}>
      <View style={styles.square}>
        <NetImage
          url={v.thumbnail}
          radius={b.theme.radius.sm}
          style={StyleSheet.absoluteFill}
        />
        {v.state === 'READY' && durationText(v.durationMs) ? (
          <Text
            style={[
              styles.duration,
              { color: c.text.primary, backgroundColor: c.surface.default },
            ]}
          >
            {durationText(v.durationMs)}
          </Text>
        ) : null}
        {v.state === 'UPLOADING' ||
        v.state === 'LOCAL' ||
        v.state === 'PROCESSING' ? (
          <View style={[StyleSheet.absoluteFill, styles.center]}>
            <Spinner size="small" />
          </View>
        ) : null}
        <RemoveDot
          testID={`dining-video-remove-${v.localId}`}
          onPress={onRemove}
        />
      </View>
      <Text
        style={[
          styles.tiny,
          { color: failed ? c.status.danger.onLight : c.text.muted },
        ]}
        numberOfLines={2}
      >
        {v.state === 'UPLOADING'
          ? `正在上传 ${v.progress}%`
          : failed
          ? v.error ?? videoStatusText(v.state, null)
          : videoStatusText(v.state, null)}
      </Text>
      <View style={[styles.bar, { backgroundColor: c.border.subtle }]}>
        <View
          style={[
            styles.barFill,
            {
              width: `${v.state === 'READY' ? 100 : v.progress}%`,
              backgroundColor: c.brand.primary,
            },
          ]}
        />
      </View>
      {failed || v.state === 'PROCESSING' ? (
        <Pressable testID={`dining-video-retry-${v.localId}`} onPress={onRetry}>
          <Text style={[styles.tiny, { color: c.brand.primary }]}>
            {v.state === 'PROCESSING' ? '刷新状态' : '重试上传'}
          </Text>
        </Pressable>
      ) : null}
      {v.state === 'READY' || failed ? (
        <Pressable onPress={onReplace}>
          <Text style={[styles.tiny, { color: c.brand.primary }]}>更换</Text>
        </Pressable>
      ) : null}
    </View>
  );
}

function RemoveDot({
  onPress,
  testID,
}: {
  onPress: () => void;
  testID: string;
}) {
  const b = useBiz();
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel="删除"
      onPress={onPress}
      style={styles.remove}
    >
      <View
        style={[
          styles.removeDot,
          { backgroundColor: alpha(b.c.surface.chrome, 0.75) },
        ]}
      >
        <XhIcon name="close" color={b.c.text.inverse} size={12} />
      </View>
    </Pressable>
  );
}

function Panel({
  step,
  title,
  required = false,
  hint,
  right,
  children,
}: {
  step: string;
  title: string;
  required?: boolean;
  hint?: string;
  right?: React.ReactNode;
  children: React.ReactNode;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <View style={[styles.panel, { backgroundColor: c.surface.default }]}>
      <View style={styles.row}>
        <Text
          style={[
            styles.step,
            {
              color: c.brand.primary,
              backgroundColor: c.background.accentSoft,
            },
          ]}
        >
          {step}
        </Text>
        <Text
          style={[styles.panelTitle, styles.fill, { color: c.text.primary }]}
        >
          {title}
          {required ? <Text style={{ color: c.brand.primary }}> *</Text> : null}
          {hint ? (
            <Text
              style={[
                styles.small,
                styles.regular,
                { color: c.text.secondary },
              ]}
            >
              {hint}
            </Text>
          ) : null}
        </Text>
        {right}
      </View>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  right: { textAlign: 'right' },
  barFill: { height: '100%' },
  regular: { fontWeight: '400' },
  form: { gap: 16 },
  hero: { gap: 8, paddingBottom: 4 },
  between: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  eyebrow: { fontSize: 12, lineHeight: 18, fontWeight: '600' },
  heroTitle: { fontSize: 16, lineHeight: 24, fontWeight: '600' },
  body13: { fontSize: 13, lineHeight: 20 },
  guide: { flexDirection: 'row', gap: 8, paddingTop: 4, flexWrap: 'wrap' },
  guideItem: {
    fontSize: 11,
    lineHeight: 16,
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 999,
    overflow: 'hidden',
  },
  panel: { padding: 16, borderRadius: 12, gap: 12 },
  step: {
    fontSize: 12,
    lineHeight: 16,
    fontWeight: '600',
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 8,
    overflow: 'hidden',
  },
  panelTitle: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  counter: {
    fontSize: 11,
    lineHeight: 16,
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 999,
    overflow: 'hidden',
  },
  fill: { flex: 1, minWidth: 0 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  gap6: { gap: 6 },
  searchRow: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  small: { fontSize: 12, lineHeight: 18 },
  tiny: { fontSize: 11, lineHeight: 16 },
  foot: { fontSize: 11, lineHeight: 16 },
  label: { fontSize: 13, lineHeight: 20, fontWeight: '600' },
  list: {
    borderWidth: StyleSheet.hairlineWidth,
    borderRadius: 12,
    overflow: 'hidden',
  },
  candidate: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
    padding: 12,
  },
  distance: {
    fontSize: 11,
    lineHeight: 16,
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 999,
    overflow: 'hidden',
  },
  selected: { padding: 12, borderRadius: 8, gap: 4 },
  grid2: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'space-between',
    rowGap: 8,
  },
  chip: {
    width: '48.5%',
    minHeight: 40,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
    paddingHorizontal: 8,
    borderWidth: 1,
    borderRadius: 8,
  },
  toggle: { alignItems: 'center', justifyContent: 'center', minHeight: 40 },
  summary: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    padding: 12,
    borderRadius: 8,
  },
  grid3: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'flex-start',
    columnGap: '3.5%',
    rowGap: 12,
  },
  cell: { width: '31%', gap: 6 },
  square: {
    width: '100%',
    aspectRatio: 1,
    borderRadius: 8,
    overflow: 'hidden',
  },
  dashed: { borderWidth: 1, borderStyle: 'dashed', gap: 6 },
  center: { alignItems: 'center', justifyContent: 'center' },
  centerText: { textAlign: 'center' },
  duration: {
    position: 'absolute',
    left: 4,
    bottom: 4,
    fontSize: 11,
    paddingHorizontal: 4,
    borderRadius: 4,
    overflow: 'hidden',
  },
  bar: { height: 4, borderRadius: 999, overflow: 'hidden' },
  remove: {
    position: 'absolute',
    top: 0,
    right: 0,
    width: 32,
    height: 32,
    alignItems: 'center',
    justifyContent: 'center',
  },
  removeDot: {
    width: 18,
    height: 18,
    borderRadius: 9,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
