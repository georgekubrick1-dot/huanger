import React from 'react';
import {
  Modal,
  Pressable,
  ScrollView,
  StyleSheet as S,
  Text,
  View,
} from 'react-native';
import { NavigationButton } from '../../../vendor/xianhuang/design-rn/src';
import { NetImage, toast } from '../../ui';

type Row = {
  id: string;
  name: string;
  image?: string;
  desc: string;
  price?: string;
  quantity: number;
};
type Colors = {
  dark: boolean;
  page: string;
  card: string;
  ink: string;
  muted: string;
};
const orange = '#FD6715';
export function ShopCartSheet({
  rows,
  c,
  close,
  change,
}: {
  rows: Row[];
  c: Colors;
  close: () => void;
  change: (dishId: string, delta: number) => void;
}) {
  const ink = { color: c.ink },
    muted = { color: c.muted },
    card = { backgroundColor: c.card },
    line = { borderColor: c.dark ? '#383636' : '#EEEAE5' };
  const count = rows.reduce((a, r) => a + r.quantity, 0);
  const cents = (r: Row) =>
    r.price === undefined
      ? null
      : Math.round(Number(r.price) * 100) * r.quantity;
  const money = (v: number | null) =>
    v === null ? '待确认' : `¥${(v / 100).toFixed(2)}`;
  const total = rows.reduce<number | null>((a, r) => {
    const v = cents(r);
    return a === null || v === null ? null : a + v;
  }, 0);
  return (
    <Modal visible animationType="slide" onRequestClose={close}>
      <View style={[s.page, { backgroundColor: c.page }]}>
        <View style={s.nav}>
          <NavigationButton icon="back" label="返回店铺" onPress={close} />
        </View>
        <ScrollView contentContainerStyle={s.content}>
          <View style={[s.card, card]}>
            <View style={s.row}>
              <View style={s.mark} />
              <Text style={[s.heading, ink]}>点单清单</Text>
            </View>
            {!count && <Text style={[s.empty, muted]}>购物车暂无菜品</Text>}
            {rows.map(r => (
              <View key={r.id} style={[s.item, line]}>
                <View style={s.product}>
                  {r.image ? (
                    <NetImage
                      url={r.image}
                      radius={12}
                      style={s.photo}
                      accessibilityLabel={r.name}
                    />
                  ) : (
                    <View style={[s.photo, { backgroundColor: c.page }]} />
                  )}
                  <View style={s.flex}>
                    <Text style={[s.name, ink]}>{r.name}</Text>
                    {!!r.desc && (
                      <Text numberOfLines={2} style={[s.small, muted]}>
                        {r.desc}
                      </Text>
                    )}
                  </View>
                </View>
                <View style={s.row}>
                  <View style={s.flex}>
                    <Text style={[s.small, muted]}>小计</Text>
                    <Text style={s.amount}>{money(cents(r))}</Text>
                  </View>
                  <View style={[s.stepper, { backgroundColor: c.page }]}>
                    {[-1, 0, 1].map(delta =>
                      delta === 0 ? (
                        <View
                          key={delta}
                          style={[s.step, c.dark ? fills.dark : fills.light]}
                        >
                          <Text style={ink}>{r.quantity}</Text>
                        </View>
                      ) : (
                        <Pressable
                          key={delta}
                          style={s.step}
                          accessibilityRole="button"
                          accessibilityLabel={`${delta < 0 ? '减少' : '增加'}${
                            r.name
                          }`}
                          onPress={() => change(r.id, delta)}
                        >
                          <Text style={[s.sign, ink]}>
                            {delta < 0 ? '−' : '+'}
                          </Text>
                        </Pressable>
                      ),
                    )}
                  </View>
                </View>
              </View>
            ))}
          </View>
        </ScrollView>
        <View style={[s.footer, card, line]}>
          <View style={s.flex}>
            <Text style={[s.small, muted]}>{count} 件 · 合计</Text>
            <Text style={s.total}>{money(total)}</Text>
          </View>
          <Pressable
            disabled={!count}
            accessibilityRole="button"
            style={[s.checkout, !count && s.disabled]}
            onPress={() => toast('本店暂未开通在线结算')}
          >
            <Text style={s.cta}>去结算</Text>
          </Pressable>
        </View>
      </View>
    </Modal>
  );
}
const fills = S.create({
  dark: { backgroundColor: '#473328' },
  light: { backgroundColor: '#FFF0E7' },
});
const s = S.create({
  page: { flex: 1 },
  nav: { height: 54, paddingHorizontal: 16, justifyContent: 'center' },
  content: { padding: 16, paddingTop: 8 },
  card: { padding: 16, borderRadius: 20 },
  row: { flexDirection: 'row', alignItems: 'center' },
  product: { flexDirection: 'row', gap: 12, marginBottom: 12 },
  photo: { width: 70, height: 70, borderRadius: 12 },
  flex: { flex: 1 },
  mark: {
    height: 16,
    width: 3,
    backgroundColor: orange,
    borderRadius: 2,
    marginRight: 7,
  },
  heading: { flex: 1, fontSize: 15, fontWeight: '600' },
  small: { fontSize: 12 },
  empty: { textAlign: 'center', padding: 24 },
  item: {
    paddingTop: 22,
    paddingBottom: 14,
    borderBottomWidth: S.hairlineWidth,
  },
  name: { fontSize: 16, fontWeight: '600', marginBottom: 4 },
  amount: { fontSize: 17, fontWeight: '600', color: orange },
  stepper: {
    flexDirection: 'row',
    borderRadius: 10,
    overflow: 'hidden',
    gap: 2,
  },
  step: {
    minWidth: 44,
    height: 44,
    justifyContent: 'center',
    alignItems: 'center',
  },
  sign: { fontSize: 24 },
  footer: {
    borderTopWidth: S.hairlineWidth,
    paddingHorizontal: 16,
    paddingVertical: 10,
    flexDirection: 'row',
    alignItems: 'center',
  },
  total: { fontSize: 24, color: orange, fontWeight: '600' },
  checkout: {
    backgroundColor: orange,
    borderRadius: 12,
    paddingHorizontal: 28,
    minHeight: 46,
    justifyContent: 'center',
  },
  cta: { fontSize: 16, fontWeight: '600', color: '#fff' },
  disabled: { opacity: 0.45 },
});
