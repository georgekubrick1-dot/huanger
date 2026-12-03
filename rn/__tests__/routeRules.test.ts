import {
  canCancel,
  canDelete,
  canReport,
  canSeeMembers,
  coverOf,
  durationFromNodes,
  isOwnDraft,
  mapSize,
  notice,
  overviewTags,
  primaryAction,
  requirementItems,
  stopTags,
  can,
  canMessageOwner,
  showMeetingNote,
  isSplit,
  splitLines,
  stopPayNote,
  stopPage,
  stopTarget,
  applyLabel,
  mapFacts,
} from '../src/pages/route/rules';
import { centsOf } from '../src/pages/routeManage/RouteManagePages';
import { routeOf as fromWire } from '../src/api/bizApi';
import * as copy from '../src/biz/copy';
import {
  PublishRules,
  needsGeocode,
} from '../src/pages/routeManage/publishRules';
import type { PublishInput } from '../src/pages/routeManage/publishRules';
import {
  cleanShopProfile,
  mdBlocks,
  mdInline,
} from '../src/pages/details/shopProfile';
import type {
  RouteInfo,
  RouteItem,
  RouteNodeItem,
  RouteViewer,
} from '../src/api';

/* 对照 app/src/test/.../RouteManageTest.kt、RouteRound2Test.kt、ShopProfileTest.kt:同样的输入,同样的结果。 */

const node = (
  title: string,
  o: Partial<RouteNodeItem> = {},
): RouteNodeItem => ({
  title,
  type: null,
  startAt: null,
  durationMin: null,
  note: null,
  transportMode: null,
  transportMin: null,
  coverUrl: null,
  lat: null,
  lng: null,
  sortOrder: 0,
  placeId: 'p1',
  address: null,
  hoursSource: null,
  prepaid: false,
  deal: null,
  ...o,
});

const routeOf = (o: Partial<RouteItem> = {}): RouteItem => ({
  id: 'r1',
  title: '周末闲晃',
  cityName: '武汉',
  date: '2026-11-08',
  description: null,
  status: 'PUBLISHED',
  recruitmentStatus: null,
  meetingName: null,
  maxParticipants: null,
  memberCount: 0,
  applyDeadlineAt: null,
  requiresApproval: false,
  coverUrl: null,
  nodes: [],
  ownerId: null,
  departureAt: null,
  estimatedEndAt: null,
  requirements: null,
  publishedAt: null,
  meetingNote: null,
  costMode: 'SELF_PAY',
  pricePerPersonCents: null,
  splitStatus: null,
  formedAt: null,
  displayPrice: null,
  hostName: null,
  hostAvatarUrl: null,
  hostLevel: null,
  tags: [],
  distanceKm: null,
  memberAvatarUrls: [],
  ...o,
});

const viewer = (
  actions: string[],
  o: Partial<RouteViewer> = {},
): RouteViewer => ({
  actions,
  applicationId: null,
  applicationStatus: null,
  role: null,
  leaveWarning: null,
  ...o,
});

const info = (route: RouteItem, v: RouteViewer | null): RouteInfo => ({
  route,
  viewer: v,
  summary: null,
  planning: null,
});

