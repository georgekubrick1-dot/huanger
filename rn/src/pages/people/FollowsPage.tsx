import React, { useCallback, useState } from 'react';
import { bizApi, errorText, FOLLOW_KIND_LABEL, usePager } from '../../api';
import type { FollowKind, Pager, UserItem } from '../../api';
import { useSession } from '../../bridge/hooks';
import { nav, bizPage } from '../../nav';
import { UserRow, XhPagedList, XhScreen, XhTabs, toast } from '../../ui';
import { withFollowing } from './follow';

const KINDS: readonly FollowKind[] = ['Following', 'Followers', 'Friends'];
const TABS = KINDS.map(k => ({ value: k, label: FOLLOW_KIND_LABEL[k] }));

/** 各列表的空态(同 Compose `FollowsScreen`)。 */
export const FOLLOWS_EMPTY: Record<FollowKind, string> = {
  Following: '还没有关注任何人',
  Followers: '还没有粉丝',
  Friends: '互相关注后就是晃友',
};

/**
 * 关注 / 粉丝 / 晃友列表(登记名 XhFollows,props `{ accountId, kind }`),照 Compose `FollowsScreen` + `UserList(direct = true)`:
 * 顶栏标题是当前页签,三个页签切换;每行点开主页,别人那行有「发私聊」和关注按钮(先改界面,失败改回并提示)。
 */
export function FollowsPage({
  accountId,
  kind: initial,
}: {
  accountId: string;
  kind: FollowKind;
}) {
  const [kind, setKind] = useState<FollowKind>(
    KINDS.includes(initial) ? initial : 'Following',
  );
  const { pager, state } = usePager(
    (c, l) => bizApi.follows(kind, accountId, { cursor: c, limit: l }),
    [kind, accountId],
    undefined,
    { key: `follows:${kind}:${accountId}` },
  );
  const { busy, toggle } = useFollowRows(pager);
  const me = useSession().accountId;
  return (
    <XhScreen
      title={FOLLOW_KIND_LABEL[kind]}
      scroll={false}
      testID="rn-follows"
    >
      <XhTabs
        items={TABS}
        value={kind}
        onChange={setKind}
        testID="follows-tab"
      />
      <XhPagedList
        testID="follows-list"
        pager={pager}
        state={state}
        keyOf={u => u.accountId}
        emptyText={FOLLOWS_EMPTY[kind]}
        renderItem={({ item: u }) => {
          const other = u.accountId !== me;
          return (
            <UserRow
              testID={`user-${u.accountId}`}
              user={u}
              onPress={() => nav.open(bizPage.user(u.accountId))}
              onFollow={other ? () => toggle(u) : undefined}
              busy={busy.has(u.accountId)}
              onDirect={
                other
                  ? () => nav.open(bizPage.directWith(u.accountId))
                  : undefined
              }
            />
          );
        }}
      />
    </XhScreen>
  );
}

/** 列表里每行的关注按钮(同 Compose `FollowRows`):在途的那个人不重复点,失败把这一行改回去并提示。 */
export function useFollowRows(pager: Pager<UserItem>) {
  const me = useSession().accountId;
  const [busy, setBusy] = useState<ReadonlySet<string>>(new Set());
  const toggle = useCallback(
    async (u: UserItem) => {
      if (busy.has(u.accountId) || u.accountId === me) {
        return;
      }
      const target = !u.relation.following;
      pager.update(withFollowing(u.accountId, target));
      setBusy(s => new Set(s).add(u.accountId));
      try {
        await (target
          ? bizApi.follow(u.accountId)
          : bizApi.unfollow(u.accountId));
      } catch (e) {
        pager.update(withFollowing(u.accountId, !target));
        toast(errorText(e));
      } finally {
        setBusy(s => {
          const n = new Set(s);
          n.delete(u.accountId);
          return n;
        });
      }
    },
    [busy, me, pager],
  );
  return { busy, toggle };
}
