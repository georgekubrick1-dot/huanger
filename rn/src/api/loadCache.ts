/**
 * 一次性加载(`useLoadable`)的「上次取到的样子」:进页面先摆上它、后台再取新的,不再先闪一下加载中再整块撑开。
 *
 *  - 两层:进程内存(同步,首帧就能用)+ 宿主本机缓存(`host.readCache` / `writeCache`,App 重开后也有;宿主按账号分目录,
 *    退出登录整目录删掉,同消息盒子、会话列表的首页缓存)。
 *  - 只认当前登录的账号:内存条目的键带账号 id,账号变了(换号、退出)整份内存清掉;没登录不读不写。
 *  - 只是缓存:读不出、格式不对都当没有;本机文件只给 key 合规(小写字母、数字、`-`,≤40)且声明了 `persist` 的。
 */
import { host } from '../bridge/host';

const FILE_KEY = /^[a-z0-9-]{1,40}$/;
/** 内存最多留这么多条(详情页按 id 记,翻多了丢最早的)。 */
const MAX_ENTRIES = 64;

let owner: string | null = null;
const mem = new Map<string, unknown>();

function account(): string | null {
  const a = host.session().accountId ?? null;
  if (a !== owner) {
    // 换号或退出:上个账号的一条都不留
    mem.clear();
    owner = a;
  }
  return a;
}

/** 内存里当前账号的这一份;没有为 undefined。 */
export function peekCached<T>(key: string): T | undefined {
  if (account() == null) {
    return undefined;
  }
  return mem.get(key) as T | undefined;
}

/** 内存没有再读本机文件(只读 persist 的 key);读到顺手放进内存。 */
export async function readCached<T>(
  key: string,
  persist: boolean,
): Promise<T | undefined> {
  const hit = peekCached<T>(key);
  if (hit !== undefined) {
    return hit;
  }
  const a = account();
  if (a == null || !persist || !FILE_KEY.test(key)) {
    return undefined;
  }
  const json = await host.readCache(key);
  if (json == null || account() !== a) {
    return undefined;
  }
  try {
    const v = JSON.parse(json) as T;
    if (v == null) {
      return undefined;
    }
    remember(key, v);
    return v;
  } catch {
    return undefined;
  }
}

/** 记下新取到的;[from] 是发请求时的账号,和现在的不一样就不记(取的过程中换了号)。 */
export function writeCached<T>(
  key: string,
  value: T,
  persist: boolean,
  from: string | null = host.session().accountId ?? null,
): void {
  const a = account();
  if (a == null || a !== from) {
    return;
  }
  remember(key, value);
  if (persist && FILE_KEY.test(key)) {
    let json: string;
    try {
      json = JSON.stringify(value);
    } catch {
      return;
    }
    host.writeCache(key, json);
  }
}

/** 当前账号(给调用方在发请求前记下,回来时传给 writeCached)。 */
export function cacheOwner(): string | null {
  return account();
}

/** 清掉内存这一层(测试、退出登录;本机文件由宿主删)。 */
export function clearLoadCache(): void {
  mem.clear();
  owner = null;
}

function remember(key: string, value: unknown) {
  mem.delete(key);
  mem.set(key, value);
  while (mem.size > MAX_ENTRIES) {
    const first = mem.keys().next().value;
    if (first === undefined) {
      break;
    }
    mem.delete(first);
  }
}
