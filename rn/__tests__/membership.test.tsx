import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { MembershipPage } from '../src/pages/membership/MembershipPage';
import { BadgePage } from '../src/pages/membership/BadgePage';
import { MEMBER_DARK, MEMBER_LIGHT } from '../src/pages/membership/memberLook';
import { BadgeWearPage } from '../src/pages/membership/BadgeWearPage';
import { ContributionsPage } from '../src/pages/membership/ContributionsPage';
import {
  TipDetailPage,
  TipRecordsPage,
  TipsPage,
  statusTone,
} from '../src/pages/membership/TipsPage';
import { TipComposePage } from '../src/pages/membership/TipComposePage';
import { emptyForm, tipForms } from '../src/pages/membership/tipForms';
import type { TipRule } from '../src/api';
import { XhThemeProvider, getXhTheme } from '../src/theme';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';
import { bizPage } from '../src/nav';

beforeEach(resetFakeHost);

async function render(el: React.ReactElement) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(<XhThemeProvider>{el}</XhThemeProvider>);
  });
  return tree;
}
const press = async (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  act(async () => pressable(tree.root, id).props.onPress());
const type = async (
  tree: ReactTestRenderer.ReactTestRenderer,
  id: string,
  v: string,
) =>
  act(async () =>
    tree.root
      .findAll(n => n.props.testID === id && n.props.onChangeText)[0]!
      .props.onChangeText(v),
  );
const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });

const MEMBER = {
  total: {
    points: 120,
    level: 3,
    display: 'LV3',
    nextGap: 30,
    thresholds: [10, 50, 100, 150],
  },
  tracks: [
    {
      code: 'DINING_RADAR',
      name: '干饭雷达',
      points: 13,
      level: 2,
      active: true,
      display: 'LV2',
      nextGap: 12,
      thresholds: [5, 10, 25],
      maxLevelAt: '2026-11-01T02:00:00Z',
    },
    {
      code: 'ACTIVE_DAYS',
      name: '活跃天数',
      points: 0,
      level: 0,
      active: true,
      display: 'LV0',
      nextGap: 3,
      thresholds: [3],
    },
  ],
  certifications: [],
  featuredBadges: ['DINING_RADAR'],
  featuredMode: 'MANUAL',
};
const useMember = () => {
  fakeState.responses.set('GET /v1/membership/me', ok(MEMBER));
  fakeState.responses.set(
    'GET /v1/social/users/me',
    ok({ displayName: '晃友小王' }),
  );
};

