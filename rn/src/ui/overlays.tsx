import React, { useEffect, useState } from 'react';
import {
  Keyboard,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useBiz } from '../theme';
import { host } from '../bridge/host';
import { XhButton, XhIconButton } from './buttons';
import { useScrimColor } from './scrim';

/*
 * 弹层:底部弹层、操作菜单、对话框、Toast。样式照 ui-native 的 BottomSheet / ActionSheet / Dialog
 * (`component.bottomSheet` / `actionSheet` / `dialog`:圆角 24 / 20、内边 20、对话框最宽 360、两边留 24),
 * 颜色换成 semantic(深色下跟着变)。没有用 @gorhom/bottom-sheet:它要 reanimated 手势的整套接线,
 * 业务页的弹层都是短内容,RN 自带的 Modal 足够,安卓返回键由 onRequestClose 关。
 */

type SheetProps = {
  open: boolean;
  onClose: () => void;
  title?: string;
  children: React.ReactNode;
  testID?: string;
};

/**
 * 软键盘顶边的屏幕 Y(收起为 null)。弹层是 statusBar/navigationBar 透明的 Modal(独立窗口),
 * 这种窗口安卓不会按 adjustResize 缩小,里面有输入框时要自己让开键盘。
 */
export function useKeyboardTop(active = true): number | null {
  const [h, setH] = useState<number | null>(null);
  useEffect(() => {
    if (!active) {
      setH(null);
      return;
    }
    const ios = Platform.OS === 'ios';
    const show = Keyboard.addListener(
      ios ? 'keyboardWillShow' : 'keyboardDidShow',
      e => setH(e.endCoordinates.screenY),
    );
    const hide = Keyboard.addListener(
      ios ? 'keyboardWillHide' : 'keyboardDidHide',
      () => setH(null),
    );
    return () => {
      show.remove();
      hide.remove();
    };
  }, [active]);
  return h;
}

