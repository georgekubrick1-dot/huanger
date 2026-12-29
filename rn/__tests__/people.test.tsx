import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { Path } from 'react-native-svg';
import { ProfileCover } from '../src/pages/me/design';
import { UserPage } from '../src/pages/people/UserPage';
import { FollowsPage } from '../src/pages/people/FollowsPage';
import { applyFollow, isMe } from '../src/pages/people/follow';
import {
  deckCenterOffsets,
  routesTitle,
} from '../src/pages/people/ProfileRoutes';
import { XhThemeProvider } from '../src/theme';
import type { ColorScheme } from '../src/theme';
import type { UserInfo } from '../src/api';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

beforeEach(resetFakeHost);

// 每个用例画出来的页面用完都卸掉:还挂着的会订阅宿主事件、留下列表的定时器
const mounted: ReactTestRenderer.ReactTestRenderer[] = [];
afterEach(async () => {
  await act(async () => mounted.splice(0).forEach(t => t.unmount()));
});

const flush = () => act(async () => new Promise<void>(r => setTimeout(r, 0)));

async function render(el: React.ReactElement, scheme?: ColorScheme) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={scheme}>{el}</XhThemeProvider>,
    );
  });
  mounted.push(tree);
  await flush();
  return tree;
}

const byLabel = (tree: ReactTestRenderer.ReactTestRenderer, label: string) =>
  tree.root.findAll(
    n => n.props.accessibilityLabel === label && n.props.onPress,
  )[0];

/** 设计库的按钮不收 testID:按无障碍名字点(它的 Touch 会调 event.stopPropagation())。 */
const tap = async (
  tree: ReactTestRenderer.ReactTestRenderer,
  label: string,
) => {
  const n = byLabel(tree, label);
  if (!n) {
    throw new Error(`没有可点的 ${label}`);
  }
  await act(async () => n.props.onPress({ stopPropagation() {} }));
};

const json = (status: number, body: unknown) => ({
  status,
  body: JSON.stringify(body),
});

const profile = (extra: object = {}) => ({
  accountId: 'u2',
  displayName: '小李',
  signature: '周末去爬山',
  tags: ['徒步', '咖啡'],
  level: 3,
  counts: { following: 12, followers: 12000, friends: 4 },
  relation: { following: false, followedBy: true },
  ...extra,
});

describe('个人主页封面波浪', () => {
  it.each([
    ['dark', ['#4A4A4A', '#323232', '#232323'], [1, undefined, 1]],
    ['light', ['#E5E5E5', '#FAF6F0', '#FAF6F0'], [0.8, undefined, 0.67]],
  ] as const)(
    '%s 保留三层交错波浪的颜色与透明度',
    async (scheme, fills, opacities) => {
      const tree = await render(<ProfileCover width={375} />, scheme);
      const waves = tree.root.findAllByType(Path);
      expect(waves).toHaveLength(3);
      expect(waves.map(n => n.props.fill)).toEqual(fills);
      expect(waves.map(n => n.props.fillOpacity)).toEqual(opacities);
      expect(waves.map(n => n.props.d)).toEqual([
        'M0 309C78 344 112 314 192 329C266 337 315 347 375 340V692H0V309Z',
        'M0 326C94 319 152 323 219 339C286 357 333 340 375 344V692H0V326Z',
        'M0 331C70 340 127 314 185 337C256 368 315 356 375 341V692H0V331Z',
      ]);
    },
  );
});

describe('个人主页封面加载', () => {
  it('设了封面只加载用户的图,不加载默认封面', async () => {
    const tree = await render(
      <ProfileCover width={375} url="https://oss.example/c.jpg" />,
      'light',
    );
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-cover-custom').length,
    ).toBeGreaterThan(0);
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-cover-default'),
    ).toHaveLength(0);
  });
  it('没设封面才画默认封面', async () => {
    const tree = await render(<ProfileCover width={375} url={null} />, 'light');
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-cover-default').length,
    ).toBeGreaterThan(0);
  });
  it('资料还没取到时两张都不加载', async () => {
    const tree = await render(<ProfileCover width={375} />, 'light');
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-cover-default'),
    ).toHaveLength(0);
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-cover-custom'),
    ).toHaveLength(0);
  });
});