describe('路线详情的按钮(对照 RouteDetailState)', () => {
  const pub = routeOf({ ownerId: 'owner' });

  it('发起人、成员、路人、没登录', () => {
    const owner = info(
      pub,
      viewer(['manage_applications', 'cancel'], { role: 'OWNER' }),
    );
    expect(primaryAction(owner, 'owner')).toBe('Manage');
    expect([
      canSeeMembers(owner),
      canCancel(owner),
      canReport(owner, 'owner'),
    ]).toEqual([true, true, false]);
    const member = info(pub, viewer(['leave'], { role: 'MEMBER' }));
    expect(primaryAction(member, 'me')).toBe('Leave');
    expect([
      canSeeMembers(member),
      canCancel(member),
      canReport(member, 'me'),
    ]).toEqual([true, false, true]);
    const stranger = info(pub, viewer(['apply']));
    expect(primaryAction(stranger, 'me')).toBe('Apply');
    expect([canSeeMembers(stranger), canReport(stranger, 'me')]).toEqual([
      false,
      true,
    ]);
    // 没登录:不举报,主按钮是「登录后报名」(页面不画)
    const anon = info(routeOf({ ownerId: 'x' }), null);
    expect(canReport(anon, null)).toBe(false);
    expect(primaryAction(anon, null)).toBe('SignIn');
  });

  it('撤回要有报名单号;都没有时没有主按钮', () => {
    expect(primaryAction(info(pub, viewer(['withdraw'])), 'me')).toBeNull();
    expect(
      primaryAction(
        info(pub, viewer(['withdraw'], { applicationId: 'a1' })),
        'me',
      ),
    ).toBe('Withdraw');
    expect(primaryAction(info(pub, viewer([])), 'me')).toBeNull();
  });

  it('本人草稿:发布、能删;别人的草稿不算', () => {
    const draft = routeOf({ status: 'DRAFT', ownerId: 'me' });
    const mine = info(draft, viewer(['delete']));
    expect(isOwnDraft(mine, 'me')).toBe(true);
    expect(primaryAction(mine, 'me')).toBe('Publish');
    expect(canDelete(mine, 'me')).toBe(true);
    expect(canDelete(info(draft, viewer([])), 'me')).toBe(false);
    // 后端给了 publish 或 OWNER 也算本人
    expect(
      isOwnDraft(info(routeOf({ status: 'SAVED' }), viewer(['publish'])), null),
    ).toBe(true);
    expect(
      isOwnDraft(
        info(routeOf({ status: 'SAVED' }), viewer([], { role: 'OWNER' })),
        null,
      ),
    ).toBe(true);
    expect(isOwnDraft(info(draft, viewer([])), 'other')).toBe(false);
    expect(isOwnDraft(info(draft, null), 'me')).toBe(false);
    // 草稿不能举报
    expect(canReport(info(draft, viewer([])), 'other')).toBe(false);
  });

  it('提示条', () => {
    expect(notice(info(pub, viewer([])), true)).toBe(
      '这是还没发布的草稿，只有你自己看得到',
    );
    expect(
      notice(info(pub, viewer([], { applicationStatus: 'PENDING' })), false),
    ).toBe('你已申请参加，等待发起人同意');
    expect(notice(info(pub, viewer(['apply'])), false)).toBeNull();
    expect(notice(info(pub, null), false)).toBeNull();
  });
});

