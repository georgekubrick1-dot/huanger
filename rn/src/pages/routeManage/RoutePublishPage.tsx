import React, { useEffect, useRef, useState } from 'react';
import {
  ScrollView,
  StyleSheet,
  Switch,
  Text,
  TextInput,
  View,
} from 'react-native';
import type { KeyboardTypeOptions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useBiz } from '../../theme';
import { bizApi, errorText, newIdempotencyKey, useLoadable } from '../../api';
import type { RouteItem } from '../../api';
import { nav } from '../../nav';
import * as copy from '../../biz/copy';
import { LoadableView, XhButton, XhChip, XhTopBar, toast } from '../../ui';
import { Stepper } from '../../../vendor/xianhuang/design-rn/src';
import { EMPTY_INPUT, PublishRules, needsGeocode } from './publishRules';
import type { PublishInput } from './publishRules';

/**
 * 发布本人草稿,照 Compose `RoutePublishScreen` + `RoutePublishState`:取路线 → 填表(人数、集合地点从站点里选或手填、
 * 集合时间、报名截止、报名要求、要不要审核)→ 手填地点先查坐标 → 发布;成功提示「已发布，开始招募」并退回详情。
 * 同一份内容重试用同一个幂等键,改了内容换新的。登记名 XhRoutePublish,props `{ id }`。
 */