/** 底部弹层:半透明遮罩、卡片底、顶部把手和标题(带关闭)、内容可滚动,同 Compose `ModalBottomSheet`。 */
export function XhBottomSheet({
  open,
  onClose,
  title,
  children,
  testID = 'bottom-sheet',
}: SheetProps) {
  const b = useBiz();
  const insets = useSafeAreaInsets();
  const { height } = useWindowDimensions();
  const scrim = useScrimColor(open, b.c.backdrop);
  const keyboardTop = useKeyboardTop(open);
  // 弹层根视图铺满屏幕(透明状态栏,从 y=0 开始);被键盘盖住的部分就是要抬起的高度。
  // 若系统已经把窗口缩到键盘上方,根视图底边就在键盘顶边,算出来是 0,不会重复抬。
  const [rootHeight, setRootHeight] = useState(0);
  const keyboard =
    keyboardTop === null ? 0 : Math.max(0, rootHeight - keyboardTop);
  return (
    <Modal
      visible={open}
      transparent
      animationType="fade"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={onClose}
    >
      <View
        style={styles.sheetRoot}
        onLayout={e => setRootHeight(e.nativeEvent.layout.height)}
      >
        <Pressable
          testID={`${testID}-backdrop`}
          accessibilityLabel={title ? `关闭${title}` : '关闭'}
          accessibilityRole="button"
          onPress={onClose}
          style={[StyleSheet.absoluteFill, { backgroundColor: scrim }]}
        />
        <View
          testID={testID}
          accessibilityViewIsModal
          style={[
            styles.sheet,
            {
              backgroundColor: b.c.surface.default,
              borderTopLeftRadius: b.theme.radius.xxl,
              borderTopRightRadius: b.theme.radius.xxl,
              paddingHorizontal: b.theme.spacing.xl,
              // 键盘弹起时整张卡片抬到键盘上方(键盘已盖住底部手势条,不再加 insets.bottom)
              paddingBottom:
                b.theme.spacing.lg + (keyboard > 0 ? keyboard : insets.bottom),
              maxHeight: Math.min(
                height * 0.84 + keyboard,
                height - insets.top - b.theme.spacing.lg,
              ),
            },
          ]}
        >
          <View
            style={[styles.handle, { backgroundColor: b.c.border.subtle }]}
          />
          {title ? (
            <View style={styles.sheetHeader}>
              <Text
                accessibilityRole="header"
                style={[b.theme.typography.section, styles.grow]}
              >
                {title}
              </Text>
              <XhIconButton
                icon="close"
                label="关闭"
                onPress={onClose}
                color={b.c.text.secondary}
              />
            </View>
          ) : null}
          <ScrollView
            contentContainerStyle={{ gap: b.theme.spacing.md }}
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
          >
            {children}
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
}

export type SheetAction = {
  label: string;
  onPress: () => void;
  /** 删除、举报这类:危险色字。 */
  danger?: boolean;
  disabled?: boolean;
  /** 一句说明(在 label 下面)。 */
  description?: string;
};

/**
 * 操作菜单:一组选项 + 「取消」,点了先关再执行,同 Compose 里的 DropdownMenu / 操作面板
 * (路线管理的「更多」、安排里定时任务的操作)。
 */
export function XhActionSheet({
  open,
  onClose,
  title,
  actions,
  cancelLabel = '取消',
  testID = 'action-sheet',
}: {
  open: boolean;
  onClose: () => void;
  title?: string;
  actions: SheetAction[];
  cancelLabel?: string;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  const insets = useSafeAreaInsets();
  const scrim = useScrimColor(open, c.backdrop);
  return (
    <Modal
      visible={open}
      transparent
      animationType="fade"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={onClose}
    >
      <View style={styles.sheetRoot}>
        <Pressable
          accessibilityLabel="关闭"
          accessibilityRole="button"
          onPress={onClose}
          style={[StyleSheet.absoluteFill, { backgroundColor: scrim }]}
        />
        <View
          testID={testID}
          accessibilityViewIsModal
          style={[
            styles.sheet,
            {
              backgroundColor: c.surface.default,
              borderTopLeftRadius: b.theme.radius.xxl,
              borderTopRightRadius: b.theme.radius.xxl,
              paddingHorizontal: b.theme.spacing.xl,
              paddingTop: b.theme.spacing.md,
              paddingBottom: b.theme.spacing.xxl + insets.bottom,
              gap: b.theme.spacing.sm,
            },
          ]}
        >
          <View style={[styles.handle, { backgroundColor: c.border.subtle }]} />
          {title ? (
            <Text style={[b.type.caption, styles.center, styles.sheetTitle]}>
              {title}
            </Text>
          ) : null}
          {actions.map((a, i) => (
            <Pressable
              key={a.label}
              testID={`${testID}-${i}`}
              accessibilityRole="button"
              accessibilityState={{ disabled: a.disabled === true }}
              disabled={a.disabled}
              onPress={() => {
                onClose();
                a.onPress();
              }}
              style={({ pressed }) => [
                styles.option,
                {
                  borderRadius: b.theme.radius.md,
                  borderColor: c.border.subtle,
                  backgroundColor: pressed
                    ? c.background.accentSoft
                    : c.background.page,
                  opacity: a.disabled ? b.theme.interaction.disabledOpacity : 1,
                },
              ]}
            >
              <Text
                style={[
                  b.type.body,
                  styles.center,
                  {
                    color: a.danger ? c.status.danger.onLight : c.text.primary,
                  },
                ]}
              >
                {a.label}
              </Text>
              {a.description ? (
                <Text style={[b.type.hint, styles.center]}>
                  {a.description}
                </Text>
              ) : null}
            </Pressable>
          ))}
          <Pressable
            testID={`${testID}-cancel`}
            accessibilityRole="button"
            onPress={onClose}
            style={[styles.option, styles.cancel]}
          >
            <Text style={[b.type.body, styles.center, { color: c.text.muted }]}>
              {cancelLabel}
            </Text>
          </Pressable>
        </View>
      </View>
    </Modal>
  );
}

type DialogProps = {
  open: boolean;
  onClose: () => void;
  title: string;
  message?: string;
  confirmLabel: string;
  /** 带输入框时参数是输入的字(已去两头空白,可能为空)。 */
  onConfirm: (input: string) => void;
  cancelLabel?: string;
  /** 确认是危险操作(删除、撤回、退出):确认字用危险色。 */
  danger?: boolean;
  /** 带一个输入框(取消原因、报名留言、驳回理由),同 Compose 的 ReasonDialog / ApplyDialog。 */
  input?: {
    placeholder: string;
    maxLength?: number;
    multiline?: boolean;
    initial?: string;
  };
  /** 输入框里的字变了(改时间时据此刷新预览)。 */
  onInputChange?: (text: string) => void;
  /** 放在说明、输入框下面的内容(改时间的「接下来几次触发」预览)。 */
  children?: React.ReactNode;
  /** 确认在途。 */
  busy?: boolean;
  testID?: string;
};

/**
 * 对话框:标题、说明、可选输入框、右下「取消 / 确认」两个文字按钮,同 Compose 的 `AlertDialog`
 * (删草稿、撤回报名、退出路线、取消招募…)。
 */
export function XhDialog({
  open,
  onClose,
  title,
  message,
  confirmLabel,
  onConfirm,
  cancelLabel = '取消',
  danger = false,
  input,
  onInputChange,
  children,
  busy = false,
  testID = 'dialog',
}: DialogProps) {
  const b = useBiz();
  const c = b.c;
  const { width } = useWindowDimensions();
  const scrim = useScrimColor(open, c.backdrop);
  const [text, setText] = useState(input?.initial ?? '');
  useEffect(() => {
    if (open) {
      setText(input?.initial ?? '');
    }
  }, [open, input?.initial]);
  const w = Math.min(360, Math.max(0, width - 48));
  return (
    <Modal
      visible={open}
      transparent
      animationType="fade"
      statusBarTranslucent
      navigationBarTranslucent
      onRequestClose={onClose}
    >
      <View style={[styles.dialogRoot, { backgroundColor: scrim }]}>
        <Pressable
          accessibilityLabel="关闭"
          onPress={onClose}
          style={StyleSheet.absoluteFill}
        />
        <View
          testID={testID}
          accessibilityViewIsModal
          style={[
            styles.dialog,
            {
              width: w,
              backgroundColor: c.surface.default,
              borderColor: c.border.subtle,
              borderRadius: b.theme.radius.xl,
              padding: b.theme.spacing.xl,
              gap: b.theme.spacing.md,
            },
          ]}
        >
          <Text accessibilityRole="header" style={b.theme.typography.section}>
            {title}
          </Text>
          {message ? (
            <Text style={[b.type.body, { color: c.text.secondary }]}>
              {message}
            </Text>
          ) : null}
          {input ? (
            <TextInput
              testID={`${testID}-input`}
              value={text}
              onChangeText={t => {
                setText(t);
                onInputChange?.(t);
              }}
              placeholder={input.placeholder}
              placeholderTextColor={c.text.muted}
              maxLength={input.maxLength}
              multiline={input.multiline}
              selectionColor={c.brand.primary}
              cursorColor={c.brand.primary}
              style={[
                b.type.body,
                styles.input,
                input.multiline ? styles.inputMulti : styles.inputSingle,
                {
                  backgroundColor: c.background.page,
                  borderColor: c.border.subtle,
                  borderRadius: b.theme.radius.md,
                },
              ]}
            />
          ) : null}
          {children}
          <View style={styles.dialogActions}>
            <XhButton
              label={cancelLabel}
              onPress={onClose}
              variant="text"
              testID={`${testID}-cancel`}
            />
            <XhButton
              label={confirmLabel}
              onPress={() => onConfirm(text.trim())}
              variant={danger ? 'dangerText' : 'text'}
              busy={busy}
              testID={`${testID}-confirm`}
            />
          </View>
        </View>
      </View>
    </Modal>
  );
}

/**
 * Toast:一句一次性提示(「已收藏」「报名已提交」),经原生桥用系统 Toast 显示,和 Compose 的 `NoticeToast` 一样。
 */
export function toast(message: string): void {
  if (message.trim()) {
    host.toast(message);
  }
}

const styles = StyleSheet.create({
  sheetRoot: { flex: 1, justifyContent: 'flex-end' },
  sheet: { paddingTop: 8 },
  handle: {
    alignSelf: 'center',
    width: 36,
    height: 4,
    borderRadius: 2,
    marginBottom: 8,
  },
  sheetHeader: { flexDirection: 'row', alignItems: 'center', marginBottom: 4 },
  sheetTitle: { paddingVertical: 4 },
  grow: { flex: 1 },
  center: { textAlign: 'center' },
  option: {
    minHeight: 44,
    justifyContent: 'center',
    paddingHorizontal: 16,
    borderWidth: StyleSheet.hairlineWidth,
  },
  cancel: { borderWidth: 0 },
  dialogRoot: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  dialog: { borderWidth: 1 },
  input: {
    borderWidth: 1,
    paddingHorizontal: 12,
    paddingVertical: 10,
    textAlignVertical: 'top',
  },
  inputMulti: { minHeight: 88 },
  inputSingle: { minHeight: 44 },
  dialogActions: { flexDirection: 'row', justifyContent: 'flex-end', gap: 8 },
});