describe('路线详情的展示规则', () => {
  it('封面:路线封面,没有用第一个有图的节点', () => {
    expect(coverOf(routeOf({ coverUrl: 'c' }))).toBe('c');
    expect(
      coverOf(
        routeOf({
          nodes: [node('a', { coverUrl: ' ' }), node('b', { coverUrl: 'n2' })],
        }),
      ),
    ).toBe('n2');
    expect(coverOf(routeOf())).toBeNull();
  });

  it('概览标签:城市、日期(没有写未定日期)、状态,去重最多 3 个', () => {
    expect(overviewTags(routeOf({ recruitmentStatus: 'OPEN' }))).toEqual([
      '武汉',
      '2026-11-08',
      '招募中',
    ]);
    expect(
      overviewTags(routeOf({ cityName: null, date: null, status: 'DRAFT' })),
    ).toEqual(['未定日期', '草稿']);
  });

  it('概览标签:有路线标签时用路线标签(最多 3 个)', () => {
    expect(
      overviewTags(routeOf({ tags: ['拍照', '美食', '景点', '住宿'] })),
    ).toEqual(['拍照', '美食', '景点']);
  });

  it('报名按钮:有价格写「¥88 报名」,区间、免费和没价格', () => {
    expect(
      applyLabel(routeOf({ displayPrice: { min: 8800, max: 8800 } })),
    ).toBe('¥88 报名');
    expect(
      applyLabel(routeOf({ displayPrice: { min: 1050, max: 2000 } })),
    ).toBe('¥10.50–20 报名');
    expect(applyLabel(routeOf({ displayPrice: { min: 0, max: 0 } }))).toBe(
      '报名参加',
    );
    expect(applyLabel(routeOf())).toBe('报名参加');
  });

  it('地图卡一行:共几站、全程(后端距离优先)、最长一段;没坐标不写', () => {
    const nodes = [
      node('a', { lat: 30, lng: 114 }),
      node('b', { lat: 30.01, lng: 114 }),
      node('c', { lat: 30.04, lng: 114 }),
    ];
    expect(mapFacts(routeOf({ nodes }))).toEqual([
      '共3站',
      '全程约4.4km',
      '最长一段约3.3km',
    ]);
    expect(mapFacts(routeOf({ nodes, distanceKm: 5 }))[1]).toBe('全程约5km');
    expect(mapFacts(routeOf({ nodes: [node('a')] }))).toEqual(['共1站']);
  });

  it('时长按节点粗算:首站开始到末站开始 + 末站停留', () => {
    const r = routeOf({
      nodes: [
        node('a', { startAt: '2026-11-08T01:00:00Z' }),
        node('b', { startAt: '2026-11-08T03:00:00Z', durationMin: 30 }),
      ],
    });
    expect(durationFromNodes(r)).toBe(150);
    expect(durationFromNodes(routeOf({ nodes: [node('a')] }))).toBeNull();
    expect(
      durationFromNodes(
        routeOf({ nodes: [node('a', { startAt: '2026-11-08T01:00:00Z' })] }),
      ),
    ).toBeNull();
  });

  it('地图请求尺寸:夹在 200–1024,超出按比例缩到长边 1024', () => {
    expect(mapSize(0, 10)).toEqual([690, 360]);
    expect(mapSize(1080, 563)).toEqual([1024, 534]);
    expect(mapSize(300, 100)).toEqual([300, 200]);
    expect(mapSize(2048, 2560)).toEqual([819, 1024]);
  });

  it('节点类型标签', () => {
    expect(stopTags('shop')).toEqual(['门店', '美食']);
    expect(stopTags('SCENIC')).toEqual(['景点', '游览']);
    expect(stopTags('HOTEL')).toEqual(['酒店', '住宿']);
    expect(stopTags('transfer')).toEqual(['交通', '换乘']);
    expect(stopTags(null)).toEqual(['路线', '推荐']);
  });

  it('参与要求:人数、审核方式、截止、名额;草稿不放', () => {
    const r = routeOf({
      maxParticipants: 6,
      memberCount: 2,
      requiresApproval: true,
      applyDeadlineAt: '2026-11-08T00:30:00Z',
    });
    expect(requirementItems(r, false)).toEqual([
      '6人同行',
      '需发起人审核',
      '11月8日 08:30 截止',
      '已报 2/6',
    ]);
    expect(requirementItems(r, true)).toEqual([]);
    expect(requirementItems(routeOf({ status: 'CANCELLED' }), false)).toEqual(
      [],
    );
    expect(
      requirementItems(routeOf({ requiresApproval: false }), false),
    ).toEqual(['报名即加入', '已报 0 人']);
  });
});

describe('路线卡字段(后端 route 上的一组)', () => {
  it('发起人昵称、头像、等级都取 route.host;价格取 displayPrice', () => {
    const r = fromWire({
      id: 'r1',
      host: {
        accountId: 'u1',
        displayName: '小李',
        avatarUrl: 'https://a/h.png',
        level: 3,
      },
      routeTags: ['人文', ' ', '美食'],
      memberAvatarUrls: ['https://a/1.png', ''],
      displayPrice: { minAmountCents: 5000, maxAmountCents: 5000 },
    });
    expect([r.hostName, r.hostAvatarUrl, r.hostLevel]).toEqual([
      '小李',
      'https://a/h.png',
      3,
    ]);
    expect(r.tags).toEqual(['人文', '美食']);
    expect(r.memberAvatarUrls).toEqual(['https://a/1.png']);
    expect(r.displayPrice).toEqual({ min: 5000, max: 5000 });
    expect(fromWire({ id: 'r2', host: null }).hostLevel).toBeNull();
  });
});