describe('用户主页', () => {
  it.each([320, 375, 430])(
    '少量路线整组居中，兼容屏宽 %i 和滑换后的剩余卡片',
    width => {
      const slots = [
        { x: 112, r: -6.19 },
        { x: 186, r: -0.12 },
        { x: 228, r: 3.32 },
      ];
      for (const count of [1, 2, 3]) {
        const offsets = deckCenterOffsets(count, width);
        expect(offsets).toHaveLength(count);
        offsets.forEach((offset, index) => {
          const edges = slots.slice(0, count - index).map(s => {
            const angle = (s.r * Math.PI) / 180;
            const half =
              82 * (Math.abs(Math.cos(angle)) + Math.abs(Math.sin(angle)));
            const center = (s.x * width) / 375 + offset;
            return [center - half, center + half];
          });
          const left = Math.min(...edges.map(e => e[0]!));
          const right = Math.max(...edges.map(e => e[1]!));
          expect(left).toBeCloseTo(width - right, 6);
        });
      }
    },
  );

  it.each([4, 10])('%i 条路线保持原有排布，不额外居中', count => {
    expect(deckCenterOffsets(count, 375)).toEqual(Array(count).fill(0));
  });

  it('看别人:昵称、等级徽章、关注 / 粉丝(过万写万)、标签、签名;关注是头像角标,私信去开会话', async () => {
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    const tree = await render(<UserPage accountId="u2" />);
    const text = allText(tree.root);
    // 没设头像:设计库默认头像,不画首字
    expect(byTestId(tree.root, 'avatar-fallback')).toBeTruthy();
    expect(text).not.toContain('小|小李');
    for (const w of [
      '小李',
      'L3',
      '12',
      '关注',
      '1.2万',
      '粉丝',
      '徒步',
      '咖啡',
      '周末去爬山',
      '私信',
      'TA 的路线',
      'TA 还没有公开的路线',
    ]) {
      expect(text).toContain(w);
    }
    // 设计库 RouteEmpty 是对自己说的口吻,看别人时不用
    expect(text).not.toContain('让晃儿帮你重新规划一条');
    // Figma 定稿只有关注 / 粉丝两个计数,没有「晃友」
    expect(text).not.toContain('晃友');
    expect(text).not.toContain('编辑资料');
    expect(byLabel(tree, '关注此用户')).toBeTruthy();
    await act(async () => pressable(tree.root, 'user-direct').props.onPress());
    expect(fakeState.calls).toContainEqual(['openPage', 'direct|u2']);
    await act(async () =>
      pressable(tree.root, 'profile-count-Followers').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual([
      'openPage',
      'follows|u2|Followers',
    ]);
    await tap(tree, '返回');
    expect(fakeState.calls).toContainEqual(['goBack']);
    await tap(tree, '分享');
    expect(byTestId(tree.root, 'share-card-sheet')).toBeTruthy();
  });

  it('分享名片:只列私聊对方(去掉自己、重复的人),可搜索;点一个发 contact_card 并提示', async () => {
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    const conv = (id: string, accountId: string, displayName: string) => ({
      id,
      title: displayName,
      peer: { accountId, displayName },
      canSend: true,
      unreadCount: 0,
    });
    fakeState.responses.set(
      'GET /v1/im/conversations?limit=50',
      json(200, {
        items: [
          conv('c1', 'u3', '阿明'),
          conv('c2', 'u3', '阿明'),
          conv('c3', 'u4', '小周'),
          conv('c4', fakeState.session.accountId ?? 'me', '我'),
        ],
        nextCursor: null,
      }),
    );
    fakeState.responses.set(
      'POST /v1/im/conversations/c3/messages',
      json(201, { id: 'm1', kind: 'CONTACT_CARD', text: '[名片] 小李' }),
    );
    const tree = await render(<UserPage accountId="u2" />);
    await tap(tree, '分享');
    await flush();
    expect(byLabel(tree, '发给阿明')).toBeTruthy();
    expect(
      tree.root.findAll(
        n => n.props.accessibilityLabel === '发给阿明' && n.props.onPress,
      ),
    ).toHaveLength(1);
    expect(byLabel(tree, '发给我')).toBeUndefined();
    await act(async () =>
      byTestId(tree.root, 'share-card-search').props.onChangeText('小周'),
    );
    expect(byLabel(tree, '发给阿明')).toBeUndefined();
    await tap(tree, '发给小周');
    await flush();
    const send = fakeState.calls.find(
      c => c[1] === 'POST' && c[2] === '/v1/im/conversations/c3/messages',
    );
    expect(JSON.parse(String(send?.[3]))).toMatchObject({
      type: 'contact_card',
      accountId: 'u2',
    });
    expect(fakeState.calls).toContainEqual(['toast', '名片已发送']);
  });

  it('路线区:按发起人取公开路线,照定稿画封面卡叠(成团胶囊、名称城市、圆点),左右滑换张,查看更多', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u2',
      json(200, profile({ gender: 'MALE' })),
    );
    const route = (id: string, title: string, extra: object = {}) => ({
      route: {
        id,
        title,
        cityName: '武汉',
        status: 'PUBLISHED',
        memberCount: 3,
        maxParticipants: 4,
        host: { accountId: 'u2', displayName: '小李', avatarUrl: null },
        ...extra,
      },
    });
    fakeState.responses.set(
      'GET /v1/routes?ownerId=u2&limit=10',
      json(200, {
        total: 3,
        items: [
          route('r9', '武汉老城漫步 · 夜景收尾'),
          route('r8', '东湖骑行', { memberCount: 1 }),
          route('r7', '江滩散步', { status: 'FINISHED' }),
        ],
      }),
    );
    const tree = await render(<UserPage accountId="u2" />);
    await flush();
    const text = allText(tree.root);
    for (const w of [
      '他的路线',
      '查看更多',
      '武汉老城漫步 · 夜景收尾',
      '武汉',
      '还差 1 人成行',
      '招募中',
      '已结束',
    ]) {
      expect(text).toContain(w);
    }
    expect(text).not.toContain('TA 还没有公开的路线');
    const deck = byTestId(tree.root, 'user-routes');
    expect(deck.props.accessibilityLabel).toBe(
      '路线 1 / 3：武汉老城漫步 · 夜景收尾',
    );
    expect(byTestId(tree.root, 'user-routes-dots').children).toHaveLength(3);
    // 读屏「下一张」等同左滑
    await act(async () =>
      deck.props.onAccessibilityAction({
        nativeEvent: { actionName: 'increment' },
      }),
    );
    expect(byTestId(tree.root, 'user-routes').props.accessibilityLabel).toBe(
      '路线 2 / 3：东湖骑行',
    );
    await act(async () =>
      pressable(tree.root, 'deck-route-r8').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'route|r8']);
    await act(async () =>
      pressable(tree.root, 'profile-routes-more').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual([
      'openPage',
      'rn|XhUserRoutes|{"accountId":"u2","title":"他的路线"}',
    ]);
  });

  it('深色路线角标是设计稿棕底,不是浅橙底', async () => {
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    fakeState.responses.set(
      'GET /v1/routes?ownerId=u2&limit=10',
      json(200, {
        items: [
          { route: { id: 'dark-route', title: '夜游', status: 'PUBLISHED' } },
        ],
      }),
    );
    const tree = await render(<UserPage accountId="u2" />, 'dark');
    await flush();
    expect(
      flatStyle(byTestId(tree.root, 'deck-badge-dark-route')).backgroundColor,
    ).toBe('#4B3329');
  });

  it('路线标题按性别写他 / 她,未知或隐藏性别标签写 TA', () => {
    expect(routesTitle({ gender: 'MALE', genderTagHidden: false })).toBe(
      '他的路线',
    );
    expect(routesTitle({ gender: 'FEMALE', genderTagHidden: false })).toBe(
      '她的路线',
    );
    expect(routesTitle({ gender: 'FEMALE', genderTagHidden: true })).toBe(
      'TA 的路线',
    );
    expect(routesTitle({ gender: null, genderTagHidden: false })).toBe(
      'TA 的路线',
    );
    expect(routesTitle(null)).toBe('TA 的路线');
  });

  it('关注:先改界面(粉丝 +1、角标变勾),失败改回并提示', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u2',
      json(
        200,
        profile({ counts: { following: 1, followers: 5, friends: 0 } }),
      ),
    );
    fakeState.responses.set('POST /v1/social/follows/u2', json(204, {}));
    const tree = await render(<UserPage accountId="u2" />);
    await tap(tree, '关注此用户');
    await flush();
    expect(allText(tree.root)).toContain('|6|粉丝');
    expect(byLabel(tree, '已关注，管理关注')).toBeTruthy();

    fakeState.responses.set(
      'DELETE /v1/social/follows/u2',
      json(409, { error: { code: 'X', message: '操作没成功' } }),
    );
    await tap(tree, '已关注，管理关注');
    await flush();
    expect(allText(tree.root)).toContain('|6|粉丝');
    expect(byLabel(tree, '已关注，管理关注')).toBeTruthy();
    expect(fakeState.calls).toContainEqual(['toast', '操作没成功']);
  });

  it('看自己(预览主页):没有关注角标和私信,路线按别人看到的样子写「他 / 她 / TA 的路线」', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/me',
      json(200, profile({ accountId: 'a1', tags: [] })),
    );
    const tree = await render(<UserPage accountId="me" />);
    const text = allText(tree.root);
    expect(text).not.toContain('我的路线');
    expect(text).toMatch(/(他|她|TA )的路线/);
    expect(text).not.toContain('私信');
    expect(
      tree.root.findAll(n => n.props.testID === 'user-follow'),
    ).toHaveLength(0);
    // 本人预览主页右上角不放分享(0.6.18.2):分享名片只在看他人主页时有
    const labels = tree.root
      .findAll(n => typeof n.props.accessibilityLabel === 'string')
      .map(n => n.props.accessibilityLabel);
    expect(labels).not.toContain('分享');
  });

  it('用户主页顶栏没有「创建AI形象」,只有返回和分享', async () => {
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    const tree = await render(<UserPage accountId="u2" />);
    const labels = tree.root
      .findAll(n => typeof n.props.accessibilityLabel === 'string')
      .map(n => n.props.accessibilityLabel);
    expect(labels).not.toContain('创建AI形象');
    expect(labels).toContain('返回');
    expect(labels).toContain('分享');
  });

  it('加载中、出错白卡与重新加载', async () => {
    fakeState.responses.set('GET /v1/social/users/u2', json(404, {}));
    const tree = await render(<UserPage accountId="u2" />);
    expect(allText(tree.root)).toContain('内容不存在或已下架');
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    await act(async () =>
      pressable(tree.root, 'profile-retry').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('小李');
  });

  it.each(['light', 'dark'] as const)(
    '%s:个人主页按各自定稿配色,封面私信始终白底黑字橙边',
    async scheme => {
      fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
      const tree = await render(<UserPage accountId="u2" />, scheme);
      const light = scheme === 'light';
      expect(flatStyle(byTestId(tree.root, 'rn-user')).backgroundColor).toBe(
        light ? '#FAF6F0' : '#232323',
      );
      const pill = flatStyle(byTestId(tree.root, 'user-direct'));
      expect(pill.backgroundColor).toBe('#FFFFFF');
      expect(pill.borderColor).toBe('#FB8149');
      expect(flatStyle(byTestId(tree.root, 'profile-intro')).color).toBe(
        light ? '#404040' : '#E5E5E5',
      );
      expect(
        tree.root.findAll(n => n.props.testID === 'profile-tag-paper'),
      ).toHaveLength(0);
      // 昵称压在封面照片上,两种模式都是白字
      expect(flatStyle(byTestId(tree.root, 'profile-name')).color).toBe(
        '#FFFFFF',
      );
    },
  );

  it('applyFollow 与 isMe 同 Compose', () => {
    const u = profile({ accountId: 'u2' }) as unknown as UserInfo;
    const on = applyFollow(u, true);
    expect(on.counts).toEqual({ following: 12, followers: 12001, friends: 5 });
    expect(applyFollow(on, true)).toBe(on);
    const off = applyFollow(
      {
        ...u,
        counts: { following: 0, followers: 0, friends: 0 },
        relation: { following: true, followedBy: false },
      },
      false,
    );
    expect(off.counts).toEqual({ following: 0, followers: 0, friends: 0 });
    expect(isMe('me', null)).toBe(true);
    expect(isMe('a1', 'a1')).toBe(true);
    expect(isMe('u2', 'a1')).toBe(false);
  });
});