export function RoutePublishPage({ id }: { id: string }) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const { value, reload } = useLoadable(() => bizApi.route(id), [id]);
  const [input, setInput] = useState<PublishInput>(EMPTY_INPUT);
  const [busy, setBusy] = useState(false);
  const busyRef = useRef(false);
  const key = useRef(newIdempotencyKey());
  const route = value.kind === 'ready' ? value.value.route : null;
  // 已记订单的实付合计(代买路线发布前可能还没有;取不到当 0)
  const [paid, setPaid] = useState(0);
  useEffect(() => {
    if (route?.costMode !== 'ORGANIZER_PAYS') {
      return;
    }
    bizApi.routeOrders(id).then(
      o => setPaid(o.totalPaidCents),
      () => {},
    );
  }, [id, route?.costMode]);
  useEffect(() => {
    if (route) {
      setInput(PublishRules.defaults(route));
      key.current = newIdempotencyKey();
    }
  }, [route]);

  const edit = (f: (i: PublishInput) => PublishInput) => {
    setInput(f);
    key.current = newIdempotencyKey();
  };

  const publish = async (r: RouteItem) => {
    if (busyRef.current) {
      return;
    }
    busyRef.current = true;
    setBusy(true);
    try {
      const i = input;
      const coords =
        needsGeocode(r, i) && i.meetingName.trim()
          ? await bizApi
              .geocode(i.meetingName.trim(), r.cityName)
              .catch(() => null)
          : null;
      const built = PublishRules.build(r, i, coords);
      if ('error' in built) {
        toast(built.error);
        return;
      }
      try {
        await bizApi.publishRoute(id, built.form, key.current);
        toast('已发布到今日路线，开始招募');
        nav.back();
      } catch (e) {
        toast(errorText(e));
      }
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  };

  return (
    <View
      testID="route-publish-page"
      style={[styles.page, { backgroundColor: b.c.background.page }]}
    >
      <XhTopBar title={copy.PUBLISH_PAGE_TITLE} />
      <View style={styles.fill}>
        <LoadableView value={value} onRetry={reload}>
          {d => {
            const r = d.route;
            const stops = r.nodes
              .map((n, i) => ({ n, i }))
              .filter(({ n }) => n.lat != null && n.lng != null);
            return (
              <View style={styles.fill}>
                <ScrollView
                  testID="route-publish"
                  style={styles.fill}
                  contentContainerStyle={styles.content}
                  keyboardShouldPersistTaps="handled"
                >
                  <Text numberOfLines={2} style={b.type.title}>
                    {r.title}
                  </Text>
                  <View style={styles.partyRow}>
                    <Text style={[b.type.body, styles.semibold, styles.fill]}>
                      人数上限（含你自己，2–6）
                    </Text>
                    <View testID="publish-max">
                      <Stepper
                        value={PublishRules.clampParty(
                          Number(input.maxParticipants) || PublishRules.MIN,
                        )}
                        min={PublishRules.MIN}
                        max={PublishRules.MAX}
                        onChange={({ value: n }) =>
                          edit(x => ({ ...x, maxParticipants: String(n) }))
                        }
                      />
                    </View>
                  </View>
                  <Text style={[b.type.body, styles.semibold]}>集合地点</Text>
                  {stops.length ? (
                    <>
                      <Text style={b.type.hint}>从路线站点里选</Text>
                      <View style={styles.chips}>
                        {stops.map(({ n, i }) => (
                          <XhChip
                            key={i}
                            testID={`publish-stop-${i}`}
                            label={`${i + 1}. ${n.title}`}
                            selected={input.stopIndex === i}
                            onPress={() =>
                              edit(x => ({
                                ...x,
                                stopIndex: x.stopIndex === i ? null : i,
                              }))
                            }
                          />
                        ))}
                      </View>
                    </>
                  ) : null}
                  <Field
                    testID="publish-place"
                    label={
                      stops.length
                        ? '或者手动填写（不选站点时用）'
                        : '集合地点名称'
                    }
                    value={input.meetingName}
                    onChange={v =>
                      edit(x => ({
                        ...x,
                        meetingName: v.slice(0, PublishRules.NAME_MAX),
                        stopIndex: v.trim() ? null : x.stopIndex,
                      }))
                    }
                  />
                  <Field
                    testID="publish-meet"
                    label="集合时间（如 2026-11-08 09:00）"
                    value={input.meetingAt}
                    onChange={v =>
                      edit(x => ({ ...x, meetingAt: v.slice(0, 16) }))
                    }
                  />
                  <Field
                    testID="publish-deadline"
                    label="报名截止（不晚于集合时间）"
                    value={input.deadline}
                    onChange={v =>
                      edit(x => ({ ...x, deadline: v.slice(0, 16) }))
                    }
                  />
                  <Field
                    testID="publish-requirements"
                    label="报名要求（可不填）"
                    value={input.requirements}
                    multiline
                    onChange={v =>
                      edit(x => ({
                        ...x,
                        requirements: v.slice(0, PublishRules.REQ_MAX),
                      }))
                    }
                  />
                  <View style={styles.switchRow}>
                    <View style={styles.fill}>
                      <Text style={b.type.body}>报名需要我审核</Text>
                      <Text style={b.type.hint}>
                        {input.requiresApproval
                          ? '别人报名后你通过了才算加入'
                          : '报名即加入，满员为止'}
                      </Text>
                    </View>
                    <Switch
                      testID="publish-approval"
                      accessibilityLabel="报名需要我审核"
                      value={input.requiresApproval}
                      onValueChange={on =>
                        edit(x => ({ ...x, requiresApproval: on }))
                      }
                      trackColor={{
                        false: b.c.surface.neutral,
                        true: b.c.brand.primarySoft,
                      }}
                      thumbColor={
                        input.requiresApproval
                          ? b.c.brand.strong
                          : b.c.surface.default
                      }
                    />
                  </View>
                  <Field
                    testID="publish-note"
                    label="集合说明（可不填，只有成员能看到）"
                    value={input.meetingNote}
                    multiline
                    onChange={v =>
                      edit(x => ({
                        ...x,
                        meetingNote: v.slice(0, PublishRules.NOTE_MAX),
                      }))
                    }
                  />
                  <Text style={[b.type.body, styles.semibold]}>费用方式</Text>
                  <View style={styles.chips}>
                    <XhChip
                      testID="publish-cost-self"
                      label="各自付"
                      selected={input.costMode === 'SELF_PAY'}
                      onPress={() =>
                        edit(x => ({ ...x, costMode: 'SELF_PAY' }))
                      }
                    />
                    <XhChip
                      testID="publish-cost-organizer"
                      label="发起人代买、大家 AA"
                      selected={input.costMode === 'ORGANIZER_PAYS'}
                      onPress={() =>
                        edit(x => ({ ...x, costMode: 'ORGANIZER_PAYS' }))
                      }
                    />
                  </View>
                  {input.costMode === 'ORGANIZER_PAYS' ? (
                    <View testID="publish-split" style={styles.field}>
                      <Text style={b.type.hint}>
                        勾选你先替大家买好的站，没勾的站显示「{copy.PAY_AT_SHOP}
                        」
                      </Text>
                      <View style={styles.chips}>
                        {r.nodes.map((n, i) => {
                          const on = input.prepaidStops.includes(n.sortOrder);
                          return (
                            <XhChip
                              key={i}
                              testID={`publish-prepaid-${n.sortOrder}`}
                              label={`${i + 1}. ${n.title}${
                                on ? '' : ` · ${copy.PAY_AT_SHOP}`
                              }`}
                              selected={on}
                              onPress={() =>
                                edit(x => ({
                                  ...x,
                                  prepaidStops: on
                                    ? x.prepaidStops.filter(
                                        s => s !== n.sortOrder,
                                      )
                                    : [...x.prepaidStops, n.sortOrder],
                                }))
                              }
                            />
                          );
                        })}
                      </View>
                      <Field
                        testID="publish-price"
                        label={priceLabel(paid, input.maxParticipants)}
                        value={input.price}
                        keyboard="decimal-pad"
                        onChange={v =>
                          edit(x => ({
                            ...x,
                            price: v.replace(/[^\d.]/g, '').slice(0, 9),
                          }))
                        }
                      />
                      <Text testID="publish-split-rule" style={b.type.hint}>
                        {copy.SPLIT_RULE}
                      </Text>
                    </View>
                  ) : null}
                  <Text style={b.type.hint}>
                    发布后路线会出现在闲晃「发现 ›
                    今日路线」，闲晃里的人都能看到并报名；发布后不能再改路线内容。
                  </Text>
                </ScrollView>
                <View
                  style={[styles.bottom, { paddingBottom: 16 + insets.bottom }]}
                >
                  <XhButton
                    testID="publish-submit"
                    label={copy.PUBLISH_TO_XIANHUANG}
                    fullWidth
                    busy={busy}
                    onPress={() => publish(r)}
                  />
                </View>
              </View>
            );
          }}
        </LoadableView>
      </View>
    </View>
  );
}