describe('发布(对照 PublishRules)', () => {
  // 2026-11-07 10:00 北京时间
  const now = Date.parse('2026-11-07T02:00:00Z');
  const stops = [
    node('没坐标的站'),
    node('江汉路', { lat: 30.58, lng: 114.29 }),
  ];
  const route = routeOf({ nodes: stops });
  const d = PublishRules.defaults(route, now);
  const err = (i: PublishInput) => {
    const r = PublishRules.build(route, i, null, now);
    return 'error' in r ? r.error : null;
  };

  it('默认值:第一个有坐标的站,路线日期 09:00,截止早 2 小时', () => {
    expect(d.maxParticipants).toBe('4');
    expect(d.stopIndex).toBe(1);
    expect(d.meetingAt).toBe('2026-11-08 09:00');
    expect(d.deadline).toBe('2026-11-08 07:00');
    expect(d.requiresApproval).toBe(true);
  });

  it('默认集合时间:第一站的时间(北京时间),都没有是明天 09:00', () => {
    const first = routeOf({
      date: null,
      maxParticipants: 8,
      requirements: '带水',
      nodes: [node('a', { startAt: '2026-11-09T01:30:00Z' })],
    });
    const f = PublishRules.defaults(first, now);
    expect([
      f.meetingAt,
      f.deadline,
      f.maxParticipants,
      f.requirements,
      f.stopIndex,
    ]).toEqual(['2026-11-09 09:30', '2026-11-09 07:30', '6', '带水', null]);
    expect(PublishRules.defaults(routeOf({ date: null }), now).meetingAt).toBe(
      '2026-11-08 09:00',
    );
  });

  it('默认人数:已发布的上限优先,没有用规划时的人数,再没有是 4', () => {
    const planned = (p: Partial<RouteItem>) =>
      PublishRules.defaults(routeOf(p), now).maxParticipants;
    expect(planned({ plannedPartySize: 2 })).toBe('2');
    expect(planned({ maxParticipants: 6, plannedPartySize: 2 })).toBe('6');
    expect(planned({ plannedPartySize: null })).toBe('4');
  });

  it('从站点发:名字和坐标取站点,时间带秒和 +08:00', () => {
    const r = PublishRules.build(route, d, null, now);
    expect('form' in r && r.form).toEqual({
      maxParticipants: 4,
      meetingName: '江汉路',
      meetingLat: 30.58,
      meetingLng: 114.29,
      meetingAt: '2026-11-08T09:00:00+08:00',
      applyDeadlineAt: '2026-11-08T07:00:00+08:00',
      requirements: null,
      requiresApproval: true,
      meetingNote: null,
      costMode: 'SELF_PAY',
    });
    expect(needsGeocode(route, d)).toBe(false);
  });

  it('手填地点要查到坐标', () => {
    const i = { ...d, stopIndex: null, meetingName: ' 汉口站 ' };
    expect(needsGeocode(route, i)).toBe(true);
    expect(err(i)).toBe('没找到「汉口站」的位置，换个更具体的名字试试');
    const ok = PublishRules.build(route, i, { lat: 30.6, lng: 114.2 }, now);
    expect('form' in ok && [ok.form.meetingName, ok.form.meetingLng]).toEqual([
      '汉口站',
      114.2,
    ]);
  });

  it('不合规的输入给同样的话', () => {
    expect(err({ ...d, maxParticipants: 'x' })).toBe('人数要填数字');
    expect(err({ ...d, maxParticipants: '1' })).toBe(
      '人数要在 2–6 人之间（含你自己）',
    );
    expect(err({ ...d, maxParticipants: '7' })).toBe(
      '人数要在 2–6 人之间（含你自己）',
    );
    expect(err({ ...d, meetingAt: '明天' })).toBe(
      '集合时间格式是 2026-11-08 09:00',
    );
    expect(err({ ...d, deadline: '明天' })).toBe(
      '报名截止时间格式是 2026-11-08 07:00',
    );
    expect(
      err({
        ...d,
        meetingAt: '2026-11-07 09:00',
        deadline: '2026-11-07 08:00',
      }),
    ).toBe('集合时间要晚于现在');
    expect(err({ ...d, deadline: '2026-11-08 10:00' })).toBe(
      '报名截止不能晚于集合时间',
    );
    expect(err({ ...d, deadline: '2026-11-07 09:00' })).toBe(
      '报名截止要晚于现在',
    );
    expect(err({ ...d, requirements: '字'.repeat(201) })).toBe(
      '报名要求最多 200 个字',
    );
    expect(err({ ...d, stopIndex: null, meetingName: ' ' })).toBe(
      '请选一个站点或填写集合地点',
    );
    // 选了没坐标的站、也没手填
    expect(err({ ...d, stopIndex: 0 })).toBe('请选一个站点或填写集合地点');
  });

  it('时间格式:只认「yyyy-MM-dd HH:mm」,日子超出当月按月底', () => {
    expect(PublishRules.parse('2026-11-08 9:00')).toBeNull();
    expect(PublishRules.parse('2026-13-01 09:00')).toBeNull();
    expect(PublishRules.format(PublishRules.parse('2026-02-30 09:00')!)).toBe(
      '2026-02-28 09:00',
    );
    expect(
      PublishRules.instantOf(PublishRules.parse('2026-11-08 09:00')!),
    ).toBe(Date.parse('2026-11-08T01:00:00Z'));
  });
});

