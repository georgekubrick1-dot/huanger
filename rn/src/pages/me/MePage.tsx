import React from 'react';
import {
  ScrollView,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { bizApi, errorText, ME, useLoadable } from '../../api';
import type { MembershipInfo, UserInfo } from '../../api';
import { profileTags } from '../../biz/copy';
import { MEMBERSHIP_CACHE } from '../../biz/membership';
import { bizPage, nav } from '../../nav';
import { useBiz } from '../../theme';
import { GhostState, ProfileTag, XhButton } from '../../ui';
import { USER_PLACEHOLDER } from '../../biz/placeholders';
import {
  BadgeRow,
  CoverCount,
  GlassPill,
  DesignIcon,
  FIG,
  Hairline,
  PaperPlane,
  ProfileAvatar,
  ProfileCover,
  ProfileTopBar,
  XEditRow,
  XMenuRow,
  look,
} from './design';

export const SOON = '即将开放';

const pencilIcon = (ink: string) => (
  <DesignIcon name="profile-pencil" size={14} ink={ink} />
);

/*
 * 「我的」(登记名 XhMe),最终版照 Figma 定稿「本人主页」(DQraXcxb3jE2SSWiaMJLzy 4018:2686),
 * 小程序 pages/profile/screen + components/profile-hero 是还原起点(规格表 analysis/spec-me.md)。
 * 封面照片墙(后端没有封面,用小程序同一张默认封面打进 assets/profile/)、头像压左、昵称与徽章行、关注 / 粉丝、
 * 右边「编辑资料」;下面 EditRow 个性签名 / 个性标签,MenuRow 情报站 / 我的收藏。
 * 「我的」页不铺路线卡片；粉丝右侧的路线计数进入本人路线列表（含草稿和私人路线）。
 * 公开路线卡片仍只在预览主页 / 他人主页展示(../people/ProfileRoutes)。
 * 「我的」页右上角不放「分享」(0.6.18.2):分享名片只在查看他人主页时出现(../people/UserPage)。
 * 「创建AI形象」进独立页 XhPersona(PersonaPage)。头像旁不放换头像角标(定稿没有),换头像走「编辑资料」。会员中心入口(huanger 有、
 * 原型没有)挂在徽章行上;投稿入口在情报站里。资料 /v1/social/users/me,勋章 /v1/membership/me,两路各自失败互不影响。
 */
export function MePage() {
  const b = useBiz();
  const L = look(b);
  const me = useLoadable(() => bizApi.user(ME), [], {
    key: 'user-me',
    persist: true,
  });
  const member = useLoadable(() => bizApi.membership(), [], MEMBERSHIP_CACHE);
  const info = member.value.kind === 'ready' ? member.value.value : null;
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  return (
    <View testID="rn-me" style={[styles.fill, { backgroundColor: L.page }]}>
      <ScrollView testID="rn-me-scroll" style={styles.fill} bounces={false}>
        <View style={{ height: FIG.contentTop }}>
          <ProfileCover
            width={width}
            url={
              me.value.kind === 'ready'
                ? me.value.value.coverUrl
                : me.value.kind === 'failed'
                ? null
                : undefined
            }
          />
          {me.value.kind === 'ready' ? (
            <Hero user={me.value.value} member={info} />
          ) : null}
        </View>
        {me.value.kind === 'loading' ? (
          // 第一次进来(没有缓存):按真内容(签名、标签两行)的样子占位,资料到了不跳
          <GhostState testID="me-state">
            <Details user={USER_PLACEHOLDER} />
          </GhostState>
        ) : me.value.kind === 'failed' ? (
          <View testID="me-state" style={styles.state}>
            <Text style={[b.type.caption, styles.center, { color: L.muted }]}>
              {errorText(me.value.error)}
            </Text>
            <XhButton
              testID="me-retry"
              label="重新加载"
              variant="secondary"
              onPress={me.reload}
            />
          </View>
        ) : (
          <Details user={me.value.value} />
        )}
        <View style={styles.menu}>
          <View style={styles.menuTop}>
            <Hairline />
          </View>
          <XMenuRow
            testID="me-tips"
            id="tips"
            label="情报站"
            icon="menu-intelligence"
            showChevron
            onPress={() => nav.open(bizPage.tips())}
          />
          <Hairline left={16} right={16} />
          <XMenuRow
            testID="me-favorites"
            id="favorites"
            label="我的收藏"
            icon="menu-favorite"
            showChevron
            onPress={() => nav.open(bizPage.favorites())}
          />
          <Hairline left={16} right={16} />
        </View>
        <View style={{ height: 24 + insets.bottom }} />
      </ScrollView>
      <ProfileTopBar
        top={insets.top}
        // 「我的」是底部 Tab 一级页,没有上一级,不显示返回
        onBack={null}
        onCreateAi={() => nav.openRn('XhPersona')}
      />
    </View>
  );
}

/** 封面上的身份块:头像(定稿没有换头像角标)、昵称、徽章行 + 编辑铅笔、关注 / 粉丝、编辑资料。 */
function Hero({
  user,
  member,
}: {
  user: UserInfo;
  member: MembershipInfo | null;
}) {
  const { width } = useWindowDimensions();
  const routes = useLoadable(() => bizApi.myRouteCount(), [user.accountId], {
    key: 'my-route-count',
    persist: true,
  });
  return (
    <>
      <View style={[styles.abs, { left: FIG.avatarLeft, top: FIG.avatarTop }]}>
        <ProfileAvatar
          url={user.avatarUrl}
          name={user.displayName}
          seed={user.accountId}
        />
      </View>
      <Text
        testID="me-name"
        numberOfLines={1}
        style={[
          styles.abs,
          styles.name,
          { left: FIG.nameLeft, width: width - FIG.nameLeft - 16 },
        ]}
      >
        {user.displayName}
      </Text>
      <View style={[styles.abs, styles.badges]}>
        <BadgeRow
          member={member}
          fallback={user.level}
          onPress={() => nav.open(bizPage.membership())}
          trailing={
            <View
              testID="me-badge-edit"
              accessible
              accessibilityRole="button"
              accessibilityLabel="编辑徽章"
              onTouchEnd={() => nav.open(bizPage.badgeWear())}
              style={styles.pencil}
            >
              <DesignIcon name="profile-pencil" size={14} ink="#FFFFFF" />
            </View>
          }
        />
      </View>
      <View style={[styles.abs, styles.counts]}>
        <CoverCount
          testID="me-following"
          n={user.counts.following}
          label="关注"
          onPress={() => nav.open(bizPage.follows(ME, 'Following'))}
        />
        <CoverCount
          testID="me-followers"
          n={user.counts.followers}
          label="粉丝"
          onPress={() => nav.open(bizPage.follows(ME, 'Followers'))}
        />
        <CoverCount
          testID="me-routes"
          n={routes.value.kind === 'ready' ? routes.value.value : '—'}
          label="路线"
          onPress={() => nav.open(bizPage.myRoutes())}
        />
      </View>
      <View style={[styles.abs, styles.action]}>
        <GlassPill
          testID="me-edit"
          label="编辑资料"
          width={81}
          height={26}
          icon={pencilIcon('#FFFFFF')}
          onPress={() => nav.open(bizPage.editProfile())}
        />
      </View>
    </>
  );
}

/** 个性签名、个性标签两行(EditRow),有内容时 hint 换成内容;标签行右边纸飞机装饰。 */
function Details({ user }: { user: UserInfo }) {
  const sig = user.signature?.trim();
  const edit = () => nav.open(bizPage.editProfile());
  const shown = profileTags(user);
  return (
    <View testID="me-profile" style={styles.details}>
      <XEditRow
        testID="me-intro"
        id="signature"
        icon="profile-pencil"
        title={sig ? '个性签名' : '添加个性签名'}
        hint={sig || '用一句话介绍自己吧！'}
        onPress={edit}
      />
      <View style={styles.sep}>
        <Hairline />
      </View>
      <View testID="me-tags">
        <XEditRow
          testID="me-add-tag"
          id="tags"
          icon="profile-tag"
          title="个性标签"
          hint={shown.length ? undefined : '添加个性标签，让旅行同好更了解你'}
          onPress={edit}
        >
          {shown.length ? (
            <View testID="me-tag-list" style={styles.tagList}>
              {shown.map(t => (
                <ProfileTag key={t.label} label={t.label} icon={t.icon} />
              ))}
            </View>
          ) : null}
        </XEditRow>
        {shown.length ? null : (
          <View pointerEvents="none" style={styles.plane}>
            <PaperPlane />
          </View>
        )}
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  abs: { position: 'absolute' },
  center: { textAlign: 'center' },
  badges: { left: 106, top: FIG.badgesTop },
  action: { right: 14.5, top: FIG.actionTop },
  name: {
    top: FIG.nameTop,
    fontSize: 16,
    lineHeight: 22,
    fontWeight: '600',
    color: '#FFFFFF',
  },
  pencil: {
    width: 22,
    height: 28,
    alignItems: 'center',
    justifyContent: 'center',
  },
  counts: {
    left: 22,
    top: FIG.countsTop - 1,
    flexDirection: 'row',
    gap: 20,
  },
  details: { paddingHorizontal: 18 },
  sep: { marginTop: 3, marginBottom: 13.5, marginHorizontal: -2 },
  plane: { position: 'absolute', right: 5, top: 1 },
  // 标签排在「个性标签」标题下、和标题同一条竖线;间距照设计稿标签排布:横向 8、行距 7.67(行高 26)
  tagList: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    columnGap: 8,
    rowGap: 7.67,
    marginTop: 8,
    marginBottom: 4,
  },
  menu: { paddingHorizontal: 2, marginTop: 3 },
  // 顶部分隔线下不留额外间距,情报站行在上下两条分隔线之间垂直居中(和我的收藏一样)
  menuTop: { marginHorizontal: 14 },
  state: {
    minHeight: 120,
    alignItems: 'center',
    justifyContent: 'center',
    gap: 12,
    paddingHorizontal: 16,
  },
});