describe('会员中心 RN 版', () => {
  it('会员卡、推荐行动、三组勋章墙;深色下卡片跟着变', async () => {
    useMember();
    const tree = await render(<MembershipPage />);
    const t = allText(tree.root);
    for (const s of [
      'L3',
      '总等级',
      '总积分',
      '120',
      '距 L4 还差 30 分',
      '成长规则',
      '推荐行动',
      '投稿情报',
      '分享路书',
      '去投稿',
      '行为勋章',
      '贡献勋章',
      '认证勋章',
      '本地推荐官',
      '未获得',
      '未解锁',
      '我的投稿',
      '贡献流水',
    ]) {
      expect(t).toContain(s);
    }
    // 深浅两套定稿:卡片底浅色白、深色 #404040,页面底跟着换
    expect(
      flatStyle(byTestId(tree.root, 'member-actions')).backgroundColor,
    ).toBe(MEMBER_LIGHT.card);
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(
      flatStyle(byTestId(tree.root, 'member-actions')).backgroundColor,
    ).toBe(MEMBER_DARK.card);
    expect(flatStyle(byTestId(tree.root, 'membership')).backgroundColor).toBe(
      MEMBER_DARK.page,
    );
  });

  it('0.7.2 总等级清零:会员卡写空状态和新规则一行,有等级时不写', async () => {
    fakeState.responses.set(
      'GET /v1/membership/me',
      ok({
        ...MEMBER,
        ruleVersion: 2,
        total: {
          points: 0,
          level: 0,
          display: 'LV0',
          nextGap: 10,
          thresholds: [10, 50],
        },
      }),
    );
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ displayName: '晃友小王' }),
    );
    const tree = await render(<MembershipPage />);
    const t = allText(tree.root);
    expect(t).toContain(
      '还没有等级：分享办成的计开路人积分，分享卡住的计修路人积分',
    );
    expect(t).toContain('2026 年 12 月起新规则，旧等级已清零');
    expect(t).toContain('距 L1 还差 10 分');
  });

  it('有总等级时不出清零空状态', async () => {
    useMember();
    const tree = await render(<MembershipPage />);
    expect(allText(tree.root)).not.toContain('旧等级已清零');
  });

  it('推荐行动交给宿主,勋章进详情,管理佩戴、全部贡献记录', async () => {
    useMember();
    const tree = await render(<MembershipPage />);
    await press(tree, 'member-action-ShareRoutebook');
    await press(tree, 'medal-DINING_RADAR');
    await press(tree, 'membership-wear');
    await press(tree, 'membership-units');
    await press(tree, 'membership-tips');
    expect(fakeState.calls).toEqual(
      expect.arrayContaining([
        ['memberAction', 'ShareRoutebook'],
        ['openPage', 'badge|DINING_RADAR'],
        ['openPage', 'wear'],
        ['openPage', 'units|'],
        ['openPage', 'rn|XhTipRecords|{}'],
      ]),
    );
  });

  it('返回键排在铺满顶栏的标题之后(不被盖住),点了回上一页', async () => {
    useMember();
    const tree = await render(<MembershipPage />);
    const back = byTestId(tree.root, 'membership-back');
    // 往上找到同时装着标题的那层(顶栏),再比较两者在它下面的先后
    const isHeader = (n: ReactTestRenderer.ReactTestInstance) =>
      n.props.accessibilityRole === 'header';
    let bar = back.parent!;
    while (bar.findAll(isHeader).length === 0) bar = bar.parent!;
    const kids = bar.children.filter(
      (k): k is ReactTestRenderer.ReactTestInstance => typeof k !== 'string',
    );
    const holds = (
      k: ReactTestRenderer.ReactTestInstance,
      n: ReactTestRenderer.ReactTestInstance,
    ) => k === n || k.findAll(x => x === n).length > 0;
    const header = bar.findAll(isHeader)[0]!;
    const title = kids.findIndex(k => holds(k, header));
    expect(title).toBeGreaterThanOrEqual(0);
    expect(kids.findIndex(k => holds(k, back))).toBeGreaterThan(title);
    await act(async () =>
      back
        .findAll(n => typeof n.props.onPress === 'function')[0]!
        .props.onPress(),
    );
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('从下一层返回(resumed 加一)时悄悄刷新:不重挂、不出加载中,换上新数据;刷新失败保留原数据', async () => {
    useMember();
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <MembershipPage resumed={0} />
        </XhThemeProvider>,
      );
    });
    const scroll = byTestId(tree.root, 'membership-scroll');
    expect(allText(tree.root)).toContain('120');
    fakeState.responses.set(
      'GET /v1/membership/me',
      ok({ ...MEMBER, total: { ...MEMBER.total, points: 137 } }),
    );
    await act(async () => {
      tree.update(
        <XhThemeProvider>
          <MembershipPage resumed={1} />
        </XhThemeProvider>,
      );
    });
    expect(byTestId(tree.root, 'membership-scroll')).toBe(scroll);
    expect(allText(tree.root)).toContain('137');
    fakeState.responses.delete('GET /v1/membership/me');
    await act(async () => {
      tree.update(
        <XhThemeProvider>
          <MembershipPage resumed={2} />
        </XhThemeProvider>,
      );
    });
    expect(allText(tree.root)).toContain('137');
  });

  it('成长规则弹层列出每级门槛', async () => {
    useMember();
    const tree = await render(<MembershipPage />);
    await press(tree, 'membership-rules');
    const t = allText(tree.root);
    expect(t).toContain('L1');
    expect(t).toContain('等级只升不降');
  });
});

