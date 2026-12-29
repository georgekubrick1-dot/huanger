import React from 'react';
import {
  Modal,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useBiz } from '../../theme';
import type { RouteNodeItem } from '../../api';
import * as copy from '../../biz/copy';
import { NetImage, XhIcon, XhIconButton, useScrimColor } from '../../ui';
import type { XhIconName } from '../../ui';

/*
 * 站点详情卡,照小程序 `route/components/route-node-detail-popup`(只读那一版):
 * 封面(没图时图标占位)、站点类型、站名、说明、地址,「行程信息」里计划到达和停留时长(没有写「待确认」)。
 * 店铺站点是居中的对话框,其他站点是底部弹层(同小程序 presentation dialog / sheet),高度都是屏高 72%。
 * 小程序卡里还有「包含餐品」,路线接口目前没给餐品,这一块先不画。
 */

export const isShopNode = (n: Pick<RouteNodeItem, 'type'>) =>
  n.type?.toUpperCase() === 'SHOP';

function kindOf(n: RouteNodeItem): { label: string; icon: XhIconName } {
  switch (n.type?.toUpperCase()) {
    case 'SHOP':
      return { label: '商店站点', icon: 'order' };
    case 'HOTEL':
      return { label: '酒店站点', icon: 'home' };
    case 'SCENIC':
      return { label: '景点站点', icon: 'location' };
    default:
      return { label: '自定义地点', icon: 'location' };
  }
}

export function StopSheet({
  node,
  onClose,
}: {
  node: RouteNodeItem | null;
  onClose: () => void;
}) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const { width, height } = useWindowDimensions();
  const dialog = node != null && isShopNode(node);
  const h = Math.round(height * 0.72);
  const scrim = useScrimColor(node != null, b.c.backdrop);
  return (
    <Modal
      visible={node != null}
      transparent
      animationType="fade"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={onClose}
    >
      <View
        style={[
          styles.root,
          dialog ? styles.rootDialog : styles.rootSheet,
          { backgroundColor: scrim },
        ]}
      >
        <Pressable
          testID="route-stop-sheet-backdrop"
          accessibilityRole="button"
          accessibilityLabel="关闭站点详情"
          onPress={onClose}
          style={StyleSheet.absoluteFill}
        />
        {node ? (
          <View
            testID={dialog ? 'route-stop-dialog' : 'route-stop-sheet'}
            accessibilityViewIsModal
            accessibilityLabel={`${node.title}站点详情`}
            style={[
              styles.card,
              { height: h, backgroundColor: b.c.surface.default },
              dialog
                ? {
                    width: width - b.theme.spacing.lg * 2,
                    borderRadius: b.theme.radius.lg,
                  }
                : {
                    width,
                    borderTopLeftRadius: b.theme.radius.xxl,
                    borderTopRightRadius: b.theme.radius.xxl,
                  },
            ]}
          >
            <ScrollView
              contentContainerStyle={[
                styles.content,
                {
                  padding: b.theme.spacing.lg,
                  paddingTop: dialog
                    ? b.theme.spacing.xxl + b.theme.spacing.sm
                    : b.theme.spacing.xxl,
                  paddingBottom:
                    b.theme.spacing.lg + (dialog ? 0 : insets.bottom),
                  gap: b.theme.spacing.md,
                },
              ]}
              showsVerticalScrollIndicator={false}
            >
              <Body node={node} />
            </ScrollView>
            <View style={styles.close}>
              <XhIconButton
                testID="route-stop-sheet-close"
                icon="close"
                label="关闭"
                color={b.c.text.secondary}
                onPress={onClose}
              />
            </View>
          </View>
        ) : null}
      </View>
    </Modal>
  );
}

