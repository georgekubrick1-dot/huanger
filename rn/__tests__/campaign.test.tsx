import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { XhThemeProvider } from '../src/theme';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { CampaignPage } from '../src/pages/campaign/CampaignPage';
import { EnrollSheet } from '../src/pages/campaign/EnrollSheet';
import { CampaignGuidePage } from '../src/pages/campaign/CampaignGuidePage';
import { CampaignRulesPage } from '../src/pages/campaign/CampaignRulesPage';
import {
  bottomButton,
  clipName,
  countdownText,
  enrollErrorText,
  formatRank,
  formatValue,
  myBar,
  needsAutoShare,
  normalizeName,
  phaseAt,
  schoolBar,
  schoolMark,
  updatedText,
} from '../src/pages/campaign/campaignModel';
import type {
  BoardMe,
  CampaignCurrent,
  SchoolMe,
} from '../src/pages/campaign/campaignModel';
import { BizError } from '../src/api';
import { allText, pressable } from './helpers';

beforeEach(resetFakeHost);

const CAMPAIGN = {
  id: 'aiphone2026',
  title: 'AI Phone Use 大赛',
  phase: 'enrolling' as const,
  serverNow: '2026-11-20T04:00:00.000Z',
  enrollStartAt: '2026-11-18T04:00:00.000Z',
  enrollEndAt: '2026-11-30T04:00:00.000Z',
  statStartAt: '2026-11-18T04:00:00.000Z',
  statEndAt: '2026-12-07T04:00:00.000Z',
  likeStartAt: '2026-12-01T04:00:00.000Z',
  likeEndAt: '2026-12-07T04:00:00.000Z',
  rulesUrl: null,
  privacyUrl: null,
  frozen: false,
};
const cur = (over: Partial<CampaignCurrent> = {}): CampaignCurrent => ({
  campaign: CAMPAIGN,
  enrollment: null,
  phoneMask: '138****0000',
  ...over,
});
const t = (iso: string) => Date.parse(iso);
const me = (over: Partial<BoardMe> = {}): BoardMe => ({
  status: 'active',
  rank: null,
  value: 0,
  item: null,
  gapToPrev: null,
  leadOverNext: null,
  ...over,
});