describe('勋章详情 RN 版', () => {
  it('当前状态:门槛、本级进度、预览别的等级、去投稿', async () => {
    useMember();
    fakeState.responses.set(
      'GET /v1/membership/me/units?track=DINING_RADAR&limit=5',
      ok({ items: [] }),
    );
    const tree = await render(<BadgePage code="DINING_RADAR" />);
    const t = allText(tree.root);
    // 「累计 x / y」「佩戴后…」「左右滑动…」三行按用户要求去掉(2026-11-20)
    expect(t).not.toContain('累计 13 / 25');
    expect(t).not.toContain('别人在你的主页能看到');
    expect(t).not.toContain('左右滑动');
    expect(t).toContain('距 L3 还差 12 家店铺');
    expect(t).toContain('本级进度 3/15');
    expect(t).toContain('已佩戴 · 管理佩戴');
    await press(tree, 'badge-level-5');
    expect(allText(tree.root)).toContain('尚未解锁');
    await press(tree, 'badge-next');
    expect(fakeState.calls).toContainEqual(['openPage', 'tipnew|Dining|']);
  });

  it('历史记录:成长足迹与最近贡献;认证、认不出的 code', async () => {
    useMember();
    fakeState.responses.set(
      'GET /v1/membership/me/units?track=DINING_RADAR&limit=5',
      ok({
        items: [
          {
            id: 'u1',
            trackCode: 'DINING_RADAR',
            points: 1,
            status: 'VALID',
            reason: '采纳投稿',
          },
        ],
      }),
    );
    const tree = await render(<BadgePage code="DINING_RADAR" />);
    await press(tree, 'badge-tab-History');
    const t = allText(tree.root);
    expect(t).toContain('2 个等级已达成');
    expect(t).toContain('达成：2026/11/1');
    expect(t).toContain('+1 家');
    const cert = await render(<BadgePage code="LOCAL_GUIDE" />);
    expect(allText(cert.root)).toContain(
      '认证由运营审核开通，暂不支持在 App 里申请。',
    );
    const none = await render(<BadgePage code="NOPE" />);
    expect(allText(none.root)).toContain('该勋章暂不可查看，请返回会员中心');
  });
});

/**
 * 路书页顶上两枚徽章(开路人 / 修路人,Compose `LevelBadges`)点了打开 `badge|ROUTE_PIONEER`、`badge|ROUTE_FIXER`,
 * 宿主(RnMember)交给这一页 `code`。各自打开的是这一枚的详情,不是勋章墙;后端还没这条线时是空态不崩。
 */
describe('路书页徽章进的勋章详情', () => {
  const ROUTE_TRACKS = [
    {
      code: 'ROUTE_PIONEER',
      name: '开路人',
      points: 31,
      level: 4,
      active: true,
      display: 'LV4',
      nextGap: 12,
      thresholds: [1, 5, 15, 30, 43, 80, 120],
    },
    {
      code: 'ROUTE_FIXER',
      name: '修路人',
      points: 2,
      level: 1,
      active: true,
      display: 'LV1',
      nextGap: 3,
      thresholds: [1, 5, 15, 30, 50, 80, 120],
    },
  ];
  /** 详情大图(MedalImage)画的是哪条线。 */
  const medalCode = (tree: ReactTestRenderer.ReactTestRenderer) =>
    tree.root.findAll(
      n => n.props.testID === 'badge-art' && n.props.code != null,
    )[0]?.props.code;
  const useRouteMember = (tracks = ROUTE_TRACKS) =>
    fakeState.responses.set(
      'GET /v1/membership/me',
      ok({ ...MEMBER, tracks: [...MEMBER.tracks, ...tracks] }),
    );

  it('地址:badge|<成长线 code>,和 Compose BizPage.Badge 同一行', () => {
    expect(bizPage.badge('ROUTE_PIONEER')).toBe('badge|ROUTE_PIONEER');
    expect(bizPage.badge('ROUTE_FIXER')).toBe('badge|ROUTE_FIXER');
  });

  it('开路人:这一枚的大图、等级、门槛,去分享路书', async () => {
    useRouteMember();
    const tree = await render(<BadgePage code="ROUTE_PIONEER" />);
    const t = allText(tree.root);
    expect(t).toContain('开路人');
    // 「累计 x / y」一行按用户要求去掉(2026-11-20);0.7.2 起量词是「次」
    expect(t).not.toContain('累计 31 / 43');
    expect(t).toContain('距 L5 还差 12 次');
    expect(t).toContain('2026 年 12 月起新规则，旧等级已清零');
    expect(t).not.toContain('修路人');
    expect(t).not.toContain('干饭雷达');
    expect(medalCode(tree)).toBe('ROUTE_PIONEER');
    await press(tree, 'badge-next');
    expect(fakeState.calls).toContainEqual(['memberAction', 'ShareRoutebook']);
  });

  it('修路人:这一枚的大图、等级、门槛', async () => {
    useRouteMember();
    const tree = await render(<BadgePage code="ROUTE_FIXER" />);
    const t = allText(tree.root);
    expect(t).toContain('修路人');
    expect(t).not.toContain('累计 2 / 5');
    expect(t).toContain('2026 年 12 月起新规则，旧等级已清零');
    expect(t).not.toContain('开路人');
    expect(medalCode(tree)).toBe('ROUTE_FIXER');
  });

  it('后端还没有这条线:空态,不崩', async () => {
    useRouteMember([]);
    const tree = await render(<BadgePage code="ROUTE_FIXER" />);
    expect(allText(tree.root)).toContain('该勋章暂不可查看，请返回会员中心');
  });
});

