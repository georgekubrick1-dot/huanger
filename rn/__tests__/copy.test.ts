import * as copy from '../src/biz/copy';
import {
  membershipLook,
  medalAssetPath,
  medalSmallAssetPath,
} from '../src/biz/membership';

declare const __dirname: string;
import { alpha } from '../src/theme';
import type { TrackInfo } from '../src/api';
import { TAG_ICON_PATHS, tagIcon } from '../src/ui/tagIcons';

describe('说法与格式化(对照 BizCopy)', () => {
  it('距离、价格、评分、计数', () => {
    expect([
      copy.distance(850.4),
      copy.distance(1234),
      copy.distance(-1),
      copy.distance(null),
    ]).toEqual(['850m', '1.2km', null, null]);
    expect([copy.price(88), copy.price(18.25), copy.price(0)]).toEqual([
      '88',
      '18.3',
      null,
    ]);
    expect(copy.rating(4.56)).toBe('4.6');
    expect([copy.count(9999), copy.count(12345)]).toEqual(['9999', '1.2万']);
  });

  it('路线状态、时长、距离、两站之间', () => {
    expect(copy.routeStatus('PUBLISHED', 'FULL')).toBe('已满员');
    expect(copy.routeStatus('SAVED')).toBe('草稿');
    expect(copy.routeStatus(null, 'OPEN')).toBe('招募中');
    expect([
      copy.duration(45),
      copy.duration(150),
      copy.duration(null),
    ]).toEqual(['约45分钟', '约2.5小时', '待确认']);
    expect([copy.routeDistance(3.0), copy.routeDistance(3.24)]).toEqual([
      '直线约3公里',
      '直线约3.2公里',
    ]);
    expect([copy.leg('walking', 12), copy.leg(null, null)]).toEqual([
      '步行 约12分钟',
      null,
    ]);
    expect(copy.routeCardLine('武汉', null, 5)).toBe(
      '武汉 · 未定日期 · 5 个地点',
    );
  });

  it('时间按北京时间算', () => {
    const now = Date.parse('2026-11-08T02:00:00Z'); // 北京 10:00
    expect(copy.meetingTime('2026-11-08T01:30:00Z', now)).toBe('今日 09:30');
    expect(copy.meetingTime('2026-11-08T17:00:00Z', now)).toBe('明日 01:00');
    expect(copy.meetingTime('2026-11-20T01:30:00Z', now)).toBe(
      '11月20日 09:30',
    );
    expect(copy.meetingTime('2026-11-20', now)).toBe('待确认');
    expect(copy.shortTime('2026-11-07T12:00:00Z', now)).toBe('昨天');
    expect(copy.shortTime('2025-03-01T12:00:00Z', now)).toBe('2025/3/1');
    expect(copy.dateTime('2026-11-08')).toBe('2026-11-08');
    expect(copy.publishedAgo('2026-11-07T23:00:00Z', now)).toBe('3小时前发布');
  });

  it('关注按钮、资料限制', () => {
    expect(copy.followLabel({ following: true, followedBy: true })).toBe(
      '互相关注',
    );
    expect(copy.followLabel({ following: false, followedBy: true })).toBe(
      '回关',
    );
    expect(copy.ProfileRules.problem(' ', '', [])).toBe('昵称不能为空');
    expect(copy.ProfileRules.addTag(['a'], ' a ')).toEqual(['a']);
    expect(copy.ProfileRules.addTag(['a'], '😀b')).toEqual(['a', '😀b']);
    expect(copy.ProfileRules.addTag(['a'], '五个字标签')).toEqual(['a']);
    expect(copy.ProfileRules.blocked(['咖啡控'], '熬夜党')).toBeNull();
    expect(
      copy.ProfileRules.problem(
        'x',
        '',
        Array.from({ length: 11 }, (_, i) => `t${i}`),
      ),
    ).toBe('最多选择 10 个标签');
    expect(
      copy.profileTags({
        tags: ['咖啡', ' 咖啡 ', '女生'],
        gender: 'FEMALE',
        genderTagHidden: false,
      }),
    ).toEqual([{ label: '女生', icon: 'gender-female' }, { label: '咖啡' }]);
    expect(
      copy.profileTags({
        tags: ['咖啡'],
        gender: 'MALE',
        genderTagHidden: true,
      }),
    ).toEqual([{ label: '咖啡' }]);
  });
});

