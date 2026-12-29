import React from 'react';
import { ScrollView, StyleSheet, Text, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { XhBackButton } from '../../ui';

/**
 * 大赛图文页(保姆攻略 XhCampaignGuide、详细规则 XhCampaignRules)共用的排版:深紫底、顶栏返回 + 标题、
 * 标题层级、段落、编号 / 圆点列表、提示框、表格。
 */

export const C = {
  page: '#120a2e',
  card: 'rgba(255,255,255,0.06)',
  border: 'rgba(201,162,255,0.28)',
  text: '#ffffff',
  sub: 'rgba(255,255,255,0.78)',
  muted: 'rgba(255,255,255,0.55)',
  accent: '#c9a2ff',
  hot: '#e6ff3d',
  tip: 'rgba(142,16,238,0.28)',
  headBg: 'rgba(142,16,238,0.35)',
};

/** 整页:可滚动正文 + 压在顶上的返回栏。 */
export function DocPage({
  testID,
  barTitle,
  children,
}: {
  testID: string;
  barTitle: string;
  children: React.ReactNode;
}) {
  const insets = useSafeAreaInsets();
  return (
    <View style={styles.page} testID={testID}>
      <ScrollView
        contentContainerStyle={[
          styles.content,
          {
            paddingTop: insets.top + 56,
            paddingBottom: insets.bottom + 32,
          },
        ]}
      >
        {children}
      </ScrollView>
      <View style={[styles.topBar, { paddingTop: insets.top }]}>
        <XhBackButton appearance="overlay" />
        <Text style={styles.topTitle}>{barTitle}</Text>
        <View style={styles.topSide} />
      </View>
    </View>
  );
}

export function Title({ children }: { children: React.ReactNode }) {
  return <Text style={styles.title}>{children}</Text>;
}
export function Lead({ children }: { children: React.ReactNode }) {
  return <Text style={styles.lead}>{children}</Text>;
}
export function H1({ children }: { children: React.ReactNode }) {
  return <Text style={styles.h1}>{children}</Text>;
}
export function H2({ children }: { children: React.ReactNode }) {
  return <Text style={styles.h2}>{children}</Text>;
}
export function H3({ children }: { children: React.ReactNode }) {
  return <Text style={styles.h3}>{children}</Text>;
}
export function P({ children }: { children: React.ReactNode }) {
  return <Text style={styles.p}>{children}</Text>;
}
export function B({ children }: { children: React.ReactNode }) {
  return <Text style={styles.b}>{children}</Text>;
}
export function Li({ n, children }: { n: number; children: React.ReactNode }) {
  return (
    <View style={styles.li}>
      <Text style={[styles.p, styles.liMark]}>{n}.</Text>
      <Text style={[styles.p, styles.grow]}>{children}</Text>
    </View>
  );
}
export function Dot({ children }: { children: React.ReactNode }) {
  return (
    <View style={styles.li}>
      <Text style={[styles.p, styles.liMark]}>•</Text>
      <Text style={[styles.p, styles.grow]}>{children}</Text>
    </View>
  );
}
export function Tip({ children }: { children: React.ReactNode }) {
  return (
    <View style={styles.tip}>
      <Text style={styles.p}>{children}</Text>
    </View>
  );
}
/** 表格:默认两列 1:2.6,三列 1.1:2:1(三列时最后一列高亮);[flex] 自定列宽比例。 */
export function Table({
  head,
  rows,
  flex = head.length === 3 ? [1.1, 2, 1] : [1, 2.6],
}: {
  head: string[];
  rows: string[][];
  flex?: number[];
}) {
  return (
    <View style={styles.table}>
      <View style={[styles.tr, styles.th]}>
        {head.map((h, i) => (
          <Text key={h} style={[styles.td, styles.thText, { flex: flex[i] }]}>
            {h}
          </Text>
        ))}
      </View>
      {rows.map((r, ri) => (
        <View key={r[0]} style={[styles.tr, ri % 2 === 1 && styles.trAlt]}>
          {r.map((c, i) => (
            <Text
              key={i}
              style={[
                styles.td,
                { flex: flex[i] },
                i === r.length - 1 && head.length === 3 && styles.hot,
              ]}
            >
              {c}
            </Text>
          ))}
        </View>
      ))}
    </View>
  );
}
/** 一问一答。 */
export function Faq({ q, a }: { q: string; a: string }) {
  return (
    <View style={styles.faq}>
      <Text style={styles.q}>Q：{q}</Text>
      <Text style={styles.p}>{a}</Text>
    </View>
  );
}
export function Foot({ children }: { children: React.ReactNode }) {
  return <Text style={styles.foot}>{children}</Text>;
}

export const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: C.page },
  content: { paddingHorizontal: 16 },
  topBar: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 12,
    paddingBottom: 6,
    backgroundColor: C.page,
  },
  topTitle: {
    flex: 1,
    textAlign: 'center',
    color: C.text,
    fontSize: 17,
    fontWeight: '700',
  },
  topSide: { width: 40 },
  title: {
    color: C.text,
    fontSize: 21,
    fontWeight: '900',
    textAlign: 'center',
    marginTop: 8,
  },
  lead: { color: C.accent, fontSize: 14, textAlign: 'center', marginTop: 6 },
  h1: {
    color: C.hot,
    fontSize: 19,
    fontWeight: '900',
    marginTop: 28,
    marginBottom: 10,
  },
  h2: {
    color: C.text,
    fontSize: 16,
    fontWeight: '800',
    marginTop: 16,
    marginBottom: 8,
  },
  h3: {
    color: C.accent,
    fontSize: 15,
    fontWeight: '700',
    marginTop: 14,
    marginBottom: 6,
  },
  p: { color: C.sub, fontSize: 14, lineHeight: 22, marginBottom: 6 },
  b: { color: C.text, fontWeight: '700' },
  li: { flexDirection: 'row' },
  liMark: { width: 20, color: C.accent },
  grow: { flex: 1 },
  pic: { borderRadius: 10, marginVertical: 10, alignSelf: 'center' },
  tip: {
    backgroundColor: C.tip,
    borderLeftWidth: 3,
    borderLeftColor: C.hot,
    borderRadius: 8,
    paddingHorizontal: 12,
    paddingTop: 8,
    paddingBottom: 2,
    marginVertical: 8,
  },
  table: {
    borderWidth: 1,
    borderColor: C.border,
    borderRadius: 10,
    overflow: 'hidden',
    marginVertical: 8,
  },
  tr: { flexDirection: 'row' },
  trAlt: { backgroundColor: C.card },
  th: { backgroundColor: C.headBg },
  td: {
    color: C.sub,
    fontSize: 13,
    lineHeight: 19,
    paddingHorizontal: 8,
    paddingVertical: 8,
  },
  thText: { color: C.text, fontWeight: '700' },
  hot: { color: C.hot, fontWeight: '700' },
  faq: { marginBottom: 8 },
  q: { color: C.text, fontSize: 14, fontWeight: '700', marginBottom: 4 },
  foot: { color: C.muted, fontSize: 12, marginTop: 20, textAlign: 'center' },
});