describe('活动页纯计算', () => {
  test('数值、名次、昵称的显示', () => {
    expect(formatValue(9876)).toBe('9,876');
    expect(formatValue(10000)).toBe('1W');
    expect(formatValue(12345)).toBe('1.2W');
    expect(formatRank(4)).toBe('04');
    expect(formatRank(51)).toBe('51');
    expect(formatRank(10000)).toBe('1W+');
    expect(clipName('一二三四五六七八九十十一')).toBe('一二三四五六七八九十…');
  });

  test('阶段与倒计时按北京时间节点切换', () => {
    expect(phaseAt(CAMPAIGN, t('2026-11-17T00:00:00Z'))).toBe('before');
    expect(countdownText(CAMPAIGN, t('2026-11-18T03:00:00Z'))).toBe(
      '0 天 1 时 0 分',
    );
    expect(countdownText(CAMPAIGN, t('2026-11-29T04:00:00Z'))).toBe(
      '1 天 0 时 0 分',
    );
    expect(phaseAt(CAMPAIGN, t('2026-11-30T05:00:00Z'))).toBe('waiting');
    expect(phaseAt(CAMPAIGN, t('2026-12-02T00:00:00Z'))).toBe('liking');
    expect(countdownText(CAMPAIGN, t('2026-12-08T00:00:00Z'))).toBe(
      '比赛已截止，结果核验中',
    );
    expect(
      countdownText({ ...CAMPAIGN, frozen: true }, t('2026-12-20T00:00:00Z')),
    ).toBe('比赛已结束，最终结果已公布');
  });

  test('榜单更新时间：比赛中「上次更新」，公示期「公示中」，冻结后「最终数据」', () => {
    const at = '2026-12-08T04:30:00Z';
    expect(updatedText({ final: false, updatedAt: at }, 'liking')).toBe(
      '上次更新 12-08 12:30',
    );
    expect(updatedText({ final: false, updatedAt: at }, 'ended')).toBe(
      '公示中 · 上次更新 12-08 12:30',
    );
    expect(updatedText({ final: true, updatedAt: at }, 'ended')).toBe(
      '最终数据 12-08 12:30',
    );
  });

  test('底部按钮四种状态', () => {
    expect(bottomButton(cur(), 'before')).toEqual({
      label: '11 月 18 日 12:00 开放报名',
      enabled: false,
      action: null,
    });
    expect(bottomButton(cur(), 'enrolling').label).toBe('立即报名');
    expect(
      bottomButton(
        cur({
          enrollment: { status: 'active', entryNo: 'PH00001', schoolName: 'x' },
        }),
        'enrolling',
      ),
    ).toEqual({ label: '保姆攻略', enabled: true, action: 'guide' });
    expect(bottomButton(cur(), 'waiting').label).toBe('报名已截止');
  });

  test('我的排名条', () => {
    const now = t('2026-12-02T00:00:00Z');
    expect(
      myBar('publish', me({ status: 'none' }), cur(), 'enrolling', now),
    ).toEqual({
      rank: '—',
      text: '报名后的成绩才计入榜单',
      action: 'enroll',
    });
    expect(
      myBar('publish', me({ status: 'none' }), cur(), 'liking', now).text,
    ).toBe('你未报名本次比赛');
    expect(myBar('usage', me(), cur(), 'liking', now)).toEqual({
      rank: '未上榜',
      text: '快去拿下第一次使用',
      action: 'work',
    });
    expect(
      myBar(
        'popular',
        me({ rank: 5, value: 30, gapToPrev: 2 }),
        cur(),
        'liking',
        now,
      ).text,
    ).toBe('距离上一名：2 赞');
    expect(
      myBar(
        'invite',
        me({ rank: 1, value: 9, leadOverNext: 3 }),
        cur(),
        'liking',
        now,
      ).text,
    ).toBe('领先第二名：3 人');
    expect(
      myBar('invite', me({ status: 'removed' }), cur(), 'liking', now).action,
    ).toBe(null);
    // 人气榜 12/1 12:00 前只说什么时候开始
    expect(
      myBar('popular', me(), cur(), 'enrolling', t('2026-11-20T00:00:00Z'))
        .text,
    ).toBe('12 月 1 日 12:00 开始统计');
    expect(
      myBar(
        'publish',
        me({ rank: 3, value: 7 }),
        cur(),
        'ended',
        t('2026-12-08T00:00:00Z'),
      ),
    ).toEqual({ rank: '03', text: '7 篇', action: null });
  });

  test('报名姓名规则同后端', () => {
    expect(normalizeName(' 张三 ')).toBe('张三');
    expect(normalizeName('阿依古丽.买买提')).toBe('阿依古丽·买买提');
    expect(normalizeName('Tom Lee')).toBe('Tom Lee');
    expect(normalizeName('张')).toBeNull();
    expect(normalizeName('张3')).toBeNull();
    expect(normalizeName('·张三')).toBeNull();
  });
});

