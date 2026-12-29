/**
 * 晃友页私聊会话列表放在页面外、整个 JS 进程共用一份(同 noticesStore 的消息盒子):
 *  - 从私聊页返回时晃友页会重新挂上,原来每次挂上都新建列表、从空开始取,会话和顶上「晃儿通知」各自到达,
 *    页面从上往下一段段长出来。共用一份后返回时直接显示上次的整页,后台 `revalidate` 重取第一页再整页替换;
 *  - 会话第一页还存一份到本机(按账号分),App 重开后先摆上(`Pager.prime`),后端第一页回来整页换掉;
 *  - 按登录账号分:换了账号(或退出)就丢掉上一份。
 */
import { bizApi, Pager } from '../../api';
import type { ConversationItem } from '../../api';
import { host } from '../../bridge/host';

/** 本机缓存的 key 与版本(条目形状变了就加版本,旧的当没有)。 */
export const CONVERSATIONS_CACHE_KEY = 'conversations-v1';

type Store = {
  account: string | null;
  pager: Pager<ConversationItem>;
};

let store: Store | null = null;

/** 读出的缓存:不是数组、缺字段的条目丢掉。 */
export function parseConversationsCache(
  json: string | null,
): ConversationItem[] {
  if (!json) {
    return [];
  }
  try {
    const v: unknown = JSON.parse(json);
    if (!Array.isArray(v)) {
      return [];
    }
    return v.filter(
      (c): c is ConversationItem =>
        c != null &&
        typeof c.id === 'string' &&
        typeof c.title === 'string' &&
        typeof c.unread === 'number',
    );
  } catch {
    return [];
  }
}

function saveFirstPage(s: Store) {
  if (store !== s || s.account == null) {
    return;
  }
  const items = s.pager.state.items.slice(0, s.pager.pageSize);
  host.writeCache(CONVERSATIONS_CACHE_KEY, JSON.stringify(items));
}

function current(): Store {
  const account = host.session().accountId ?? null;
  if (store == null || store.account !== account) {
    let s!: Store;
    const pager = new Pager<ConversationItem>((c, l) =>
      bizApi.conversations({ cursor: c, limit: l }).then(page => {
        if (c == null) {
          // 第一页:等 Pager 换上之后再存(Pager 的 then 排在这之后)
          setTimeout(() => saveFirstPage(s), 0);
        }
        return page;
      }),
    );
    s = { account, pager };
    store = s;
    if (account != null) {
      host.readCache(CONVERSATIONS_CACHE_KEY).then(json => {
        if (store === s) {
          pager.prime(parseConversationsCache(json));
        }
      });
    }
  }
  return store;
}

/** 当前账号的会话列表(共用一份;页面挂上时调 `revalidate()`)。 */
export function conversationsPager(): Pager<ConversationItem> {
  return current().pager;
}

/** 单测用:丢掉共用的那份。 */
export function resetConversationsStore(): void {
  store = null;
}