describe('管理佩戴 RN 版', () => {
  it('灰的不能选,按顺序选,保存后提示并返回;恢复默认', async () => {
    useMember();
    fakeState.responses.set(
      'PUT /v1/membership/me/featured-badges',
      ok(MEMBER),
    );
    const tree = await render(<BadgeWearPage />);
    expect(allText(tree.root)).toContain('已选 1/3');
    expect(
      byTestId(tree.root, 'wear-ACTIVE_DAYS').props.accessibilityState.disabled,
    ).toBe(true);
    await press(tree, 'wear-DINING_RADAR');
    expect(allText(tree.root)).toContain('已选 0/3');
    await press(tree, 'wear-save');
    const put = fakeState.calls.find(c => c[1] === 'PUT');
    expect(JSON.parse(put![3] as string)).toEqual({
      mode: 'MANUAL',
      codes: [],
    });
    expect(fakeState.calls).toContainEqual(['toast', '佩戴已更新']);
    expect(fakeState.calls).toContainEqual(['goBack']);
    fakeState.calls.length = 0;
    await press(tree, 'wear-default');
    expect(
      JSON.parse(fakeState.calls.find(c => c[1] === 'PUT')![3] as string),
    ).toEqual({ mode: 'DEFAULT' });
  });
});

describe('贡献记录 RN 版', () => {
  it('线名换成名字,撤销是负分;到底一句', async () => {
    useMember();
    fakeState.responses.set(
      'GET /v1/membership/me/units?limit=20',
      ok({
        items: [
          {
            id: 'u2',
            trackCode: 'DINING_RADAR',
            points: 1,
            status: 'INVALID',
            reason: '',
          },
        ],
      }),
    );
    const tree = await render(<ContributionsPage track={null} />);
    const t = allText(tree.root);
    expect(t).toContain('全部贡献记录');
    expect(t).toContain('干饭雷达');
    expect(t).toContain('贡献撤销');
    expect(t).toContain('-1 家');
    expect(t).toContain('已显示全部贡献记录');
  });
});

