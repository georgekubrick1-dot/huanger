/**
 * 关注 / 取消关注的本地规则(纯函数),照 Compose `UserPageState.applyFollow` 和 `FollowRows.toggle`。
 */
import type { Relation, UserInfo, UserItem } from '../../api';

/** 关注状态变了以后对方的粉丝数、晃友数跟着变(互相关注才算晃友)。 */
export function applyFollow(u: UserInfo, following: boolean): UserInfo {
  if (u.relation.following === following) {
    return u;
  }
  const d = following ? 1 : -1;
  const friendDelta = u.relation.followedBy ? d : 0;
  return {
    ...u,
    relation: { ...u.relation, following },
    counts: {
      ...u.counts,
      followers: Math.max(0, u.counts.followers + d),
      friends: Math.max(0, u.counts.friends + friendDelta),
    },
  };
}

/** 列表里一行改关注状态(只改这一个人)。 */
export function withFollowing(
  accountId: string,
  following: boolean,
): (u: UserItem) => UserItem {
  return u =>
    u.accountId === accountId
      ? { ...u, relation: { ...u.relation, following } as Relation }
      : u;
}

/** 是不是自己(主页地址可能直接写 `me`)。 */
export function isMe(
  accountId: string,
  myAccountId: string | null | undefined,
): boolean {
  return (
    accountId === 'me' || (myAccountId != null && accountId === myAccountId)
  );
}