describe('会员展示(对照 MembershipLook)', () => {
  const t = (over: Partial<TrackInfo>): TrackInfo => ({
    code: 'DINING_RADAR',
    name: '干饭雷达',
    points: 12,
    level: 2,
    display: 'LV2',
    nextGap: 3,
    active: true,
    thresholds: [5, 10, 15],
    maxLevelAt: null,
    ...over,
  });

  it('等级、进度与下一级', () => {
    expect(membershipLook.levelText(t({ level: 0 }))).toBe('未解锁');
    expect(membershipLook.levelText(t({ level: 7, display: '顶级·2' }))).toBe(
      'L7',
    );
    expect(membershipLook.stepProgress(t({}))).toEqual([2, 5]);
    expect(membershipLook.nextLevelText(t({}))).toBe('距 L3 还差 3 家店铺');
    expect(membershipLook.toggle(['A', 'B', 'C'], 'D')).toEqual([
      'A',
      'B',
      'C',
    ]);
    expect(membershipLook.toggle(['A'], 'A')).toEqual([]);
  });

  it('勋章图路径', () => {
    expect(medalAssetPath('DINING_RADAR', 9, true)).toBe(
      'membership/dining-radar-l9-lit.webp',
    );
    expect(medalAssetPath('DINING_RADAR', 12, true)).toBe(
      'membership/dining-radar-l10-lit.webp',
    );
    expect(medalAssetPath('LOCAL_GUIDE', null, false)).toBe(
      'membership/local-recommender-cert-unlit.webp',
    );
    expect(medalAssetPath('NOPE', 1, true)).toBeNull();
  });

  it('勋章墙:贡献组在行为组前,开路人第一、修路人紧随其后', () => {
    const track = (code: string) =>
      ({ code, name: code, level: 0, active: true, display: '' } as TrackInfo);
    const wall = membershipLook.wall({
      tracks: [
        track('DINING_FOODIE'),
        track('DINING_RADAR'),
        track('FUN_DETECTIVE'),
        track('ROUTE_FIXER'),
        track('ROUTE_PIONEER'),
        track('ACTIVE_DAYS'),
      ],
      certifications: [],
    } as any);
    expect(wall.map(([g]) => g)).toEqual([
      'Contribution',
      'Behavior',
      'Certification',
    ]);
    expect(wall[0]?.[1].map(x => x.code)).toEqual([
      'ROUTE_PIONEER',
      'ROUTE_FIXER',
      'DINING_RADAR',
      'FUN_DETECTIVE',
    ]);
  });

  it('修路人:贡献组、按次计(0.7.2 卡住的分享)、去分享路书、图路径', () => {
    expect(membershipLook.groupOf('ROUTE_FIXER')).toBe('Contribution');
    expect(membershipLook.quantity('ROUTE_FIXER')).toEqual({
      unit: '次',
      subject: '卡住的分享',
      action: '已分享',
    });
    expect(membershipLook.nextStep('ROUTE_FIXER')).toEqual({
      label: '分享路书',
      action: 'ShareRoutebook',
    });
    for (let lv = 1; lv <= 7; lv++) {
      for (const lit of [true, false]) {
        expect(medalAssetPath('ROUTE_FIXER', lv, lit)).toBe(
          `membership/route-fixer-l${lv}-${lit ? 'lit' : 'unlit'}.webp`,
        );
      }
    }
  });

  it('开路人:贡献组、按次计(0.7.2 办成的分享)、图路径', () => {
    expect(membershipLook.groupOf('ROUTE_PIONEER')).toBe('Contribution');
    expect(membershipLook.quantity('ROUTE_PIONEER')).toEqual({
      unit: '次',
      subject: '办成的分享',
      action: '已分享',
    });
    for (let lv = 1; lv <= 7; lv++) {
      for (const lit of [true, false]) {
        expect(medalAssetPath('ROUTE_PIONEER', lv, lit)).toBe(
          `membership/route-pioneer-l${lv}-${lit ? 'lit' : 'unlit'}.webp`,
        );
      }
    }
  });
});

it('各成长线和总等级佩戴位 L1~L10 都用 APK 小图(不再走设计库旧稿)', () => {
  const fs = require('node:fs');
  const path = require('node:path');
  for (const [code, slug] of [
    ['ROUTE_PIONEER', 'route-pioneer'],
    ['ROUTE_FIXER', 'route-fixer'],
  ] as const) {
    for (let lv = 1; lv <= 10; lv++) {
      const p = medalSmallAssetPath(code, lv);
      expect(p).toBe(`membership/${slug}-l${lv}-small-lit.webp`);
      expect(
        fs.existsSync(path.join(__dirname, '../../app/src/main/assets', p!)),
      ).toBe(true);
    }
    expect(medalSmallAssetPath(code, 0)).toBe(
      `membership/${slug}-l1-small-lit.webp`,
    );
  }
  for (const [code, slug] of [
    ['TOTAL', 'total-level'],
    ['DINING_RADAR', 'dining-radar'],
    ['FUN_DETECTIVE', 'fun-detective'],
    ['PHOTO_SPOT_HUNTER', 'photo-spot-hunter'],
    ['GROWTH_AMBASSADOR', 'growth-ambassador'],
    ['DINING_FOODIE', 'dining-foodie'],
    ['PLACE_PLAYER', 'place-player'],
    ['ACTIVE_DAYS', 'active-days'],
  ] as const) {
    for (let lv = 1; lv <= 10; lv++) {
      const p = medalSmallAssetPath(code, lv);
      expect(p).toBe(`membership/${slug}-l${lv}-small-lit.webp`);
      expect(
        fs.existsSync(path.join(__dirname, '../../app/src/main/assets', p!)),
      ).toBe(true);
    }
  }
  expect(medalSmallAssetPath('LOCAL_GUIDE', 9)).toBeNull();
});

it('alpha 从令牌派生半透明色', () => {
  expect(alpha('#FD6715', 0.5)).toBe('rgba(253, 103, 21, 0.5)');
  expect(alpha('#fff', 1)).toBe('rgba(255, 255, 255, 1)');
  expect(alpha('rgba(0, 0, 0, 0.56)', 0.5)).toBe('rgba(0, 0, 0, 0.28)');
});

describe('个性标签图标(照小程序 PROFILE_TAG_ICONS)', () => {
  it('目录标签有专属图标,MBTI 用咖啡豆,其余兜底 tag;每个图标都有路径', () => {
    expect(tagIcon('夜猫子')).toBe('moon');
    expect(tagIcon('熟了话多')).toBe('chat');
    expect(tagIcon('轻微社恐')).toBe('user-invisible');
    expect(tagIcon('露营')).toBe('forest');
    expect(tagIcon('咖啡')).toBe('bean');
    expect(tagIcon('INFP')).toBe('bean');
    expect(tagIcon('a专业代打')).toBe('tag');
    for (const paths of Object.values(TAG_ICON_PATHS)) {
      expect(paths.length).toBeGreaterThan(0);
    }
  });
});
