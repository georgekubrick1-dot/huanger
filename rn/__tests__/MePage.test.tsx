import React from 'react';
import { Keyboard, Platform } from 'react-native';
import type { KeyboardEvent } from 'react-native';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { MePage } from '../src/pages/me/MePage';
import { MyRoutesPage } from '../src/pages/me/MyRoutesPage';
import { bizApi } from '../src/api';
import { EditProfilePage } from '../src/pages/me/EditProfilePage';
import {
  FavoritesPage,
  decodePlaceCursor,
  placesPage,
} from '../src/pages/me/FavoritesPage';
import { favoriteTime } from '../src/ui/miniapp';
import { XhThemeProvider } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

beforeEach(resetFakeHost);

const mounted = new Set<ReactTestRenderer.ReactTestRenderer>();
async function unmount(tree: ReactTestRenderer.ReactTestRenderer) {
  await act(async () => tree.unmount());
  mounted.delete(tree);
}
afterEach(async () => {
  for (const tree of mounted) {
    await unmount(tree);
  }
});

async function render(el: React.ReactElement) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(<XhThemeProvider>{el}</XhThemeProvider>);
    mounted.add(tree);
  });
  return tree;
}

const press = async (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  act(async () =>
    // 设计库的 Touch 会调 event.stopPropagation()
    pressable(tree.root, id).props.onPress({ stopPropagation() {} }),
  );

const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });

const ME_BODY = {
  accountId: 'a1',
  displayName: '晃友小王',
  signature: '周末出门晃',
  tags: ['咖啡', '徒步'],
  level: 2,
  counts: { following: 12, followers: 12345, friends: 3 },
};
const MEMBER_BODY = {
  total: { points: 120, level: 3, display: 'LV3', nextGap: 30 },
  tracks: [
    {
      code: 'DINING_RADAR',
      name: '干饭雷达',
      points: 4,
      level: 2,
      active: true,
    },
    {
      code: 'ACTIVE_DAYS',
      name: '活跃天数',
      points: 0,
      level: 0,
      active: true,
    },
  ],
  certifications: [],
  featuredBadges: ['DINING_RADAR', 'UNKNOWN_X'],
  featuredMode: 'MANUAL',
};

