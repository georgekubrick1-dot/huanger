import React from 'react';
import { StyleSheet, Text, View } from 'react-native';
import { bizApi, useLoadable } from '../../api';
import type { TipItem } from '../../api';
import { day } from '../../biz/copy';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import { NetImage, XhButton, XhTag } from '../../ui';
import { tipForms, tipLabel } from './tipForms';
import { isTestTip, tipTitle } from './tipPresentation';

/** 内容优先,审核结果只展示一次;不根据当前状态臆造审核历史。 */
export function TipDetailContent({
  tip: t,
  onRefresh,
}: {
  tip: TipItem;
  onRefresh: () => void;
}) {
  const b = useBiz();
  const c = b.c;
  const test = isTestTip(t);
  const canResubmit = t.canResubmit && t.kind != null && !t.resubmissionId;
  return (
    <>
      <View
        testID="tip-content"
        style={[styles.panel, { backgroundColor: c.surface.default }]}
      >
        <View style={styles.meta}>
          {t.kind ? (
            <Text style={[b.type.caption, { color: c.text.secondary }]}>
              {tipLabel(t.kind)}
            </Text>
          ) : null}
          <XhTag
            testID="tip-status"
            label={tipForms.statusLabel(t.status)}
            tone={
              t.status === 'ADOPTED'
                ? 'success'
                : t.status === 'SUBMITTED' || t.status === 'REVIEWING'
                ? 'accent'
                : 'neutral'
            }
          />
        </View>
        <Text style={[styles.title, { color: c.text.primary }]}>
          {tipTitle(t)}
        </Text>
        {test ? (
          <Text
            testID="tip-test-notice"
            style={[styles.body, { color: c.text.secondary }]}
          >
            这是一条功能测试投稿，不作为真实地点推荐。
          </Text>
        ) : (
          <>
            {t.address?.trim() ? (
              <Text style={[b.type.caption, { color: c.text.secondary }]}>
                {t.address}
              </Text>
            ) : null}
            <DetailLines tip={t} />
            {t.body.trim() ? (
              <Text style={[styles.body, { color: c.text.primary }]}>
                {t.body}
              </Text>
            ) : null}
            {t.images.length ? (
              <View testID="tip-photos" style={styles.photos}>
                {t.images.map(i => (
                  <View
                    key={i.mediaId}
                    style={
                      t.images.length === 1 ? styles.singlePhoto : styles.photo
                    }
                  >
                    <NetImage
                      url={i.url}
                      radius={b.theme.radius.md}
                      style={styles.image}
                      fallback={i.url == null ? '图片已失效' : undefined}
                    />
                  </View>
                ))}
              </View>
            ) : null}
          </>
        )}
        {day(t.createdAt) ? (
          <Text style={[b.type.hint, { color: c.text.muted }]}>{`提交于 ${day(
            t.createdAt,
          )}`}</Text>
        ) : null}
      </View>
      <View
        testID="tip-review"
        style={[styles.panel, { backgroundColor: c.surface.default }]}
      >
        <Text style={[styles.heading, { color: c.text.primary }]}>
          审核结果
        </Text>
        <Text style={[styles.body, { color: c.text.secondary }]}>
          {tipForms.statusHint(t) || '审核状态更新中，请稍后刷新。'}
        </Text>
        {!test && t.reviewNote?.trim() ? (
          <Text
            style={[styles.body, { color: c.text.primary }]}
          >{`审核说明：${t.reviewNote}`}</Text>
        ) : null}
        {t.reviewedAt && day(t.reviewedAt) ? (
          <Text style={[b.type.hint, { color: c.text.muted }]}>{`更新于 ${day(
            t.reviewedAt,
          )}`}</Text>
        ) : null}
      </View>
      <View style={styles.actions}>
        {canResubmit ? (
          <XhButton
            testID="tip-resubmit"
            analyticsAction="action.rn.tip_resubmit"
            label="修改后重新投稿"
            onPress={() => nav.open(bizPage.tipCompose(t.kind!, t.id))}
          />
        ) : null}
        {t.resubmissionId ? (
          <XhButton
            testID="tip-resubmission"
            analyticsAction="action.rn.tip_view_resubmission"
            label="查看新的投稿"
            onPress={() => nav.open(bizPage.tip(t.resubmissionId!))}
          />
        ) : null}
        <XhButton
          testID="tip-refresh"
          analyticsAction="action.rn.tip_refresh"
          label="刷新审核结果"
          variant="secondary"
          onPress={onRefresh}
        />
      </View>
    </>
  );
}

function DetailLines({ tip }: { tip: TipItem }) {
  const b = useBiz();
  const opts = useLoadable(() => bizApi.tipOptions(), [], {
    key: 'tip-options',
    persist: true,
  });
  const o = opts.value.kind === 'ready' ? opts.value.value : null;
  const d = tip.details;
  const lines: string[] = [];
  if (tip.kind === 'Dining') {
    const reasons = d.reasonCodes.flatMap(code => {
      const reason = o?.reasons.find(r => r.code === code);
      return reason ? [reason.name] : [];
    });
    if (reasons.length) lines.push(`推荐理由：${reasons.join('、')}`);
    if (d.perPersonCents != null)
      lines.push(`人均：${tipForms.yuan(d.perPersonCents)} 元`);
    if (d.recommendedDishes?.trim())
      lines.push(`推荐菜：${d.recommendedDishes}`);
  } else if (tip.kind === 'Fun') {
    const category = o?.categories.find(x => x.code === d.categoryCode);
    if (category) lines.push(`场所分类：${category.name}`);
    if (d.ticketCents != null)
      lines.push(
        d.ticketCents === 0
          ? '门票：免费'
          : `门票：${tipForms.yuan(d.ticketCents)} 元`,
      );
  } else if (tip.kind === 'Photo' && d.bestTime?.trim()) {
    lines.push(`最佳拍摄时间：${d.bestTime}`);
  }
  return (
    <>
      {lines.map(line => (
        <Text
          key={line}
          style={[b.type.caption, { color: b.c.text.secondary }]}
        >
          {line}
        </Text>
      ))}
    </>
  );
}

const styles = StyleSheet.create({
  panel: { padding: 18, borderRadius: 18, gap: 10 },
  meta: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 12,
  },
  title: { fontSize: 22, lineHeight: 30, fontWeight: '600' },
  heading: { fontSize: 16, lineHeight: 24, fontWeight: '600' },
  body: { fontSize: 14, lineHeight: 24 },
  photos: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  singlePhoto: { width: '100%', aspectRatio: 1.5, overflow: 'hidden' },
  photo: { width: '31%', aspectRatio: 1, overflow: 'hidden' },
  image: { width: '100%', height: '100%' },
  actions: { gap: 10, marginTop: 4 },
});