describe('关注 / 粉丝 / 晃友列表', () => {
  const card = (id: string, following = false) => ({
    accountId: id,
    displayName: `人${id}`,
    level: 1,
    relation: { following, followedBy: false },
  });

  it('标题跟着页签,三个页签各自的接口和空态', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u2/followers?limit=20',
      json(200, { items: [] }),
    );
    fakeState.responses.set(
      'GET /v1/social/users/u2/friends?limit=20',
      json(200, { items: [] }),
    );
    fakeState.responses.set(
      'GET /v1/social/users/u2/following?limit=20',
      json(200, { items: [] }),
    );
    const tree = await render(<FollowsPage accountId="u2" kind="Followers" />);
    expect(allText(tree.root)).toContain('还没有粉丝');
    await act(async () =>
      pressable(tree.root, 'follows-tab-Friends').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('互相关注后就是晃友');
    await act(async () =>
      pressable(tree.root, 'follows-tab-Following').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('还没有关注任何人');
  });

  it('每行:点开主页,别人有「发私聊」和关注按钮,自己那行没有;关注失败改回并提示', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/u2/following?limit=20',
      json(200, { items: [card('a1'), card('u3')] }),
    );
    fakeState.responses.set('POST /v1/social/follows/u3', json(503, {}));
    const tree = await render(<FollowsPage accountId="u2" kind="Following" />);
    const row = (id: string) => byTestId(tree.root, `user-${id}`);
    expect(
      row('a1').findAll(n => n.props.testID === 'user-follow'),
    ).toHaveLength(0);
    expect(
      row('u3').findAll(n => n.props.testID === 'user-direct').length,
    ).toBeGreaterThan(0);

    await act(async () => pressable(tree.root, 'user-u3').props.onPress());
    expect(fakeState.calls).toContainEqual(['openPage', 'user|u3']);
    const direct = row('u3').findAll(
      n =>
        n.props.testID === 'user-direct' &&
        typeof n.props.onPress === 'function',
    )[0]!;
    await act(async () => direct.props.onPress());
    expect(fakeState.calls).toContainEqual(['openPage', 'direct|u3']);

    const follow = row('u3').findAll(
      n =>
        n.props.testID === 'user-follow' &&
        typeof n.props.onPress === 'function',
    )[0]!;
    await act(async () => follow.props.onPress());
    await flush();
    expect(fakeState.calls).toContainEqual([
      'toast',
      '网络不太好，请稍后再试（503）',
    ]);
    expect(allText(row('u3'))).toContain('关注');
    expect(allText(row('u3'))).not.toContain('已关注');
  });
});

describe('装饰字体', () => {
  it('标签和等级徽章用打包的霞鹜文楷子集,不再提示缺字体', async () => {
    const warn = jest.spyOn(console, 'warn').mockImplementation(() => {});
    fakeState.responses.set('GET /v1/social/users/u2', json(200, profile()));
    const tree = await render(<UserPage accountId="u2" />);
    const families = tree.root
      .findAll(n => n.props.style != null && typeof n.type === 'string')
      .map(n => flatStyle(n).fontFamily)
      .filter(Boolean);
    expect(families).toContain('LXGWWenKaiTC');
    expect(warn.mock.calls.flat().join('\n')).not.toContain('design-rn');
    warn.mockRestore();
  });
});