describe('学校榜纯计算', () => {
  const sme = (over: Partial<SchoolMe> = {}): SchoolMe => ({
    status: 'active',
    schoolName: '武汉大学',
    schoolListed: true,
    rank: null,
    value: 0,
    members: 0,
    gapToPrev: null,
    leadOverNext: null,
    ...over,
  });
  const liking = t('2026-12-02T04:00:00Z');
  test('我的学校排名条各状态', () => {
    const c = cur();
    expect(schoolBar(sme({ status: 'none' }), c, 'enrolling', liking)).toEqual({
      rank: '—',
      text: '报名后为你的学校加分',
      action: 'enroll',
    });
    expect(schoolBar(sme({ status: 'none' }), c, 'waiting', liking).text).toBe(
      '你未报名本次比赛',
    );
    expect(
      schoolBar(sme({ status: 'removed' }), c, 'liking', liking).text,
    ).toBe('你已被移出榜单，如有疑问请联系客服');
    expect(
      schoolBar(sme({ schoolListed: false }), c, 'liking', liking).text,
    ).toBe('你的学校暂未收录，成绩只计入个人榜');
    expect(
      schoolBar(sme(), c, 'enrolling', t('2026-11-20T04:00:00Z')).text,
    ).toBe('武汉大学\n12 月 1 日 12:00 开始统计');
    expect(schoolBar(sme(), c, 'liking', liking)).toEqual({
      rank: '未上榜',
      text: '武汉大学\n快去为学校拿下第一个赞',
      action: 'work',
    });
    expect(
      schoolBar(
        sme({ rank: 3, value: 50, gapToPrev: 12 }),
        c,
        'liking',
        liking,
      ),
    ).toEqual({
      rank: '03',
      text: '武汉大学\n距离上一名：12 赞',
      action: 'work',
    });
    expect(
      schoolBar(
        sme({ rank: 1, value: 50, leadOverNext: 8 }),
        c,
        'liking',
        liking,
      ).text,
    ).toBe('武汉大学\n领先第二名：8 赞');
    expect(
      schoolBar(
        sme({ rank: 2, value: 12345 }),
        c,
        'ended',
        t('2026-12-08T04:00:00Z'),
      ),
    ).toEqual({ rank: '02', text: '武汉大学\n最终 1.2W 赞', action: null });
  });
  test('学校图标取名称第一个字', () => {
    expect(schoolMark('中国地质大学（武汉）')).toBe('中');
    expect(schoolMark('')).toBe('校');
  });
});