describe('需求 27–29:私信、集合说明、自定义地点、代买拼单', () => {
  const split = routeOf({
    costMode: 'ORGANIZER_PAYS',
    pricePerPersonCents: 4550,
    splitStatus: 'COLLECTING',
    maxParticipants: 6,
    memberCount: 4,
    ownerId: 'o',
  });

  it('按钮跟着 viewer.actions', () => {
    const r = routeOf({ ownerId: 'o' });
    expect(can(info(r, viewer(['message_owner'])), 'message_owner')).toBe(true);
    expect(can(info(r, null), 'message_owner')).toBe(false);
    expect(canMessageOwner(info(r, viewer(['message_owner'])))).toBe(true);
    expect(canMessageOwner(info(r, viewer(['apply'])))).toBe(false);
    // 没有发起人 id 不给
    expect(
      canMessageOwner(
        info(routeOf({ ownerId: null }), viewer(['message_owner'])),
      ),
    ).toBe(false);
  });

  it('集合说明:有内容或能改才显示', () => {
    expect(showMeetingNote(info(routeOf(), viewer([])))).toBe(false);
    expect(
      showMeetingNote(info(routeOf({ meetingNote: '  ' }), viewer([]))),
    ).toBe(false);
    expect(
      showMeetingNote(info(routeOf({ meetingNote: 'C 口' }), viewer([]))),
    ).toBe(true);
    expect(
      showMeetingNote(info(routeOf(), viewer(['edit_meeting_note']))),
    ).toBe(true);
  });

  it('自定义地点不能点进店铺;库内按类型进对应页', () => {
    expect(stopTarget({ type: 'CUSTOM', placeId: null })).toBeNull();
    expect(stopTarget({ type: 'CUSTOM', placeId: 'x' })).toBeNull();
    expect(stopTarget({ type: 'SHOP', placeId: null })).toBeNull();
    expect(stopTarget({ type: 'SHOP', placeId: 's1' })).toBe('shop|s1');
    expect(stopTarget({ type: 'scenic', placeId: 'a' })).toBe('spot|Scenic|a');
    expect(stopTarget({ type: 'HOTEL', placeId: 'h' })).toBe('spot|Hotel|h');
    expect(stopTarget({ type: 'TRANSFER', placeId: 't' })).toBeNull();
    expect(stopTags('CUSTOM')).toEqual(['地点', '自选']);
  });

  it('点站点:景点、酒店跳详情页;店铺、自定义地点不跳页(弹站点详情卡)', () => {
    expect(stopPage({ type: 'SHOP', placeId: 's1' })).toBeNull();
    expect(stopPage({ type: 'CUSTOM', placeId: null })).toBeNull();
    expect(stopPage({ type: 'SCENIC', placeId: 'a' })).toBe('spot|Scenic|a');
    expect(stopPage({ type: 'HOTEL', placeId: 'h' })).toBe('spot|Hotel|h');
  });

  it('拼单的几行与每站付款说明', () => {
    expect(isSplit(split)).toBe(true);
    expect(isSplit(routeOf())).toBe(false);
    expect(splitLines(split)).toEqual([
      '拼单 ¥45.5/人',
      '成团进度 4/6',
      '招募中',
    ]);
    expect(splitLines(routeOf())).toEqual([]);
    expect(
      splitLines({
        ...split,
        pricePerPersonCents: null,
        splitStatus: 'FAILED',
      }),
    ).toEqual(['拼单 · 金额待定', '成团进度 4/6', '未成团']);
    expect(stopPayNote(split, { prepaid: true })).toBe('发起人代买');
    expect(stopPayNote(split, { prepaid: false })).toBe('到店各自付');
    expect(stopPayNote(routeOf(), { prepaid: false })).toBeNull();
    expect(copy.splitStatus('FORMED')).toBe('已成团');
    expect(copy.transferStatus('PENDING')).toBeTruthy();
  });

  it('金额:元 ↔ 分', () => {
    expect(copy.yuan(4500)).toBe('¥45');
    expect(copy.yuan(4550)).toBe('¥45.5');
    expect(copy.yuan(4555)).toBe('¥45.55');
    expect(copy.yuan(null)).toBeNull();
    expect(centsOf('45')).toBe(4500);
    expect(centsOf(' 45.5 ')).toBe(4550);
    expect(centsOf('45.555')).toBeNull();
    expect(centsOf('-1')).toBeNull();
    expect(centsOf('')).toBeNull();
    expect(PublishRules.priceCents('')).toBeNull();
    expect(PublishRules.priceCents('12.3')).toBe(1230);
    expect(PublishRules.priceCents('abc')).toBeNaN();
  });

  it('默认每人金额 = 已付合计 ÷ 满员人数(向上取整到分)', () => {
    expect(PublishRules.defaultPrice(27000, 6)).toBe(4500);
    expect(PublishRules.defaultPrice(10000, 3)).toBe(3334);
    expect(PublishRules.defaultPrice(0, 6)).toBeNull();
    expect(PublishRules.defaultPrice(10000, 0)).toBeNull();
  });

  it('发布:代买要勾站、金额要合法;集合说明最多 500 字;各自付不带拼单字段', () => {
    const now = Date.parse('2026-11-07T02:00:00Z');
    const r = routeOf({
      nodes: [
        node('江汉路', { lat: 30.58, lng: 114.29, sortOrder: 1 }),
        node('黄鹤楼', { sortOrder: 2 }),
      ],
    });
    const d = PublishRules.defaults(r, now);
    const build = (i: Partial<PublishInput>) =>
      PublishRules.build(r, { ...d, ...i }, null, now);
    const errOf = (i: Partial<PublishInput>) => {
      const x = build(i);
      return 'error' in x ? x.error : null;
    };
    expect(errOf({ costMode: 'ORGANIZER_PAYS' })).toBe(
      '选「发起人代买」时，至少勾一个代买的站',
    );
    expect(
      errOf({ costMode: 'ORGANIZER_PAYS', prepaidStops: [1], price: '4x' }),
    ).toBe('每人金额要填数字，最多两位小数');
    expect(errOf({ meetingNote: '字'.repeat(501) })).toBe(
      '集合说明最多 500 个字',
    );
    const ok = build({
      costMode: 'ORGANIZER_PAYS',
      prepaidStops: [2, 1],
      price: '45.5',
      meetingNote: ' C 口见 ',
    });
    expect('form' in ok && ok.form).toMatchObject({
      meetingNote: 'C 口见',
      costMode: 'ORGANIZER_PAYS',
      prepaidStops: [1, 2],
      pricePerPersonCents: 4550,
    });
    // 金额不填:后端按订单自动算
    const auto = build({ costMode: 'ORGANIZER_PAYS', prepaidStops: [1] });
    expect('form' in auto && auto.form.pricePerPersonCents).toBeNull();
    const self = build({ prepaidStops: [1], price: '10' });
    expect('form' in self && self.form.prepaidStops).toBeUndefined();
    expect('form' in self && self.form.pricePerPersonCents).toBeUndefined();
  });

  it('发布文案只说发到闲晃今日路线', () => {
    expect(copy.PUBLISH_TO_XIANHUANG).toBe('发布到闲晃找搭子');
    expect(copy.PUBLISH_PAGE_TITLE).toBe('发布到今日路线');
  });
});

