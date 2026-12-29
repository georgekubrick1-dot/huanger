import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { bizApi, errorText, newIdempotencyKey } from '../../api';
import type { ConversationItem } from '../../api';
import { useSession } from '../../bridge/hooks';
import { useBiz } from '../../theme';
import { Avatar, Spinner, XhBottomSheet, toast } from '../../ui';

/** 选人面板最多翻几页会话(每页 50);再多的靠搜索也找不全,和小程序取最近 100 个一致的量级。 */
const MAX_PAGES = 4;

/**
 * 「分享名片」的接收人面板(ADR 0037,照小程序 share-contact-card-sheet):
 * 只列已有私聊,去掉自己、同一个人只留一个,可以按昵称搜;点一个就关面板并把 [accountId] 的名片发过去。
 * 没有会话时不提供新建,提示先去聊天。
 */
export function ShareCardSheet({
  open,
  accountId,
  onClose,
}: {
  open: boolean;
  /** 名片上的人(自己或主页上的这个人)。 */
  accountId: string | null;
  onClose: () => void;
}) {
  const b = useBiz();
  const session = useSession();
  const [items, setItems] = useState<ConversationItem[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [sending, setSending] = useState(false);

  const load = useCallback(async () => {
    setItems(null);
    setError(null);
    try {
      const all: ConversationItem[] = [];
      let cursor: string | undefined;
      for (let i = 0; i < MAX_PAGES; i++) {
        const p = await bizApi.conversations({ cursor, limit: 50 });
        all.push(...p.items);
        if (!p.nextCursor) break;
        cursor = p.nextCursor;
      }
      setItems(shareChoices(all, session.accountId));
    } catch (e) {
      setError(errorText(e));
    }
  }, [session.accountId]);

  useEffect(() => {
    if (open) {
      setQuery('');
      load();
    }
  }, [open, load]);

  const shown = useMemo(
    () => filterChoices(items ?? [], query),
    [items, query],
  );

  const pick = async (c: ConversationItem) => {
    if (sending || !accountId) return;
    setSending(true);
    onClose();
    try {
      await bizApi.sendContactCard(c.id, accountId, newIdempotencyKey());
      toast('名片已发送');
    } catch (e) {
      toast(errorText(e) || '名片发送失败，请重试');
    } finally {
      setSending(false);
    }
  };

  return (
    <XhBottomSheet
      open={open}
      onClose={() => (sending ? undefined : onClose())}
      title="选择名片接收人"
      testID="share-card-sheet"
    >
      <TextInput
        testID="share-card-search"
        value={query}
        onChangeText={setQuery}
        placeholder="搜索聊过天的人"
        placeholderTextColor={b.c.text.muted}
        accessibilityLabel="搜索接收人"
        style={[
          b.type.body,
          styles.search,
          {
            backgroundColor: b.c.surface.subtle,
            borderRadius: b.theme.radius.lg,
            paddingHorizontal: b.theme.spacing.md,
          },
        ]}
      />
      {error ? (
        <Pressable
          accessibilityRole="button"
          onPress={load}
          style={styles.center}
        >
          <Text style={b.type.hint}>{error}，点击重试</Text>
        </Pressable>
      ) : items === null ? (
        <View style={styles.center}>
          <Spinner />
        </View>
      ) : shown.length === 0 ? (
        <View style={styles.center}>
          <Text style={b.type.hint}>
            {items.length === 0
              ? '还没有聊过天的人，先去发条私聊吧'
              : '没有找到这个人'}
          </Text>
        </View>
      ) : (
        shown.map(c => (
          <Pressable
            key={c.id}
            testID={`share-card-to-${c.id}`}
            accessibilityRole="button"
            accessibilityLabel={`发给${c.title}`}
            disabled={sending}
            onPress={() => pick(c)}
            style={[styles.row, { gap: b.theme.spacing.md }]}
          >
            <Avatar
              url={c.avatarUrl}
              name={c.title}
              seed={c.peerAccountId ?? c.id}
              size={40}
            />
            <Text numberOfLines={1} style={[b.type.body, styles.grow]}>
              {c.title}
            </Text>
          </Pressable>
        ))
      )}
    </XhBottomSheet>
  );
}

/** 只留私聊对方、去掉自己、同一个人只留最近的那个会话。 */
export function shareChoices(
  list: readonly ConversationItem[],
  selfId: string | null | undefined,
): ConversationItem[] {
  const seen = new Set<string>();
  const out: ConversationItem[] = [];
  for (const c of list) {
    const peer = c.peerAccountId;
    if (!peer || peer === selfId || seen.has(peer)) continue;
    seen.add(peer);
    out.push(c);
  }
  return out;
}

export function filterChoices(
  list: readonly ConversationItem[],
  query: string,
): ConversationItem[] {
  const q = query.trim().toLowerCase();
  return q ? list.filter(c => c.title.toLowerCase().includes(q)) : [...list];
}

const styles = StyleSheet.create({
  search: { height: 40 },
  center: { paddingVertical: 32, alignItems: 'center' },
  row: { flexDirection: 'row', alignItems: 'center', paddingVertical: 8 },
  grow: { flex: 1 },
});
