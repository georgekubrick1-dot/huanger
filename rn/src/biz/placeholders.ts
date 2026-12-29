/**
 * 首次加载占位用的「空数据」:页面拿它按真内容的样子画一遍、但看不见(`GhostState`),占位和真内容一样高,
 * 数据到了不跳。只用来量尺寸,不显示给用户,也不当真数据用。
 */
import type { MembershipInfo, TrackInfo, UserInfo } from '../api/models';
import { CONTRIBUTION } from './membership';

const BEHAVIOR_PLACEHOLDER = ['DINING_FOODIE', 'PLACE_PLAYER', 'ACTIVE_DAYS'];

function track(code: string): TrackInfo {
  return {
    code,
    name: '\u3000\u3000\u3000\u3000',
    points: 0,
    level: 0,
    display: 'L0',
    nextGap: 1,
    active: true,
    thresholds: [1, 2, 3],
    maxLevelAt: null,
  };
}

/** 会员数据占位:总等级 0,常见的成长线都在(勋章墙行数和真的大致一样)。 */
export const MEMBERSHIP_PLACEHOLDER: MembershipInfo = {
  total: track('TOTAL'),
  tracks: [...CONTRIBUTION, ...BEHAVIOR_PLACEHOLDER].map(track),
  certifications: [],
  featured: [],
  featuredManual: false,
};

/** 资料占位:没签名、没标签(新号的样子)。 */
export const USER_PLACEHOLDER: UserInfo = {
  accountId: '',
  displayName: ' ',
  avatarUrl: null,
  coverUrl: null,
  signature: null,
  tags: [],
  gender: null,
  genderTagHidden: true,
  birthDecade: null,
  region: null,
  level: null,
  featuredBadges: [],
  counts: { following: 0, followers: 0, friends: 0 },
  relation: { following: false, followedBy: false },
};