describe('情报站 RN 版', () => {
  it('首页:小程序版页眉、三张投稿入口、报料记录入口', async () => {
    const tree = await render(<TipsPage />);
    const t = allText(tree.root);
    expect(t).toContain('你的私藏，');
    expect(t).toContain('值得被发现。');
    expect(t).toContain('推荐宝藏店铺');
    expect(t).toContain('推荐好玩去处');
    expect(t).toContain('分享我的机位');
    await press(tree, 'tips-new-Fun');
    expect(fakeState.calls).toContainEqual(['openPage', 'tipnew|Fun|']);
    await press(tree, 'tips-records');
    expect(fakeState.calls).toContainEqual(['openPage', 'rn|XhTipRecords|{}']);
    expect(statusTone('REJECTED')).toBe('neutral');
  });

  it('报料记录:按投稿线筛、状态与说明', async () => {
    fakeState.responses.set(
      'GET /v1/tips/mine?limit=20',
      ok({
        items: [
          {
            id: 't1',
            type: 'DINING_RADAR',
            name: '老街面馆',
            body: 'x',
            status: 'ADOPTED',
            createdAt: '2026-11-02T01:00:00Z',
          },
        ],
      }),
    );
    fakeState.responses.set(
      'GET /v1/tips/mine?type=PHOTO_SPOT_HUNTER&limit=20',
      ok({ items: [] }),
    );
    const tree = await render(<TipRecordsPage />);
    expect(allText(tree.root)).toContain('老街面馆');
    expect(allText(tree.root)).toContain('已采纳');
    await press(tree, 'tips-kind-Photo');
    expect(allText(tree.root)).toContain(
      '还没有这类报料，分享你的第一个发现吧。',
    );
  });

  it('未知审核状态显示中文兜底', () => {
    expect(tipForms.statusLabel('INTERNAL_UNKNOWN')).toBe('状态更新中');
  });

  it('明确测试投稿只显示中文测试说明,不把测试占位内容当作真实推荐', async () => {
    fakeState.responses.set(
      'GET /v1/tips/t1',
      ok({
        id: 't1',
        type: 'DINING_RADAR',
        name: 'QA_Noodle_Shop',
        body: 'Hot_dry_noodles_are_great_here_QA_test_only',
        status: 'SUBMITTED',
        details: { recommendedDishes: 'reganmian' },
      }),
    );
    const tree = await render(<TipDetailPage id="t1" />);
    const text = allText(tree.root);
    expect(text).toContain('测试投稿');
    expect(text).toContain('这是一条功能测试投稿');
    expect(text).not.toMatch(/QA_|Hot_dry|reganmian/);
    expect(text).not.toContain('审核进展');
    expect(text).not.toContain('预览链接');
  });

  it('正常英文店名与用户内容保持原样,刷新和深浅色切换可用', async () => {
    fakeState.responses.set(
      'GET /v1/tips/t1',
      ok({
        id: 't1',
        type: 'DINING_RADAR',
        name: 'Blue Bottle Coffee',
        body: 'Coffee is great',
        status: 'ADOPTED',
        reviewNote: '内容真实',
        resubmissionId: 't2',
        canResubmit: true,
      }),
    );
    fakeState.responses.set('GET /v1/tips/options', ok({ types: [] }));
    const tree = await render(<TipDetailPage id="t1" />);
    expect(allText(tree.root)).toContain('Blue Bottle Coffee');
    expect(allText(tree.root)).toContain('Coffee is great');
    expect(allText(tree.root).match(/审核说明：内容真实/g)).toHaveLength(1);
    expect(
      tree.root.findAll(n => n.props.testID === 'tip-resubmit'),
    ).toHaveLength(0);
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(flatStyle(byTestId(tree.root, 'tip-content')).backgroundColor).toBe(
      getXhTheme('dark').colors.surface.default,
    );
    await press(tree, 'tip-refresh');
    await press(tree, 'tip-resubmission');
    expect(fakeState.calls).toContainEqual(['openPage', 'tip|t2']);
  });

  it.each(['SUBMITTED', 'REVIEWING', 'ADOPTED', 'DUPLICATE', 'REJECTED'])(
    '详情状态 %s 有中文结果与失效图片提示',
    async status => {
      fakeState.responses.set(
        'GET /v1/tips/t1',
        ok({
          id: 't1',
          type: 'PHOTO_SPOT_HUNTER',
          name: '江滩日落',
          body: '傍晚光线很好',
          status,
          images: [{ mediaId: 'm1', url: null }],
          details: { bestTime: '傍晚' },
        }),
      );
      fakeState.responses.set('GET /v1/tips/options', ok({ types: [] }));
      const tree = await render(<TipDetailPage id="t1" />);
      expect(allText(tree.root)).toContain(tipForms.statusLabel(status));
      expect(allText(tree.root)).toContain('最佳拍摄时间：傍晚');
      expect(allText(tree.root)).toContain('图片已失效');
      expect(
        tree.root.findAll(n => n.props.testID === 'tip-timeline'),
      ).toHaveLength(0);
    },
  );

  it('详情:驳回可重提,类型相关的几行', async () => {
    fakeState.responses.set(
      'GET /v1/tips/t1',
      ok({
        id: 't1',
        type: 'DINING_RADAR',
        name: '老街面馆',
        body: '好吃',
        status: 'REJECTED',
        canResubmit: true,
        reviewNote: '图片不清楚',
        details: { reasonCodes: ['TASTY'], perPersonCents: 3850 },
      }),
    );
    fakeState.responses.set(
      'GET /v1/tips/options',
      ok({ types: [], diningReasons: [{ code: 'TASTY', name: '好吃' }] }),
    );
    const tree = await render(<TipDetailPage id="t1" />);
    const t = allText(tree.root);
    expect(t).toContain('没有通过，可以修改后重新提交一次');
    expect(t).toContain('审核说明：图片不清楚');
    expect(t).toContain('审核结果');
    expect(t).not.toContain('审核进展');
    expect(t).toContain('推荐理由：好吃');
    expect(t).toContain('人均：38.5 元');
    await press(tree, 'tip-resubmit');
    expect(fakeState.calls).toContainEqual(['openPage', 'tipnew|Dining|t1']);
  });
});

