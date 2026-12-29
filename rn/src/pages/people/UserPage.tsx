import React, { useCallback, useState } from 'react';
import {
  ScrollView,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import Svg, { Path } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { bizApi, errorText, ready, useLoadable } from '../../api';
import type { MembershipInfo, UserInfo } from '../../api';
import { useSession } from '../../bridge/hooks';
import { nav, bizPage } from '../../nav';
import { ProfileTag, Spinner, XhButton, toast } from '../../ui';
import { profileTags } from '../../biz/copy';
import { MEMBERSHIP_CACHE } from '../../biz/membership';
import { useBiz } from '../../theme';
import {
  AvatarAction,
  BadgeRow,
  CoverCount,
  CoverPill,
  FIG,
  ProfileAvatar,
  ProfileCover,
  ProfileTopBar,
  look,
} from '../me/design';
import { applyFollow, isMe } from './follow';
import { ProfileRoutes } from './ProfileRoutes';
import { ShareCardSheet } from './ShareCardSheet';

/*
 * 用户主页(登记名 XhUser,props `{ accountId }`),最终版照 Figma 定稿「个人主页 · 他人视角」
 * (DQraXcxb3jE2SSWiaMJLzy 1895:9510),和「我的」共用封面头部(../me/design.tsx)。
 * 头像右下 AvatarAction:没关注时「+」关注(先改界面,失败改回并提示),已关注是勾、再点取消关注;
 * 右边「私信」(先开会话再进私聊页,仍是 Compose);签名、标签(小程序同款图标胶囊 ProfileTag);路线区(他的 / 她的 / TA 的路线;预览自己的主页也这样写,按别人看到的样子)
 * 照定稿画可左右滑的封面卡叠(./ProfileRoutes,数据 `/v1/routes?ownerId=`),一条没有画空态。
 * 看自己(预览主页)时没有关注 / 私信。会员勋章只有本人接口(/v1/membership/me),看别人时只画资料里的总等级。
 */
export function UserPage({ accountId }: { accountId: string }) {
  const b = useBiz();
  const L = look(b);
  const session = useSession();
  const me = isMe(accountId, session.accountId);
  const [sharing, setSharing] = useState(false);
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const { value, reload, set } = useLoadable(
    () => bizApi.user(accountId),
    [accountId],
    { key: `user:${accountId}` },
  );
  const member = useLoadable<MembershipInfo | null>(
    () => (me ? bizApi.membership() : Promise.resolve(null)),
    [me],
    me ? MEMBERSHIP_CACHE : undefined,
  );
  const [busy, setBusy] = useState(false);

  const toggleFollow = useCallback(
    async (u: UserInfo) => {
      if (busy || me) {
        return;
      }
      const target = !u.relation.following;
      set(ready(applyFollow(u, target)));
      setBusy(true);
      try {
        await (target
          ? bizApi.follow(u.accountId)
          : bizApi.unfollow(u.accountId));
      } catch (e) {
        set(ready(u));
        toast(errorText(e));
      } finally {
        setBusy(false);
      }
    },
    [busy, me, set],
  );

  const u = value.kind === 'ready' ? value.value : null;
  return (
    <View testID="rn-user" style={[styles.fill, { backgroundColor: L.page }]}>
      <ScrollView style={styles.fill} bounces={false}>
        <View style={{ height: FIG.contentTop }}>
          <ProfileCover
            width={width}
            url={u ? u.coverUrl : value.kind === 'failed' ? null : undefined}
          />
          {u ? (
            <>
              <View
                style={[
                  styles.abs,
                  { left: FIG.avatarLeft, top: FIG.avatarTop },
                ]}
              >
                <ProfileAvatar
                  url={u.avatarUrl}
                  name={u.displayName}
                  seed={u.accountId}
                />
              </View>
              {me ? null : (
                <View
                  testID="user-follow"
                  style={[styles.abs, styles.avatarAction]}
                >
                  <AvatarAction
                    userId={u.accountId}
                    isSelf={false}
                    relation={
                      u.relation.following ? 'following' : 'not-following'
                    }
                    state={busy ? 'loading' : 'default'}
                    onFollow={() => toggleFollow(u)}
                    onManageFollow={() => toggleFollow(u)}
                  />
                </View>
              )}
              <Text
                testID="profile-name"
                numberOfLines={1}
                style={[
                  styles.abs,
                  styles.name,
                  { left: FIG.nameLeft, width: width - FIG.nameLeft - 16 },
                ]}
              >
                {u.displayName}
              </Text>
              <View style={[styles.abs, styles.badges]}>
                <BadgeRow
                  member={
                    member.value.kind === 'ready' ? member.value.value : null
                  }
                  fallback={u.level}
                />
              </View>
              <View style={[styles.abs, styles.counts]}>
                {(['Following', 'Followers'] as const).map(k => (
                  <CoverCount
                    key={k}
                    testID={`profile-count-${k}`}
                    n={
                      k === 'Following'
                        ? u.counts.following
                        : u.counts.followers
                    }
                    label={k === 'Following' ? '关注' : '粉丝'}
                    onPress={() => nav.open(bizPage.follows(u.accountId, k))}
                  />
                ))}
              </View>
              {me ? null : (
                <View style={[styles.abs, styles.action]}>
                  <CoverPill
                    testID="user-direct"
                    label="私信"
                    a11y={`给${u.displayName}发私信`}
                    height={30}
                    bold
                    renderIcon={messageIcon}
                    onPress={() => nav.open(bizPage.directWith(u.accountId))}
                  />
                </View>
              )}
            </>
          ) : null}
        </View>
        {value.kind === 'loading' ? (
          <View style={styles.state}>
            <Spinner />
          </View>
        ) : value.kind === 'failed' ? (
          <View style={styles.state}>
            <Text style={[b.type.caption, styles.center, { color: L.muted }]}>
              {errorText(value.error)}
            </Text>
            <XhButton
              testID="profile-retry"
              analyticsAction="action.rn.profile_retry"
              label="重新加载"
              variant="secondary"
              onPress={reload}
            />
          </View>
        ) : (
          <View testID="user-profile" style={styles.body}>
            {value.value.signature?.trim() ? (
              <Text
                testID="profile-intro"
                style={[styles.sig, { color: L.body }]}
              >
                {value.value.signature}
              </Text>
            ) : null}
            {profileTags(value.value).length ? (
              <View testID="profile-tags" style={styles.tags}>
                {profileTags(value.value).map(t => (
                  <ProfileTag key={t.label} label={t.label} icon={t.icon} />
                ))}
              </View>
            ) : null}
            <ProfileRoutes
              accountId={me ? value.value.accountId || null : accountId}
              user={value.value}
              inset={16}
            />
          </View>
        )}
        <View style={{ height: 24 + insets.bottom }} />
      </ScrollView>
      <ProfileTopBar
        top={insets.top}
        onBack={nav.back}
        // 用户主页不放「创建AI形象」;只有看他人主页时右上角才有「分享」,把这个人的名片发给别人(本人预览主页不放)
        onShare={
          me
            ? undefined
            : () =>
                value.kind === 'ready'
                  ? setSharing(true)
                  : toast('主页信息尚未准备好')
        }
      />
      <ShareCardSheet
        open={sharing}
        accountId={accountId}
        onClose={() => setSharing(false)}
      />
    </View>
  );
}

const messageIcon = (ink: string) => <MessageIcon ink={ink} />;

function MessageIcon({ ink }: { ink: string }) {
  return (
    <Svg width={13} height={14} viewBox="0 0 13 14" fill="none">
      <Path
        d="M2.2 2.8H11.4V10.6H6.4L3.4 13V10.6H2.2V2.8Z"
        stroke={ink}
        strokeWidth={0.975}
        strokeLinejoin="round"
      />
      <Path
        d="M4.3 5.7H8.7M4.3 7.6H7.2"
        stroke={ink}
        strokeWidth={0.975}
        strokeLinecap="round"
      />
    </Svg>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  abs: { position: 'absolute' },
  center: { textAlign: 'center' },
  avatarAction: { left: 61.5, top: 234 },
  badges: { left: 106, top: FIG.badgesTop },
  action: { right: 14.5, top: 276 },
  name: {
    top: FIG.nameTop,
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '600',
    color: '#FFFFFF',
  },
  counts: { left: 22, top: FIG.countsTop - 1, flexDirection: 'row', gap: 20 },
  body: { paddingHorizontal: 16, gap: 12 },
  sig: { fontSize: 13, lineHeight: 20 },
  tags: { flexDirection: 'row', flexWrap: 'wrap', gap: 8 },
  state: {
    minHeight: 120,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 12,
    paddingHorizontal: 16,
  },
});
