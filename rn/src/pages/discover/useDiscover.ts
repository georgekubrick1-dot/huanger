import { useSyncExternalStore } from 'react';
import { bizApi } from '../../api';
import { host } from '../../bridge/host';
import { useSession } from '../../bridge/hooks';
import { toast } from '../../ui';
import { DiscoverModel, isDiscoverTab } from './model';
import type { DiscoverSnapshot, DiscoverSource } from './model';

/** 用户上次在发现页选的城市 code(宿主本机缓存,按账号分,退出登录时删掉)。 */
export const CITY_CACHE_KEY = 'discover-city';

/** 真的数据来源:接口走 bizApi(路径照 core 的 BizApi),定位走原生桥,提示走系统 toast。 */
export const liveSource: DiscoverSource = {
  shops: (f, cursor, limit) =>
    bizApi.shops({
      city: f.city?.code ?? null,
      query: f.query || null,
      sort: f.sort,
      at: f.at,
      cursor,
      limit,
    }),
  // 宝藏机位先用服务器的景区数据
  spots: (f, cursor, limit) =>
    bizApi.spots('Scenic', {
      city: f.city?.code ?? null,
      query: f.query || null,
      sort: f.spotSort,
      at: f.spotAt,
      cursor,
      limit,
    }),
  routes: (f, cursor, limit) =>
    bizApi.routes({
      city: f.city?.code ?? null,
      query: f.query || null,
      sort: f.routeSort,
      cursor,
      limit,
    }),
  users: (f, cursor, limit) =>
    bizApi.users({ query: f.query || null, cursor, limit }),
  // 已开放的城市(GET /v1/cities);取不到时模型退回只有武汉
  cities: () => bizApi.cities(),
  location: () => host.location(),
  savedCity: () =>
    host.readCache(CITY_CACHE_KEY).then(json => {
      try {
        const v: unknown = json ? JSON.parse(json) : null;
        return typeof v === 'string' ? v : null;
      } catch {
        return null;
      }
    }),
  saveCity: code => {
    host.writeCache(CITY_CACHE_KEY, JSON.stringify(code));
  },
  say: toast,
};

/* 单一账号会话拥有模型；RN surface/BizHost 重建不清空，退出或切号立即丢弃。 */
let shared: { key: string; model: DiscoverModel } | null = null;
const sessionIdentity = (session: ReturnType<typeof host.session>) =>
  JSON.stringify([session.signedIn, session.accountId]);
let sessionKey = sessionIdentity(host.session());
host.onSession(session => {
  const next = sessionIdentity(session);
  if (next !== sessionKey) {
    shared = null;
    sessionKey = next;
  }
});

export function discoverModel(
  key: string,
  source: DiscoverSource = liveSource,
): DiscoverModel {
  if (shared == null || shared.key !== key) {
    shared = { key, model: new DiscoverModel(source) };
    shared.model.loadCities();
  }
  return shared.model;
}

/** 单测用:丢掉模块里的状态。 */
export function resetDiscoverModel(): void {
  shared = null;
}

/**
 * 页面用的状态。`hostKey` 只保留宿主兼容，不参与缓存身份；`tabRequest` 是宿主给的一次性页签请求(`<页签>#<序号>`,
 * 会员中心「参加路线」「逛店」进来时带),同一个请求只认一次,回到这一页不会把用户自己选的页签又改回去。
 */
export function useDiscover(
  _hostKey: string | null | undefined,
  tabRequest: string | null | undefined,
  source?: DiscoverSource,
): { model: DiscoverModel; snap: DiscoverSnapshot; me: string | null } {
  const session = useSession();
  const me = session.signedIn ? session.accountId : null;
  const model = discoverModel(`${me ?? ''}`, source);
  if (tabRequest && model.lastTabRequest !== tabRequest) {
    // 还没订阅(第一次渲染)时改,不会在渲染中通知别的组件
    model.lastTabRequest = tabRequest;
    const tab = tabRequest.split('#')[0];
    if (isDiscoverTab(tab)) {
      model.selectTab(tab);
    }
  }
  const snap = useSyncExternalStore(model.subscribe, model.getSnapshot);
  return { model, snap, me };
}