const OPTIONS = {
  types: [
    {
      type: 'PHOTO_SPOT_HUNTER',
      title: '分享我的机位',
      nameRequired: false,
      body: { min: 2, max: 200 },
      images: { min: 1, max: 3 },
    },
  ],
  diningReasons: [],
  venueCategories: [],
};

describe('写投稿 RN 版', () => {
  it('进来先定位;传图、检查、带幂等键提交,成功提示并返回', async () => {
    fakeState.responses.set('GET /v1/tips/options', ok(OPTIONS));
    fakeState.responses.set(
      'POST /v1/tips',
      ok({ id: 'n1', status: 'SUBMITTED' }),
    );
    fakeState.tipSpot = { lat: 30.5, lng: 114.3, address: '武汉市江汉路' };
    fakeState.picks = ['file:///cache/rn-picks/a.jpg'];
    const tree = await render(<TipComposePage kind="Photo" />);
    expect(fakeState.calls).toContainEqual(['getTipSpot']);
    expect(allText(tree.root)).toContain('武汉市江汉路');
    await press(tree, 'tip-submit');
    expect(allText(tree.root)).toContain('拍摄说明至少 2 个字(现在 0 个)');
    await type(tree, 'tip-body', '傍晚的江滩');
    await press(tree, 'tip-image-add');
    expect(fakeState.calls).toContainEqual([
      'uploadImage',
      'file:///cache/rn-picks/a.jpg',
      'SHOP_TIP_IMAGE',
    ]);
    await press(tree, 'tip-submit');
    const post = fakeState.calls.find(
      c => c[1] === 'POST' && c[2] === '/v1/tips',
    );
    expect(JSON.parse(post![3] as string)).toMatchObject({
      type: 'PHOTO_SPOT_HUNTER',
      cityCode: 'wuhan',
      address: '武汉市江汉路',
      body: '傍晚的江滩',
      imageMediaIds: ['m-1'],
    });
    expect(JSON.parse(post![4] as string)['Idempotency-Key']).toMatch(
      /^[0-9a-f-]{36}$/,
    );
    expect(fakeState.calls).toContainEqual([
      'toast',
      '已提交，审核结果会发到消息盒子',
    ]);
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('定位不到、上传失败的提示;提交被拒的说法', async () => {
    fakeState.responses.set('GET /v1/tips/options', ok(OPTIONS));
    fakeState.responses.set('UPLOAD SHOP_TIP_IMAGE', { status: 0, body: '' });
    fakeState.picks = ['file:///cache/rn-picks/b.jpg'];
    const tree = await render(<TipComposePage kind="Photo" />);
    expect(fakeState.calls).toContainEqual([
      'toast',
      '没有拿到位置，请在系统设置里允许定位后再试',
    ]);
    await press(tree, 'tip-image-add');
    expect(fakeState.calls).toContainEqual([
      'toast',
      '图片没传上去：网络不通，请检查网络后重试',
    ]);
    expect(tipForms.submitError('RATE_LIMITED', 'x')).toBe(
      '投得太快了，歇一会儿再投',
    );
  });
});

const DINING_OPTIONS = {
  types: [
    {
      type: 'DINING_RADAR',
      title: '推荐一家好店',
      nameRequired: false,
      body: { min: 1, max: 500 },
      images: { min: 1, max: 9 },
    },
  ],
  diningReasons: [
    { code: 'TASTY', name: '好吃' },
    { code: 'CHEAP', name: '实惠' },
  ],
  venueCategories: [],
  diningVideoSlots: [{ code: 'STOREFRONT', name: '门头' }],
  video: {
    maxBytes: 500 * 1024 * 1024,
    maxDurationMs: 600000,
    maxPerTip: 18,
    mimeTypes: ['video/mp4'],
  },
};
const PLACES = `GET /v1/tips/places?type=DINING_RADAR&cityCode=wuhan&keyword=${encodeURIComponent(
  '热干面',
)}&lat=30.5&lng=114.3&page=1`;
const PLACE = {
  mapPoiId: 'B001',
  name: '蔡林记热干面',
  address: '江汉路 1 号',
  location: { lat: 30.58, lng: 114.28 },
  category: '餐饮',
  distanceM: 320,
  selectionToken: 'tok-1',
};

describe('干饭雷达投稿 RN 版(对齐小程序)', () => {
  it('搜商户→选中→理由/视频/照片/描述→带 poiSelectionToken 和视频提交', async () => {
    fakeState.responses.set('GET /v1/tips/options', ok(DINING_OPTIONS));
    fakeState.responses.set(
      PLACES,
      ok({ items: [PLACE], page: 1, hasMore: false }),
    );
    fakeState.responses.set(
      'POST /v1/tips/videos',
      ok({
        videoId: 'v1',
        state: 'UPLOADING',
        partSizeBytes: 8388608,
        totalParts: 2,
        uploadedParts: [],
      }),
    );
    fakeState.responses.set(
      'POST /v1/tips/videos/v1/parts',
      ok({
        parts: [
          { partNumber: 1, url: 'https://oss.example/p1', method: 'PUT' },
          { partNumber: 2, url: 'https://oss.example/p2', method: 'PUT' },
        ],
      }),
    );
    fakeState.responses.set(
      'POST /v1/tips/videos/v1/complete',
      ok({ videoId: 'v1', state: 'READY', durationMs: 65000 }),
    );
    fakeState.responses.set(
      'POST /v1/tips',
      ok({ id: 'n1', status: 'SUBMITTED' }),
    );
    fakeState.tipSpot = { lat: 30.5, lng: 114.3, address: '武汉市江汉路' };
    fakeState.picks = ['file:///cache/rn-picks/a.jpg'];
    fakeState.videoPicks = [
      {
        handle: 'video:1',
        fileName: 'a.mp4',
        mimeType: 'video/mp4',
        sizeBytes: 10_000_000,
        durationMs: 65000,
        thumbnail: null,
      },
    ];
    const tree = await render(<TipComposePage kind="Dining" />);
    expect(allText(tree.root)).toContain('干饭雷达');
    expect(tree.root.findAll(n => n.props.testID === 'tip-name')).toHaveLength(
      0,
    );

    await press(tree, 'tip-submit');
    expect(allText(tree.root)).toContain('请开启定位，并选择3公里内的具体商户');

    await type(tree, 'dining-keyword', '热干面');
    await press(tree, 'dining-search');
    const get = fakeState.calls.find(
      c => c[1] === 'GET' && String(c[2]).startsWith('/v1/tips/places'),
    );
    expect(String(get![2])).toContain('keyword=');
    expect(String(get![2])).toContain('type=DINING_RADAR');
    await press(tree, 'dining-candidate-B001');
    expect(allText(tree.root)).toContain('蔡林记热干面');

    await press(tree, 'tip-reason-TASTY');
    await press(tree, 'dining-video-add-STOREFRONT');
    await act(async () => {});
    expect(
      fakeState.calls.filter(c => c[0] === 'uploadVideoPart'),
    ).toHaveLength(2);
    await press(tree, 'tip-image-add');
    await type(tree, 'tip-body', '面很劲道，芝麻酱香');
    await press(tree, 'tip-submit');

    const post = fakeState.calls.find(
      c => c[1] === 'POST' && c[2] === '/v1/tips',
    );
    expect(JSON.parse(post![3] as string)).toMatchObject({
      type: 'DINING_RADAR',
      poiSelectionToken: 'tok-1',
      body: '面很劲道，芝麻酱香',
      details: { reasonCodes: ['TASTY'] },
      imageMediaIds: ['m-1'],
      videos: [{ videoId: 'v1', slot: 'STOREFRONT' }],
    });
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('附近没搜到商户、选店失效的说法', async () => {
    fakeState.responses.set('GET /v1/tips/options', ok(DINING_OPTIONS));
    fakeState.responses.set(
      `GET /v1/tips/places?type=DINING_RADAR&cityCode=wuhan&keyword=${encodeURIComponent(
        '不存在的店',
      )}&lat=30.5&lng=114.3&page=1`,
      ok({ items: [], page: 1, hasMore: false }),
    );
    fakeState.tipSpot = { lat: 30.5, lng: 114.3, address: '武汉市江汉路' };
    const tree = await render(<TipComposePage kind="Dining" />);
    await type(tree, 'dining-keyword', '不存在的店');
    await press(tree, 'dining-search');
    expect(allText(tree.root)).toContain('3公里内未找到相关商户');
  });
});

describe('投稿表单规则(同 TipForms)', () => {
  const rule: TipRule = {
    kind: 'Dining',
    title: '',
    nameRequired: true,
    bodyMin: 1,
    bodyMax: 10,
    imagesMin: 0,
    imagesMax: 3,
  };
  it('元分互转、检查顺序', () => {
    expect(tipForms.cents('38.5')).toBe(3850);
    expect(tipForms.cents('')).toBeNull();
    expect(tipForms.cents('abc')).toBe(-1);
    expect(tipForms.cents('-1')).toBe(-1);
    expect(tipForms.yuan(3850)).toBe('38.5');
    expect(tipForms.yuan(3800)).toBe('38');
    expect(tipForms.yuan(3805)).toBe('38.05');
    const f = emptyForm('wuhan');
    expect(tipForms.problem(rule, 3, f)).toBe('请填写店名');
    const g = {
      ...f,
      name: '店',
      spot: { lat: 1, lng: 1, address: null },
      body: '好',
    };
    expect(tipForms.problem(rule, 3, g)).toBe('至少选 1 个推荐理由');
    expect(
      tipForms.problem(rule, 3, { ...g, reasons: ['A'], price: 'x' }),
    ).toBe('人均请填数字');
    expect(tipForms.problem(rule, 3, { ...g, reasons: ['A'] })).toBeNull();
    expect(tipForms.chars('😀😀')).toBe(2);
  });
});

describe('颜色只从令牌取(我的、会员)', () => {
  it('深浅两套:页面里出现的十六进制颜色都在当前 scheme 的 semantic 里(会员卡取 scene.membershipCenter)', async () => {
    const { MePage } = require('../src/pages/me/MePage');
    const { CARD } = require('../src/pages/membership/parts');
    const designTokens =
      require('../vendor/xianhuang/design-rn/src/tokens').tokens;
    useMember();
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ displayName: '晃友小王', tags: ['a'] }),
    );
    for (const scheme of ['light', 'dark'] as const) {
      const palette = new Set<string>(
        Object.values(CARD).map(v => String(v).toUpperCase()),
      );
      const walk = (o: unknown) => {
        if (typeof o === 'string') palette.add(o.toUpperCase());
        else if (o && typeof o === 'object') Object.values(o).forEach(walk);
      };
      walk(getXhTheme(scheme).colors);
      // 个人页浅色照设计库;深色另有用户提供的独立定稿。
      if (scheme === 'light') walk(designTokens.color);
      for (const el of [<MePage />, <MembershipPage />, <BadgeWearPage />]) {
        const allowed = new Set(palette);
        if (el.type === MembershipPage) {
          // 会员中心深浅两套独立定稿(memberLook)
          Object.values(scheme === 'dark' ? MEMBER_DARK : MEMBER_LIGHT).forEach(
            v => allowed.add(String(v).toUpperCase()),
          );
        }
        if (scheme === 'dark' && el.type === MePage) {
          const { PROFILE_DARK } = require('../src/pages/me/design');
          Object.values(PROFILE_DARK).forEach(v =>
            allowed.add(String(v).toUpperCase()),
          );
        }
        let tree!: ReactTestRenderer.ReactTestRenderer;
        await act(async () => {
          tree = ReactTestRenderer.create(
            <XhThemeProvider scheme={scheme}>{el}</XhThemeProvider>,
          );
        });
        const stray = new Set<string>();
        // 个人页顶栏浮在封面照片上,两种模式都用设计库原样的浅色导航胶囊
        const onPhoto = new Set(
          tree.root
            .findAll(x => x.props.testID === 'profile-top-bar')
            .flatMap(x => x.findAll(() => true)),
        );
        for (const n of tree.root.findAll(
          x => x.props.style != null && !onPhoto.has(x),
        )) {
          const st = flatStyle(n);
          for (const k of ['color', 'backgroundColor', 'borderColor']) {
            const v = st[k];
            if (
              typeof v === 'string' &&
              v.startsWith('#') &&
              !allowed.has(v.toUpperCase())
            )
              stray.add(v);
          }
        }
        expect([scheme, ...stray]).toEqual([scheme]);
      }
    }
  });
});
