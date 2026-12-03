import React, { useEffect, useState } from 'react';
import {
  Modal,
  Pressable,
  StyleSheet,
  Text,
  TextInput,
  View,
  useWindowDimensions,
} from 'react-native';
import { useBiz } from '../../theme';
import { REPORT_REASON_LABEL } from '../../api';
import type { ReportReason } from '../../api';
import { XhButton, useScrimColor } from '../../ui';

const REASONS = Object.keys(REPORT_REASON_LABEL) as ReportReason[];

/**
 * 举报这条路线,照 Compose `ReportDialog`:单选理由(垃圾广告、色情低俗、辱骂骚扰、诈骗、违法违规、其他),
 * 可补充说明(最多 500 字);没选理由时「提交」不可点。外观同公共 `XhDialog`(那边没有单选列表,放在本页)。
 */
export function ReportDialog({
  open,
  onClose,
  onReport,
}: {
  open: boolean;
  onClose: () => void;
  onReport: (reason: ReportReason, description: string) => void;
}) {
  const b = useBiz();
  const c = b.c;
  const scrim = useScrimColor(open, c.backdrop);
  const { width } = useWindowDimensions();
  const [reason, setReason] = useState<ReportReason | null>(null);
  const [desc, setDesc] = useState('');
  useEffect(() => {
    if (open) {
      setReason(null);
      setDesc('');
    }
  }, [open]);
  return (
    <Modal
      visible={open}
      transparent
      animationType="fade"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={onClose}
    >
      <View style={[styles.root, { backgroundColor: scrim }]}>
        <Pressable
          accessibilityLabel="关闭"
          onPress={onClose}
          style={StyleSheet.absoluteFill}
        />
        <View
          testID="report-dialog"
          accessibilityViewIsModal
          style={[
            styles.dialog,
            {
              width: Math.min(360, Math.max(0, width - 48)),
              backgroundColor: c.surface.default,
              borderColor: c.border.subtle,
              borderRadius: b.theme.radius.xl,
              padding: b.theme.spacing.xl,
              gap: b.theme.spacing.md,
            },
          ]}
        >
          <Text accessibilityRole="header" style={b.theme.typography.section}>
            举报这条路线
          </Text>
          <View accessibilityRole="radiogroup">
            {REASONS.map(r => {
              const on = reason === r;
              return (
                <Pressable
                  key={r}
                  testID={`report-${r}`}
                  accessibilityRole="radio"
                  accessibilityState={{ checked: on }}
                  onPress={() => setReason(r)}
                  style={styles.option}
                >
                  <View
                    style={[
                      styles.radio,
                      { borderColor: on ? c.brand.primary : c.text.muted },
                    ]}
                  >
                    {on ? (
                      <View
                        style={[
                          styles.dot,
                          { backgroundColor: c.brand.primary },
                        ]}
                      />
                    ) : null}
                  </View>
                  <Text style={b.type.body}>{REPORT_REASON_LABEL[r]}</Text>
                </Pressable>
              );
            })}
          </View>
          <TextInput
            testID="report-description"
            value={desc}
            onChangeText={t => setDesc(t.slice(0, 500))}
            placeholder="补充说明（可不填）"
            placeholderTextColor={c.text.muted}
            maxLength={500}
            multiline
            selectionColor={c.brand.primary}
            cursorColor={c.brand.primary}
            style={[
              b.type.body,
              styles.input,
              {
                backgroundColor: c.background.page,
                borderColor: c.border.subtle,
                borderRadius: b.theme.radius.md,
              },
            ]}
          />
          <View style={styles.actions}>
            <XhButton
              testID="report-cancel"
              label="取消"
              variant="text"
              onPress={onClose}
            />
            <XhButton
              testID="report-submit"
              label="提交"
              variant="text"
              disabled={reason == null}
              onPress={() => reason && onReport(reason, desc)}
            />
          </View>
        </View>
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  dialog: { borderWidth: 1 },
  option: {
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  radio: {
    width: 20,
    height: 20,
    borderRadius: 10,
    borderWidth: 2,
    alignItems: 'center',
    justifyContent: 'center',
  },
  dot: { width: 10, height: 10, borderRadius: 5 },
  input: {
    borderWidth: 1,
    paddingHorizontal: 12,
    paddingVertical: 10,
    minHeight: 88,
    textAlignVertical: 'top',
  },
  actions: { flexDirection: 'row', justifyContent: 'flex-end', gap: 8 },
});