describe('XhCampaign 页面', () => {
  const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });
  const board = (b: string) => ({
    board: b,
    top: [
      {
        rank: 1,
        accountId: 'u1',
        nickname: '晃友一号',
        avatarUrl: null,
        schoolName: '武汉大学',
        value: 12345,
        item: { id: 'bk1', title: '一键订奶茶' },
      },
      {
        rank: 4,
        accountId: 'u4',
        nickname: '晃友四号',
        avatarUrl: null,
        schoolName: '华中科技大学',
        value: 3,
        item: { id: 'bk4', title: '打车回学校' },
      },
    ],
    me: {
      status: 'none',
      rank: null,
      value: 0,
      item: null,
      gapToPrev: null,
      leadOverNext: null,
    },
    updatedAt: '2026-11-20T04:00:00.000Z',
    final: false,
  });

  test('开赛前按报名先后上榜：显示报名时间和我的排位', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({
        current: cur({
          enrollment: { status: 'active', entryNo: 'PH00002', schoolName: 'x' },
        }),
      }),
    );
    const pre = (b: string) => ({
      board: b,
      preStart: true,
      top: [
        {
          rank: 1,
          accountId: 'a1',
          nickname: '晃友一号',
          avatarUrl: null,
          schoolName: '武汉大学',
          value: 0,
          enrolledAt: '2026-11-18T05:00:00.000Z',
        },
        {
          rank: 2,
          accountId: 'me1',
          nickname: '我自己',
          avatarUrl: null,
          schoolName: '华中科技大学',
          value: 0,
          enrolledAt: '2026-11-19T06:30:00.000Z',
        },
      ],
      me: { ...me({ rank: 2 }) },
      updatedAt: null,
      final: false,
    });
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(pre(b)),
      );
    }
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    const text = allText(tree.root);
    // 人气榜点赞没开也照样列出已报名的人
    expect(text).toContain('晃友一号');
    expect(text).toContain('11-18 13:00 报名');
    expect(text).toContain('按报名先后排位');
    expect(text).not.toContain('开始统计点赞');
    expect(
      myBar('popular', me({ rank: 2 }), cur(), 'enrolling', 0, true),
    ).toEqual({
      rank: '02',
      text: '按报名先后排位\n12 月 1 日 12:00 开始统计',
      action: 'work',
    });
  });

  test('四张榜都画出来，未报名时底部是立即报名，点了打开报名浮层', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({ current: cur() }),
    );
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(board(b)),
      );
    }
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    const text = allText(tree.root);
    expect(text).toContain('10 天 0 时 0 分');
    expect(text).not.toContain('距报名截止');
    expect(text).toContain('1.2W次');
    expect(text).not.toContain('1.2W赞');
    // 榜单不显示路书名
    expect(text).not.toContain('打车回学校');
    expect(text).not.toContain('一键订奶茶');
    expect(text).toContain('报名后的成绩才计入榜单');
    expect(text).toContain('立即报名');
    // 人气榜点赞还没开始:领奖台和列表不显示数据
    expect(text).toContain('12 月 1 日 12:00 开始统计点赞');
    // 进页面不弹报名浮层，只有点「立即报名」才弹
    expect(tree.root.findAllByProps({ testID: 'enroll-sheet' })).toHaveLength(
      0,
    );
    await act(async () =>
      pressable(tree.root, 'campaign-enroll-button').props.onPress(),
    );
    expect(allText(tree.root)).toContain(
      '仅限在校大学生参赛，领奖时需出示学生证',
    );
    // 电话与验证码由报名人自己填，明文，不带出账号绑定号码的掩码
    const phone = tree.root.findByProps({ testID: 'enroll-phone' });
    expect(phone.props.value).toBe('');
    expect(phone.props.keyboardType).toBe('phone-pad');
    expect(allText(tree.root)).not.toContain('138****0000');
    expect(allText(tree.root)).toContain('获取验证码');
    await act(async () => phone.props.onChangeText('137-0000 1111'));
    expect(tree.root.findByProps({ testID: 'enroll-phone' }).props.value).toBe(
      '13700001111',
    );
    const codeInput = tree.root.findByProps({ testID: 'enroll-phone-code' });
    expect(codeInput.props.value).toBe('');
    await act(async () => tree.unmount());
    jest.useRealTimers();
  });

  test('报过名后底部是保姆攻略，点了打开攻略页', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({
        current: cur({
          enrollment: { status: 'active', entryNo: 'PH00001', schoolName: 'x' },
        }),
      }),
    );
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(board(b)),
      );
    }
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    expect(allText(tree.root)).toContain('保姆攻略');
    expect(allText(tree.root)).not.toContain('已报名');
    await act(async () =>
      pressable(tree.root, 'campaign-enroll-button').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual([
      'openRnPage',
      'XhCampaignGuide',
      '{}',
    ]);
    await act(async () => tree.unmount());
    jest.useRealTimers();
  });

  test('点「详细规则」打开 App 内的参赛公告页', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({ current: cur() }),
    );
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(board(b)),
      );
    }
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    await act(async () =>
      pressable(tree.root, 'campaign-rules').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual([
      'openRnPage',
      'XhCampaignRules',
      '{}',
    ]);
    await act(async () => tree.unmount());
    jest.useRealTimers();
  });

  test('详细规则页照公告画出时间、四张榜、奖励和申诉领奖', async () => {
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignRulesPage />
        </XhThemeProvider>,
      );
    });
    const text = allText(tree.root);
    expect(text).toContain('首届AI PHONE USE大赛');
    expect(text).toContain('12月17日12:00');
    expect(text).toContain('公示拟获奖名单，受理申诉');
    expect(text).toContain('（四）新用户邀请榜');
    expect(text).toContain(
      '5,000元现金＋1个月畅享会员＋冠军证书＋闲晃app实习岗位优先录用资格',
    );
    expect(text).toContain('有效人数不足时奖位空缺，不凑数。');
    expect(text).toContain('有效期内的学生证');
    await act(async () => tree.unmount());
  });

  test('保姆攻略页画出各步骤和常见问题', async () => {
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignGuidePage />
        </XhThemeProvider>,
      );
    });
    const text = allText(tree.root);
    expect(text).toContain('AI PHONE USE 大赛保姆级攻略');
    expect(text).toContain('第一步：注册账号，填写邀请码');
    expect(text).toContain('第 5 步｜用配对码配对');
    expect(text).toContain('第三步：发布路书，两种方式任选');
    expect(text).toContain('怎么领奖？');
    await act(async () => tree.unmount());
  });

  test('4 名以后超过一屏就轮播：名单首尾相接，到点往上滚一行', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({ current: cur() }),
    );
    const many = (b: string) => ({
      ...board(b),
      top: Array.from({ length: 9 }, (_, i) => ({
        rank: i + 1,
        accountId: `a${i + 1}`,
        nickname: `晃友${i + 1}`,
        avatarUrl: null,
        schoolName: '武汉大学',
        value: 100 - i,
      })),
    });
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(many(b)),
      );
    }
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    const list = tree.root.findByProps({
      testID: 'campaign-board-publish-list',
    });
    const text = allText(list);
    // 04–09 共 6 行：一个循环 6 行，后面再接一屏 4 行，所以第 4 名出现两次
    expect(text.split('晃友4').length - 1).toBe(2);
    expect(text).not.toContain('暂无更多');
    // 定时器跑起来不报错
    await act(async () => {
      jest.advanceTimersByTime(2500 * 8);
    });
  });

  test('切到学校榜：只显示学校和参赛人数，不出现个人；我的学校排名条', async () => {
    jest.useFakeTimers({ now: t('2026-12-02T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({
        current: cur({
          campaign: {
            ...CAMPAIGN,
            phase: 'liking',
            serverNow: '2026-12-02T04:00:00.000Z',
          },
          enrollment: {
            status: 'active',
            entryNo: 'PH00001',
            schoolName: '华中科技大学',
          },
        }),
      }),
    );
    for (const b of ['popular', 'publish', 'usage', 'invite']) {
      fakeState.responses.set(
        `GET /v1/huanger/campaigns/aiphone2026/boards/${b}`,
        ok(board(b)),
      );
    }
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({
        accountId: 'me1',
        displayName: '我自己',
        avatarUrl: null,
        signature: null,
        tags: [],
        level: 0,
        relation: { following: false, followedBy: false },
      }),
    );
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/aiphone2026/boards/school',
      ok({
        board: 'school',
        top: [
          {
            rank: 1,
            schoolId: '4142010486',
            schoolName: '武汉大学',
            members: 12,
            value: 40000,
          },
          {
            rank: 2,
            schoolId: '4142010487',
            schoolName: '华中科技大学',
            members: 9,
            value: 30000,
          },
          {
            rank: 4,
            schoolId: '4142010497',
            schoolName: '武汉理工大学',
            members: 3,
            value: 120,
          },
        ],
        me: {
          status: 'active',
          schoolName: '华中科技大学',
          schoolListed: true,
          rank: 2,
          value: 30000,
          members: 9,
          gapToPrev: 10000,
          leadOverNext: null,
        },
        updatedAt: '2026-12-02T04:00:00.000Z',
        final: false,
      }),
    );
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <CampaignPage />
        </XhThemeProvider>,
      );
    });
    await act(async () => {});
    expect(
      tree.root.findAllByProps({ testID: 'campaign-board-school' }),
    ).toHaveLength(0);
    await act(async () =>
      pressable(tree.root, 'campaign-tab-school').props.onPress(),
    );
    await act(async () => {});
    const text = allText(tree.root);
    expect(
      tree.root.findAllByProps({ testID: 'campaign-board-popular' }),
    ).toHaveLength(0);
    expect(text).toContain('武汉大学');
    expect(text).toContain('12 人参赛');
    expect(text).toContain('4W赞');
    expect(text).toContain('武汉理工大学');
    expect(text).toContain('虚位以待');
    expect(text).toContain('距离上一名：1W 赞');
    // 个人榜我的排名条:自己的头像和昵称
    await act(async () =>
      pressable(tree.root, 'campaign-tab-person').props.onPress(),
    );
    await act(async () => {});
    expect(
      tree.root.findAllByProps({ testID: 'campaign-board-publish-me-name' })[0]
        ?.props.children,
    ).toBe('我自己');
    expect(
      tree.root.findAllByProps({ testID: 'campaign-board-publish-me-avatar' })
        .length,
    ).toBeGreaterThan(0);
    await act(async () =>
      pressable(tree.root, 'campaign-tab-school').props.onPress(),
    );
    await act(async () => {});
    expect(text).not.toContain('晃友一号');
    await act(async () =>
      pressable(tree.root, 'campaign-tab-person').props.onPress(),
    );
    await act(async () => {});
    expect(allText(tree.root)).toContain('晃友一号');
    await act(async () => tree.unmount());
    jest.useRealTimers();
  });
});