describe('店铺画像(对照 ShopProfile.clean)', () => {
  it('去引用、去标题、去一句话和「基本信息」段', () => {
    const raw = [
      '# 巷子里的热干面',
      '> 一句话[f:1]',
      '## 基本信息',
      '- 地址:江汉路',
      '## 招牌与必点[e:2]',
      '- **热干面** 芝麻酱足',
      '',
      '',
      '',
      '## 适合场景',
      '早餐   ',
    ].join('\n');
    expect(cleanShopProfile(raw)).toBe(
      '## 招牌与必点\n- **热干面** 芝麻酱足\n\n## 适合场景\n早餐',
    );
    expect(cleanShopProfile('# 店名\n> 一句话')).toBeNull();
    expect(cleanShopProfile(null)).toBeNull();
  });

  it('画成块与行内粗体', () => {
    expect(mdBlocks('## 招牌\n- 热干面\n1. 豆皮\n\n早餐\n午餐')).toEqual([
      { kind: 'heading', level: 2, text: '招牌' },
      { kind: 'item', marker: '•', text: '热干面' },
      { kind: 'item', marker: '1.', text: '豆皮' },
      { kind: 'para', text: '早餐 午餐' },
    ]);
    expect(mdInline('**热干面** 芝麻酱')).toEqual([
      ['热干面', true],
      [' 芝麻酱', false],
    ]);
  });
});