describe('「我的」RN 版', () => {
  it('资料、等级与佩戴勋章、计数、标签;深浅色跟随宿主', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set('GET /v1/membership/me', ok(MEMBER_BODY));
    const tree = await render(<MePage />);
    const text = allText(tree.root);
    expect(text).toContain('晃友小王');
    // 没设头像:设计库默认头像(avatar-fallback),不画昵称首字
    expect(byTestId(tree.root, 'avatar-fallback')).toBeTruthy();
    expect(text.startsWith('晃|')).toBe(false);
    // 「我的」是底部 Tab 一级页:顶栏没有返回
    expect(
      tree.root.findAll(n => n.props.accessibilityLabel === '返回').length,
    ).toBe(0);
    // 没有返回时创建AI形象放在顶栏水平居中的那一层
    expect(byTestId(tree.root, 'profile-top-bar-center')).toBeTruthy();
    expect(text).toContain('L3'); // 等级徽章:会员总等级优先于资料里的等级
    expect(text).toContain('1.2万');
    // Figma 定稿只有关注 / 粉丝两个计数
    expect(text).not.toContain('晃友|');
    // 标签画成小程序同款胶囊(图标 + 文字),不再用「·」拼成一行
    expect(byTestId(tree.root, 'me-tag-list')).toBeTruthy();
    expect(text).toContain('咖啡|徒步');
    expect(text).toContain('周末出门晃');
    expect(text).toContain('情报站');
    expect(text).not.toContain('邀请码');
    expect(tree.root.findAll(n => n.props.testID === 'me-invite')).toHaveLength(
      0,
    );
    expect(text).toContain('我的收藏');
    // 只画有图的佩戴勋章
    expect(
      tree.root.findAll(n => n.props.testID === 'me-medal-DINING_RADAR').length,
    ).toBeGreaterThan(0);
    expect(
      tree.root.findAll(n => n.props.testID === 'me-medal-UNKNOWN_X'),
    ).toHaveLength(0);
    // 成长线佩戴位用 APK 里的新稿小图
    expect(byTestId(tree.root, 'me-medal-small-DINING_RADAR')).toBeTruthy();
    const bg = () => flatStyle(byTestId(tree.root, 'rn-me')).backgroundColor;
    const levelColors = () =>
      byTestId(tree.root, 'profile-level-badge')
        .findAll(n => n.props.children === 'L3')
        .map(n => flatStyle(n).color);
    expect(levelColors()).toContain('#656565');
    expect(bg()).toBe('#FAF6F0');
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(bg()).toBe('#232323');
    expect(levelColors()).toContain('#FFFFFF');
    // 编辑资料与「更换封面」同款半透明深色胶囊,压在照片上深浅色不变
    expect(flatStyle(byTestId(tree.root, 'me-edit')).backgroundColor).toBe(
      'rgba(35,35,35,0.38)',
    );
    expect(byTestId(tree.root, 'profile-level-paper')).toBeTruthy();
  });

  it('佩戴开路人时使用 APK 本地小图（母版小图列），设计库没收录也能显示', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set(
      'GET /v1/membership/me',
      ok({
        ...MEMBER_BODY,
        tracks: [
          ...MEMBER_BODY.tracks,
          {
            code: 'ROUTE_PIONEER',
            name: '开路人',
            points: 1,
            level: 1,
            active: true,
          },
        ],
        featuredBadges: ['ROUTE_PIONEER'],
      }),
    );
    const tree = await render(<MePage />);
    expect(byTestId(tree.root, 'me-medal-ROUTE_PIONEER')).toBeTruthy();
    expect(
      tree.root.findAll(
        n =>
          n.props.source?.uri ===
          'asset:/membership/route-pioneer-l1-small-lit.webp',
      ),
    ).not.toHaveLength(0);
    // 不再拿 288px 大图缩到佩戴位
    expect(
      tree.root.findAll(
        n =>
          n.props.source?.uri === 'asset:/membership/route-pioneer-l1-lit.webp',
      ),
    ).toHaveLength(0);
  });

  it('入口:编辑资料、关注、粉丝、会员中心、情报站、收藏;右上角没有分享', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const tree = await render(<MePage />);
    for (const id of [
      'me-edit',
      'me-add-tag',
      'me-following',
      'me-followers',
      'me-routes',
      'me-level',
      'me-tips',
      'me-favorites',
    ]) {
      await press(tree, id);
    }
    const opened = fakeState.calls
      .filter(c => c[0] === 'openPage')
      .map(c => c[1]);
    expect(opened).toEqual([
      'edit',
      'edit',
      'follows|me|Following',
      'follows|me|Followers',
      'rn|XhMyRoutes|{}',
      'membership',
      'tips',
      'favorites',
    ]);
    expect(fakeState.calls).not.toContainEqual(['openSettings']);
    expect(
      tree.root.findAll(
        n => n.props.accessibilityLabel === '分享' && n.props.onPress,
      ),
    ).toHaveLength(0);
    expect(
      tree.root.findAll(n => n.props.testID === 'share-card-sheet'),
    ).toHaveLength(0);
  });

  it('资料取失败:同 Compose 的错误文案,重新加载再取', async () => {
    fakeState.responses.set('GET /v1/social/users/me', { status: 0, body: '' });
    const tree = await render(<MePage />);
    expect(allText(tree.root)).toContain('网络不通，请检查网络后重试');
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    await press(tree, 'me-retry');
    expect(allText(tree.root)).toContain('晃友小王');
  });

  it('粉丝右侧显示本人路线计数，但不铺路线卡片', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set(
      'GET /v1/routes/mine?limit=50',
      ok({ items: [{ id: 'r1' }, { id: 'r2' }], nextCursor: null }),
    );
    const tree = await render(<MePage />);
    expect(allText(byTestId(tree.root, 'me-routes'))).toBe('2|路线');
    expect(
      tree.root.findAll(n => n.props.testID === 'profile-routes'),
    ).toHaveLength(0);
    expect(
      fakeState.calls.some(c => String(c[2]).startsWith('/v1/routes?')),
    ).toBe(false);
  });

  it('计数失败不冒充零条，路线入口仍能打开', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set('GET /v1/routes/mine?limit=50', {
      status: 500,
      body: '',
    });
    const tree = await render(<MePage />);
    expect(allText(byTestId(tree.root, 'me-routes'))).toBe('—|路线');
    await press(tree, 'me-routes');
    expect(fakeState.calls).toContainEqual(['openPage', 'rn|XhMyRoutes|{}']);
  });

  it('路线计数遍历分页，不把第一页条数当总数', async () => {
    fakeState.responses.set(
      'GET /v1/routes/mine?limit=50',
      ok({ items: [{ id: 'r1' }], nextCursor: 'next' }),
    );
    fakeState.responses.set(
      'GET /v1/routes/mine?cursor=next&limit=50',
      ok({ items: [{ id: 'r2' }], nextCursor: null }),
    );
    expect(await bizApi.myRouteCount()).toBe(2);
  });

  it('本人列表显示私人路线和草稿，点击进入详情', async () => {
    fakeState.responses.set(
      'GET /v1/routes/mine?limit=20',
      ok({
        items: [
          {
            id: 'r1',
            title: '未公开的周末路线',
            status: 'DRAFT',
            visibility: 'PRIVATE',
          },
        ],
        nextCursor: null,
      }),
    );
    const tree = await render(<MyRoutesPage />);
    expect(allText(tree.root)).toContain('我的路线');
    expect(allText(tree.root)).toContain('未公开的周末路线');
    const card = byTestId(tree.root, 'discover-route-r1');
    await act(async () =>
      card
        .findAll(n => typeof n.props.onPress === 'function')[0]!
        .props.onPress(),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'route|r1']);
  });

  it('本人列表没有路线时显示空态', async () => {
    fakeState.responses.set(
      'GET /v1/routes/mine?limit=20',
      ok({ items: [], nextCursor: null }),
    );
    const tree = await render(<MyRoutesPage />);
    expect(allText(tree.root)).toContain('还没有自己的路线');
  });
});