describe('路书自动分享(0.6.19)', () => {
  const ok = (body: unknown) => ({ status: 200, body: JSON.stringify(body) });
  const enrolled = {
    status: 'active' as const,
    entryNo: 'PH00001',
    schoolName: '武汉大学',
  };

  test('报名错误码给中文提示；已报名且关着才提示开启', () => {
    expect(enrollErrorText(new BizError(400, 'auto_share_required', 'x'))).toBe(
      '报名需要先打开「路书自动分享」',
    );
    expect(enrollErrorText(new BizError(403, 'enroll_banned', 'x'))).toBe(
      '你关闭过路书自动分享，本届大赛报名和积分已作废，本届不能再报名',
    );
    expect(enrollErrorText(new BizError(400, 'bad_phone', 'x'))).toBe(
      '请填写正确的 11 位手机号',
    );
    expect(
      enrollErrorText(
        new BizError(400, 'bad_phone_code', '验证码不正确或已过期'),
      ),
    ).toBe('验证码不正确或已过期');
    expect(enrollErrorText(new BizError(409, 'phone_taken', 'x'))).toBe(
      '这个手机号已经报过名了',
    );
    expect(enrollErrorText(new BizError(429, 'send_code_failed', 'x'))).toBe(
      '验证码发送太频繁，请稍后再试',
    );
    expect(enrollErrorText(new BizError(400, 'other', '别的原因'))).toBe(
      '别的原因',
    );
    expect(
      needsAutoShare(cur({ enrollment: enrolled, autoShare: false })),
    ).toBe(true);
    expect(needsAutoShare(cur({ enrollment: enrolled, autoShare: true }))).toBe(
      false,
    );
    // 活动不要求、老后端不给 autoShare、没报名、报名已作废都不提示
    expect(
      needsAutoShare(
        cur({
          campaign: { ...CAMPAIGN, requireAutoShare: false },
          enrollment: enrolled,
          autoShare: false,
        }),
      ),
    ).toBe(false);
    expect(needsAutoShare(cur({ enrollment: enrolled }))).toBe(false);
    expect(needsAutoShare(cur({ autoShare: false }))).toBe(false);
    expect(
      needsAutoShare(
        cur({
          enrollment: { ...enrolled, status: 'voided' },
          autoShare: false,
        }),
      ),
    ).toBe(false);
  });

  /** 填好姓名、手机号、短信验证码、学校、勾同意,返回报名浮层和提交辅助函数。 */
  const fillForm = async (c: CampaignCurrent) => {
    fakeState.calls.length = 0;
    fakeState.responses.set(
      `GET /v1/huanger/schools?q=${encodeURIComponent('武汉')}&limit=20`,
      ok({ items: [{ id: 's1', name: '武汉大学' }] }),
    );
    fakeState.responses.set(
      'POST /v1/huanger/campaigns/aiphone2026/send-phone-code',
      ok({ ok: true, resendAfterSec: 60, expiresInSec: 300 }),
    );
    fakeState.responses.set(
      'POST /v1/huanger/campaigns/aiphone2026/enroll',
      ok(cur({ enrollment: enrolled, autoShare: true })),
    );
    const onEnrolled = jest.fn();
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <EnrollSheet
            open
            cur={c}
            onClose={() => {}}
            onEnrolled={onEnrolled}
          />
        </XhThemeProvider>,
      );
    });
    const input = (id: string) =>
      tree.root.find(
        n =>
          n.props.testID === id && typeof n.props.onChangeText === 'function',
      );
    await act(async () => input('enroll-name').props.onChangeText('张三'));
    await act(async () =>
      input('enroll-phone').props.onChangeText('13700001111'),
    );
    await act(async () =>
      input('enroll-phone-code').props.onChangeText('246810'),
    );
    await act(async () => input('enroll-school').props.onChangeText('武汉'));
    await act(async () => {
      await new Promise<void>(r => setTimeout(r, 350));
    });
    await act(async () =>
      pressable(tree.root, 'enroll-school-s1').props.onPress(),
    );
    await act(async () => pressable(tree.root, 'enroll-agree').props.onPress());
    const isDisabled = () =>
      Boolean(
        pressable(tree.root, 'enroll-submit').props.accessibilityState
          ?.disabled,
      );
    const send = async () => {
      await act(async () =>
        pressable(tree.root, 'enroll-submit').props.onPress(),
      );
      await act(async () =>
        pressable(tree.root, 'enroll-confirm-confirm').props.onPress(),
      );
      await act(async () => {});
      const call = fakeState.calls.find(
        x =>
          x[0] === 'request' &&
          x[2] === '/v1/huanger/campaigns/aiphone2026/enroll',
      );
      return JSON.parse(String(call?.[3]));
    };
    return { tree, isDisabled, send, onEnrolled };
  };

  test('报名表：活动要求(或没给字段)时自动分享关着不能提交，提交带 phone、phoneCode、autoShare:true', async () => {
    for (const c of [
      cur(),
      cur({ campaign: { ...CAMPAIGN, requireAutoShare: true } }),
    ]) {
      const { tree, isDisabled, send, onEnrolled } = await fillForm(c);
      expect(isDisabled()).toBe(true);
      expect(allText(tree.root)).toContain('路书自动分享');
      expect(allText(tree.root)).toContain('本届报名和积分作废');
      await act(async () =>
        pressable(tree.root, 'enroll-auto-share').props.onPress(),
      );
      expect(isDisabled()).toBe(false);
      expect(await send()).toMatchObject({
        name: '张三',
        phone: '13700001111',
        phoneCode: '246810',
        schoolId: 's1',
        autoShare: true,
        agreed: true,
      });
      expect(onEnrolled).toHaveBeenCalled();
      await act(async () => tree.unmount());
    }
  });

  test('报名表：活动不要求时不显示开关、直接能提交，带 phone 与 phoneCode 且不带 autoShare', async () => {
    const { tree, isDisabled, send } = await fillForm(
      cur({ campaign: { ...CAMPAIGN, requireAutoShare: false } }),
    );
    expect(allText(tree.root)).not.toContain('路书自动分享');
    expect(
      tree.root.findAll(n => n.props.testID === 'enroll-auto-share'),
    ).toHaveLength(0);
    expect(isDisabled()).toBe(false);
    const body = await send();
    expect(body).toMatchObject({
      name: '张三',
      phone: '13700001111',
      phoneCode: '246810',
      schoolId: 's1',
      agreed: true,
    });
    expect(body.autoShare).toBeUndefined();
    await act(async () => tree.unmount());
  });

  test('报名表：获取短信验证码 60s 倒计时、未填验证码拦截提交、赛事公告打开规则页', async () => {
    jest.useFakeTimers();
    fakeState.calls.length = 0;
    fakeState.responses.set(
      `GET /v1/huanger/schools?q=${encodeURIComponent('武汉')}&limit=20`,
      ok({ items: [{ id: 's1', name: '武汉大学' }] }),
    );
    fakeState.responses.set(
      'POST /v1/huanger/campaigns/aiphone2026/send-phone-code',
      ok({ ok: true, resendAfterSec: 60, expiresInSec: 300 }),
    );
    const onClose = jest.fn();
    let tree!: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      tree = ReactTestRenderer.create(
        <XhThemeProvider>
          <EnrollSheet
            open
            cur={cur({ campaign: { ...CAMPAIGN, requireAutoShare: false } })}
            onClose={onClose}
            onEnrolled={() => {}}
          />
        </XhThemeProvider>,
      );
    });
    const input = (id: string) =>
      tree.root.find(
        n =>
          n.props.testID === id && typeof n.props.onChangeText === 'function',
      );
    // 没填合法手机号点获取验证码不发请求
    await act(async () =>
      pressable(tree.root, 'enroll-send-code').props.onPress(),
    );
    expect(
      fakeState.calls.some(
        c =>
          c[0] === 'request' &&
          c[2] === '/v1/huanger/campaigns/aiphone2026/send-phone-code',
      ),
    ).toBe(false);

    // 填好手机号点获取验证码 -> 发请求并开始 60s 倒计时
    await act(async () => input('enroll-name').props.onChangeText('李四'));
    await act(async () =>
      input('enroll-phone').props.onChangeText('13800138000'),
    );
    await act(async () =>
      pressable(tree.root, 'enroll-send-code').props.onPress(),
    );
    const smsCall = fakeState.calls.find(
      c =>
        c[0] === 'request' &&
        c[2] === '/v1/huanger/campaigns/aiphone2026/send-phone-code',
    );
    expect(smsCall).toBeDefined();
    expect(JSON.parse(String(smsCall?.[3]))).toEqual({ phone: '13800138000' });
    expect(allText(tree.root)).toContain('60s');
    expect(pressable(tree.root, 'enroll-send-code').props.disabled).toBe(true);

    // 倒计时走完恢复「获取验证码」
    await act(async () => {
      jest.advanceTimersByTime(60_000);
    });
    expect(allText(tree.root)).toContain('获取验证码');
    expect(pressable(tree.root, 'enroll-send-code').props.disabled).toBe(false);

    // 选学校并勾同意，但未填验证码时点立即报名不会弹出确认弹窗
    await act(async () => input('enroll-school').props.onChangeText('武汉'));
    await act(async () => {
      jest.advanceTimersByTime(350);
    });
    await act(async () =>
      pressable(tree.root, 'enroll-school-s1').props.onPress(),
    );
    await act(async () => pressable(tree.root, 'enroll-agree').props.onPress());
    await act(async () =>
      pressable(tree.root, 'enroll-submit').props.onPress(),
    );
    expect(
      tree.root.findAll(n => n.props.testID === 'enroll-confirm-confirm'),
    ).toHaveLength(0);

    // 点勾选行「赛事公告」收起浮层并打开 App 内详细规则页
    await act(async () =>
      tree.root.findByProps({ testID: 'enroll-rules-link' }).props.onPress(),
    );
    expect(onClose).toHaveBeenCalled();
    expect(fakeState.calls).toContainEqual([
      'openRnPage',
      'XhCampaignRules',
      '{}',
    ]);

    await act(async () => tree.unmount());
    jest.useRealTimers();
  });

  test('已报名但自动分享关着：大赛页提示一次开启，点开启写服务端', async () => {
    jest.useFakeTimers({ now: t('2026-11-20T04:00:00Z') });
    fakeState.responses.set(
      'GET /v1/huanger/campaigns/current',
      ok({ current: cur({ enrollment: enrolled, autoShare: false }) }),
    );
    fakeState.responses.set('PUT /v1/huanger/routebook/settings', {
      status: 200,
      body: JSON.stringify({ autoShare: true, updatedAt: 1 }),
    });
    const render = async () => {
      let tree!: ReactTestRenderer.ReactTestRenderer;
      await act(async () => {
        tree = ReactTestRenderer.create(
          <XhThemeProvider>
            <CampaignPage />
          </XhThemeProvider>,
        );
      });
      await act(async () => {});
      await act(async () => {});
      return tree;
    };
    const first = await render();
    expect(allText(first.root)).toContain('开启路书自动分享');
    await act(async () =>
      pressable(first.root, 'campaign-auto-share-confirm').props.onPress(),
    );
    await act(async () => {});
    expect(
      fakeState.calls.some(
        c =>
          c[0] === 'request' &&
          c[1] === 'PUT' &&
          c[2] === '/v1/huanger/routebook/settings',
      ),
    ).toBe(true);
    await act(async () => first.unmount());
    // 再进来不再提示
    const second = await render();
    expect(allText(second.root)).not.toContain('开启路书自动分享');
    await act(async () => second.unmount());
    jest.useRealTimers();
  });
});