function Body({ node }: { node: RouteNodeItem }) {
  const b = useBiz();
  const kind = kindOf(node);
  const arrive = copy.clock(node.startAt);
  const stay =
    node.durationMin != null && node.durationMin > 0
      ? `约 ${node.durationMin} 分钟`
      : copy.TBD;
  const note = node.note?.trim() || null;
  const address = node.address?.trim() || null;
  return (
    <>
      {node.coverUrl ? (
        <NetImage
          url={node.coverUrl}
          radius={b.theme.radius.lg}
          accessibilityLabel={node.title}
          style={styles.cover}
        />
      ) : (
        <View
          testID="route-stop-sheet-cover-fallback"
          style={[
            styles.cover,
            styles.center,
            {
              borderRadius: b.theme.radius.lg,
              backgroundColor: b.c.background.accentSoft,
            },
          ]}
        >
          <XhIcon name={kind.icon} color={b.c.brand.primary} size={36} />
        </View>
      )}
      <View style={styles.kind}>
        <XhIcon name={kind.icon} color={b.c.text.accent} size={14} />
        <Text style={[styles.kindText, { color: b.c.text.accent }]}>
          {kind.label}
        </Text>
      </View>
      <Text
        style={[
          b.theme.typography.section,
          styles.title,
          { color: b.c.text.primary },
        ]}
      >
        {node.title}
      </Text>
      {note ? (
        <Text style={[styles.desc, { color: b.c.text.secondary }]}>{note}</Text>
      ) : null}
      {address ? (
        <View style={styles.address}>
          <XhIcon name="location" color={b.c.text.muted} size={14} />
          <Text style={[styles.addressText, { color: b.c.text.muted }]}>
            {address}
          </Text>
        </View>
      ) : null}
      <Text
        style={[
          b.theme.typography.section,
          styles.section,
          { color: b.c.text.primary },
        ]}
      >
        行程信息
      </Text>
      <View
        style={[
          styles.facts,
          {
            padding: b.theme.spacing.md,
            gap: b.theme.spacing.lg,
            borderRadius: b.theme.radius.md,
            backgroundColor: b.c.background.page,
            borderColor: b.c.border.subtle,
          },
        ]}
      >
        <Fact label="计划到达" value={arrive ?? copy.TBD} />
        <Fact label="停留时长" value={stay} />
      </View>
    </>
  );
}

function Fact({ label, value }: { label: string; value: string }) {
  const b = useBiz();
  return (
    <View style={styles.fact}>
      <View
        style={[
          styles.factIcon,
          styles.center,
          { backgroundColor: b.c.background.accentSoft },
        ]}
      >
        <XhIcon name="clock" color={b.c.text.accent} size={16} />
      </View>
      <View>
        <Text style={[styles.factLabel, { color: b.c.text.secondary }]}>
          {label}
        </Text>
        <Text style={[styles.factValue, { color: b.c.text.primary }]}>
          {value}
        </Text>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, alignItems: 'center' },
  rootDialog: { justifyContent: 'center' },
  rootSheet: { justifyContent: 'flex-end' },
  card: { overflow: 'hidden' },
  content: {},
  close: { position: 'absolute', top: 4, right: 4 },
  center: { alignItems: 'center', justifyContent: 'center' },
  cover: { width: '100%', height: 180 },
  kind: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  kindText: { fontSize: 13, lineHeight: 18, fontWeight: '500' },
  title: { paddingRight: 32, fontWeight: '600' },
  desc: { fontSize: 14, lineHeight: 26 },
  address: { flexDirection: 'row', alignItems: 'flex-start', gap: 4 },
  addressText: { flex: 1, fontSize: 13, lineHeight: 18 },
  section: { marginTop: 8, fontWeight: '600' },
  facts: { borderWidth: StyleSheet.hairlineWidth },
  fact: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  factIcon: { width: 32, height: 32, borderRadius: 16 },
  factLabel: { fontSize: 12, lineHeight: 16 },
  factValue: { marginTop: 4, fontSize: 13, lineHeight: 18, fontWeight: '500' },
});