const pressLabel = async (
  tree: ReactTestRenderer.ReactTestRenderer,
  label: string,
) =>
  act(async () =>
    tree.root
      .findAll(n => n.props.accessibilityLabel === label && n.props.onPress)[0]!
      .props.onPress({ stopPropagation() {} }),
  );

const typeInto = async (
  tree: ReactTestRenderer.ReactTestRenderer,
  id: string,
  v: string,
) =>
  act(async () =>
    tree.root
      .findAll(n => n.props.testID === id && n.props.onChangeText)[0]!
      .props.onChangeText(v),
  );

describe('「我的」0 级', () => {
  it('还没等级也画等级徽章「L0」,点了进会员中心', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ ...ME_BODY, level: 0 }),
    );
    fakeState.responses.set('GET /v1/membership/me', { status: 500, body: '' });
    const tree = await render(<MePage />);
    expect(allText(tree.root)).toContain('L0');
    await press(tree, 'me-level');
    expect(fakeState.calls).toContainEqual(['openPage', 'membership']);
  });
});

describe('编辑资料 RN 版', () => {
  it('总览:主页完整度、三项资料、基本信息', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const tree = await render(<EditProfilePage />);
    const text = allText(tree.root);
    // 昵称、签名、标签已填,头像、性别、生日、地区、封面没有
    expect(text).toContain('主页完整度');
    expect(text).toContain('3/8');
    // 没设封面:不铺图,只有深色底
    expect(() => byTestId(tree.root, 'edit-cover-image')).toThrow();
    // 没设头像:设计库默认头像,相机与「更换头像」照常
    expect(byTestId(tree.root, 'avatar-fallback')).toBeTruthy();
    expect(text).toContain('更换头像');
    expect(text).not.toContain('|晃|');
    for (const s of [
      '昵称',
      '晃友小王',
      '个性标签',
      '2 个',
      '个性签名',
      '基本信息',
    ]) {
      expect(text).toContain(s);
    }
    // 预览主页在顶栏居中层里,点了去自己的主页
    const center = byTestId(tree.root, 'edit-top-bar-center');
    expect(center.props.pointerEvents).toBe('box-none');
    await act(async () =>
      center
        .findAll(
          n => n.props.accessibilityLabel === '预览主页' && n.props.onPress,
        )[0]!
        .props.onPress({ stopPropagation() {} }),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'user|me']);
  });

  it('换封面:原生选图、按 PROFILE_COVER 上传后保存 coverMediaId,封面铺上并算进完整度', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set('PATCH /account/me', ok({}));
    fakeState.picks = ['file:///cache/rn-picks/c.jpg'];
    const tree = await render(<EditProfilePage />);
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ ...ME_BODY, coverUrl: 'https://oss.example/cover.jpg' }),
    );
    await press(tree, 'edit-cover');
    expect(fakeState.calls).toContainEqual([
      'uploadImage',
      'file:///cache/rn-picks/c.jpg',
      'PROFILE_COVER',
    ]);
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({ coverMediaId: 'm-1' });
    expect(fakeState.calls).toContainEqual(['toast', '封面已更新']);
    expect(fakeState.calls).not.toContainEqual(['toast', '即将开放']);
    expect(byTestId(tree.root, 'edit-cover-image')).toBeTruthy();
    expect(allText(tree.root)).toContain('4/8');
  });

  it('换封面:取消选图不上传', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.picks = [null];
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-cover');
    expect(fakeState.calls.some(c => c[0] === 'uploadImage')).toBe(false);
  });

  it('基本信息:选性别直接保存;已填的生日、地区显示在行上并算进完整度', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({
        ...ME_BODY,
        birthDecade: '00',
        region: {
          type: 'MAINLAND',
          text: '湖北 武汉 武昌',
          district: { code: '420106', name: '武昌' },
        },
      }),
    );
    fakeState.responses.set('GET /account/me', ok({ birthday: '2001-05-04' }));
    fakeState.responses.set('PATCH /account/me', ok({}));
    const tree = await render(<EditProfilePage />);
    const text = allText(tree.root);
    expect(text).toContain('2001-05-04');
    expect(text).toContain('湖北 武汉 武昌');
    expect(text).toContain('5/8');
    await press(tree, 'edit-row-gender');
    await press(tree, 'gender-FEMALE');
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({ gender: 'FEMALE' });
    expect(fakeState.calls).not.toContainEqual(['toast', '即将开放']);
  });

  it('换头像:原生选图、上传后立即保存', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set('PATCH /account/me', ok(ME_BODY));
    fakeState.picks = ['file:///cache/rn-picks/x.jpg'];
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-avatar');
    expect(fakeState.calls).toContainEqual([
      'uploadImage',
      'file:///cache/rn-picks/x.jpg',
      'AVATAR',
    ]);
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({ avatarMediaId: 'm-1' });
    expect(fakeState.calls).toContainEqual(['toast', '头像已更新']);
  });

  it('换头像上传中:加载圈在整页正中的浮层里,不挤在头像/封面按钮里;传完浮层消失', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.picks = ['file:///cache/rn-picks/x.jpg'];
    let finish: (u: unknown) => void = () => {};
    const spy = jest
      .spyOn(bizApi, 'updateProfile')
      .mockImplementation(() => new Promise(r => (finish = r)) as never);
    const tree = await render(<EditProfilePage />);
    let done!: Promise<unknown>;
    await act(async () => {
      done = pressable(tree.root, 'edit-avatar').props.onPress({
        stopPropagation() {},
      });
    });
    const overlay = byTestId(tree.root, 'edit-uploading');
    const s = flatStyle(overlay);
    expect(s).toMatchObject({
      position: 'absolute',
      top: 0,
      bottom: 0,
      left: 0,
      right: 0,
      alignItems: 'center',
      justifyContent: 'center',
    });
    expect(
      overlay.findAllByProps({ testID: 'spinner' }).length,
    ).toBeGreaterThan(0);
    expect(
      byTestId(tree.root, 'edit-avatar').findAllByProps({ testID: 'spinner' }),
    ).toHaveLength(0);
    expect(
      byTestId(tree.root, 'edit-cover').findAllByProps({ testID: 'spinner' }),
    ).toHaveLength(0);
    await act(async () => {
      finish({ ...ME_BODY });
      await done;
    });
    expect(() => byTestId(tree.root, 'edit-uploading')).toThrow();
    spy.mockRestore();
  });

  it('编辑标签页随软键盘让开:保存栏垫起被盖住的高度,收起复原,系统已缩窗时不重复让', async () => {
    type Fn = (e: KeyboardEvent) => void;
    const listeners: Record<string, Fn> = {};
    const spy = jest
      .spyOn(Keyboard, 'addListener')
      .mockImplementation((name, fn) => {
        listeners[name] = fn;
        return { remove: () => delete listeners[name] } as never;
      });
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-row-tags');
    expect(byTestId(tree.root, 'edit-new-tag')).toBeTruthy();
    const pad = () =>
      flatStyle(byTestId(tree.root, 'edit-save-bar')).paddingBottom as number;
    const base = pad();
    const root = byTestId(tree.root, 'edit-profile');
    act(() =>
      root.props.onLayout({ nativeEvent: { layout: { height: 800 } } }),
    );
    const show = Platform.OS === 'ios' ? 'keyboardWillShow' : 'keyboardDidShow';
    const hide = Platform.OS === 'ios' ? 'keyboardWillHide' : 'keyboardDidHide';
    act(() =>
      listeners[show]!({
        endCoordinates: { screenY: 500, height: 300 },
      } as KeyboardEvent),
    );
    expect(pad()).toBe(8 + 300);
    act(() => listeners[hide]!({} as KeyboardEvent));
    expect(pad()).toBe(base);
    act(() =>
      root.props.onLayout({ nativeEvent: { layout: { height: 500 } } }),
    );
    act(() =>
      listeners[show]!({
        endCoordinates: { screenY: 500, height: 300 },
      } as KeyboardEvent),
    );
    expect(pad()).toBe(base);
    expect(
      byTestId(tree.root, 'edit-scroll').props.keyboardShouldPersistTaps,
    ).toBe('handled');
    spy.mockRestore();
  });

  it('单项编辑标签:删掉一个、加自定义,「保存」只提交这一项,回到总览', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    fakeState.responses.set(
      'PATCH /account/me',
      ok({ ...ME_BODY, tags: ['徒步'] }),
    );
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-row-tags');
    expect(allText(tree.root)).toContain('选择你的个性标签');
    // 没填性别:不画性别标签段
    expect(allText(tree.root)).not.toContain('性别标签（不占自选名额）');
    await press(tree, 'edit-tag-咖啡');
    await typeInto(tree, 'edit-new-tag', '露营');
    await press(tree, 'edit-add-tag');
    await pressLabel(tree, '保存');
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({ tags: ['徒步', '露营'] });
    expect(fakeState.calls).toContainEqual(['toast', '资料已保存']);
    expect(allText(tree.root)).toContain('主页完整度');
  });

  it('标签目录照小程序:点选、前四类合计 8 个后置灰,总数 10;性别标签可隐藏', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ ...ME_BODY, tags: [], gender: 'MALE', genderTagHidden: false }),
    );
    fakeState.responses.set('PATCH /account/me', ok(ME_BODY));
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-row-tags');
    const text = allText(tree.root);
    for (const t of [
      '性格相处',
      '出行习惯',
      '口味档案',
      '日常节奏',
      '结伴偏好',
      '兴趣偏好',
      '男生 · 隐藏',
    ]) {
      expect(text).toContain(t);
    }
    const limited = [
      '熟了话多',
      '不冷场选手',
      '守时达人',
      '偶尔发呆',
      '轻微社恐',
      '完美主义',
      '旅行特种兵',
      '说走就走',
    ];
    for (const t of limited) {
      await press(tree, `tag-option-${t}`);
    }
    expect(allText(tree.root)).toContain('已选标签 8/10');
    // 前四类满 8:攻略控不可点;结伴、兴趣仍可选
    const blocked = tree.root.findAll(
      n => n.props.testID === 'tag-option-攻略控' && n.props.accessibilityState,
    )[0]!;
    expect(blocked.props.accessibilityState).toEqual({
      checked: false,
      disabled: true,
    });
    await press(tree, 'tag-option-神仙拍摄');
    await press(tree, 'tag-option-二次元');
    expect(allText(tree.root)).toContain('已选标签 10/10');
    // 总数满 10:自定义不能加
    await typeInto(tree, 'edit-new-tag', '露营');
    await press(tree, 'edit-add-tag');
    expect(allText(tree.root)).toContain('已选标签 10/10');
    // 再点一次取消
    await press(tree, 'tag-option-熟了话多');
    expect(allText(tree.root)).toContain('已选标签 9/10');
    await press(tree, 'tag-option-gender');
    expect(allText(tree.root)).toContain('男生 · 恢复显示');
    await pressLabel(tree, '保存');
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({
      tags: [...limited.slice(1), '神仙拍摄', '二次元'],
      genderTagHidden: true,
    });
  });

  it('自定义标签最多 4 个字,重复提示已存在', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-row-tags');
    await typeInto(tree, 'edit-new-tag', '五个字标签');
    expect(pressable(tree.root, 'edit-add-tag').props.disabled).toBe(true);
    await typeInto(tree, 'edit-new-tag', '咖啡');
    expect(pressable(tree.root, 'edit-add-tag').props.disabled).toBe(true);
  });

  it('昵称为空:提示「请填一个昵称」且不提交', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const tree = await render(<EditProfilePage />);
    await press(tree, 'edit-row-name');
    await typeInto(tree, 'edit-name', ' ');
    await pressLabel(tree, '保存资料');
    expect(fakeState.calls.some(c => c[1] === 'PATCH')).toBe(false);
    expect(allText(tree.root)).toContain('请填一个昵称');
  });

  it('封面:浅色保持 #232323;深色照「编辑资料 · 深色」稿 #404040、无分隔线;卡片 #181717 无描边,完整度卡顶 271 被头像压住', async () => {
    fakeState.responses.set('GET /v1/social/users/me', ok(ME_BODY));
    const light = await render(<EditProfilePage />);
    const ls = flatStyle(byTestId(light.root, 'edit-cover-area'));
    expect(ls.backgroundColor).toBe('#232323');
    expect(ls.borderBottomWidth ?? 0).toBe(0);
    let dark!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      dark = ReactTestRenderer.create(
        <XhThemeProvider scheme="dark">
          <EditProfilePage />
        </XhThemeProvider>,
      );
    });
    const ds = flatStyle(byTestId(dark.root, 'edit-cover-area'));
    expect(ds.backgroundColor).toBe('#404040');
    expect(ds.borderBottomWidth ?? 0).toBe(0);
    const card = flatStyle(byTestId(dark.root, 'edit-completeness'));
    expect(card.backgroundColor).toBe('#181717');
    // 完整度卡顶 = 封面 240 + 31 = 271,头像底边 179.4 + 103 = 282.4
    const body = flatStyle(byTestId(dark.root, 'edit-body'));
    expect(240 + Number(body.marginTop)).toBe(271);
  });
});