/** 每人金额的标签:写清默认怎么算(已付合计 ÷ 满员人数)。 */
function priceLabel(paidCents: number, max: string): string {
  const n = Number(max);
  const d = PublishRules.defaultPrice(paidCents, n);
  return d != null
    ? `每人金额（元，可改；默认 ${copy.yuan(paidCents)} ÷ ${n} 人 = ${copy.yuan(
        d,
      )}）`
    : '每人金额（元，可不填；记了订单后按实付合计 ÷ 满员人数自动算）';
}

/** 带标签的输入框(同 Compose `OutlinedTextField` 的 label 在框上面)。 */
function Field({
  label,
  value,
  onChange,
  keyboard,
  multiline = false,
  testID,
}: {
  label: string;
  value: string;
  onChange: (v: string) => void;
  keyboard?: KeyboardTypeOptions;
  multiline?: boolean;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <View style={styles.field}>
      <Text style={b.type.caption}>{label}</Text>
      <TextInput
        testID={testID}
        accessibilityLabel={label}
        value={value}
        onChangeText={onChange}
        keyboardType={keyboard}
        multiline={multiline}
        selectionColor={c.brand.primary}
        cursorColor={c.brand.primary}
        placeholderTextColor={c.text.muted}
        style={[
          b.type.body,
          styles.input,
          multiline && styles.inputMulti,
          {
            backgroundColor: c.surface.default,
            borderColor: c.border.subtle,
            borderRadius: b.theme.radius.md,
          },
        ]}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1 },
  fill: { flex: 1 },
  content: { padding: 16, gap: 14 },
  semibold: { fontWeight: '600' },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  partyRow: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  switchRow: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  bottom: { paddingHorizontal: 16, paddingTop: 16 },
  field: { gap: 6 },
  input: {
    borderWidth: 1,
    paddingHorizontal: 12,
    paddingVertical: 10,
    minHeight: 48,
  },
  inputMulti: { minHeight: 72, textAlignVertical: 'top' },
});