describe('我的收藏 RN 版', () => {
  it('地点游标:一种类型翻完接着下一种', async () => {
    expect(decodePlaceCursor(null)).toEqual({ type: 'SHOP', inner: null });
    expect(decodePlaceCursor('SCENIC:abc')).toEqual({
      type: 'SCENIC',
      inner: 'abc',
    });
    expect(decodePlaceCursor('HOTEL:')).toEqual({ type: 'HOTEL', inner: null });
    fakeState.responses.set(
      'GET /v1/favorites?targetType=SHOP&limit=20',
      ok({ items: [], nextCursor: null }),
    );
    expect((await placesPage(null, 20)).nextCursor).toBe('SCENIC:');
    fakeState.responses.set(
      'GET /v1/favorites?targetType=HOTEL&limit=20',
      ok({ items: [] }),
    );
    expect((await placesPage('HOTEL:', 20)).nextCursor).toBeNull();
  });

  it('点开去详情,取消收藏从列表拿掉并提示', async () => {
    fakeState.responses.set(
      'GET /v1/favorites?targetType=SHOP&limit=20',
      ok({
        items: [{ targetType: 'SHOP', targetId: 's1', title: '老街面馆' }],
        nextCursor: null,
      }),
    );
    fakeState.responses.set(
      'GET /v1/favorites?targetType=SCENIC&limit=20',
      ok({ items: [] }),
    );
    fakeState.responses.set(
      'GET /v1/favorites?targetType=HOTEL&limit=20',
      ok({ items: [] }),
    );
    fakeState.responses.set('DELETE /v1/favorites/SHOP/s1', ok({}));
    const tree = await render(<FavoritesPage />);
    expect(allText(tree.root)).toContain('老街面馆');
    await press(tree, 'fav-SHOP-s1');
    expect(fakeState.calls).toContainEqual(['openPage', 'shop|s1']);
    await press(tree, 'fav-remove-s1');
    expect(fakeState.calls).toContainEqual(['toast', '已取消收藏']);
    expect(allText(tree.root)).not.toContain('老街面馆');
  });

  it('小程序样式:类型小标、收藏时间、末尾「已展示全部收藏」与「收藏只对你可见」;空态去发现', async () => {
    fakeState.responses.set(
      'GET /v1/favorites?targetType=SHOP&limit=20',
      ok({
        items: [
          {
            targetType: 'SHOP',
            targetId: 's1',
            title: '老街面馆',
            createdAt: '2025-03-04T02:00:00Z',
          },
        ],
        nextCursor: null,
      }),
    );
    fakeState.responses.set(
      'GET /v1/favorites?targetType=SCENIC&limit=20',
      ok({ items: [] }),
    );
    fakeState.responses.set(
      'GET /v1/favorites?targetType=HOTEL&limit=20',
      ok({ items: [] }),
    );
    fakeState.responses.set(
      'GET /v1/favorites?targetType=ROUTE&limit=20',
      ok({ items: [] }),
    );
    const tree = await render(<FavoritesPage />);
    const text = allText(tree.root);
    expect(text).toContain('|店铺|');
    expect(text).toContain('2025年3月4日');
    expect(text).toContain('收藏只对你可见');
    await press(tree, 'fav-tab-Routes');
    expect(allText(tree.root)).toContain('还没有收藏路线');
    expect(allText(tree.root)).toContain(
      '收藏心动路线，之后可以更快找到并查看行程。',
    );
    await press(tree, 'fav-explore');
    expect(fakeState.calls).toContainEqual(['openPage', 'tab|Discover']);
  });

  it('收藏时间:今天、昨天、今年、往年', () => {
    const now = Date.parse('2026-11-09T06:00:00Z');
    expect(favoriteTime('2026-11-09T01:05:00Z', now)).toBe('今天 09:05');
    expect(favoriteTime('2026-11-08T01:05:00Z', now)).toBe('昨天 09:05');
    expect(favoriteTime('2026-10-01T01:05:00Z', now)).toBe('10月1日');
    expect(favoriteTime(null, now)).toBe('');
  });
});
