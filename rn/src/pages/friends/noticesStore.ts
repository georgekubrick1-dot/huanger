/**
 * 「晃儿通知」的数据放在页面外、整个 JS 进程共用一份(先显示上次的、后台取新的再换上):
 *  - 消息盒子:晃友页置顶行和晃儿通知页(XhInbox)用同一个 Pager。页面挂上时有上次的就直接显示,后台 `revalidate`
 *    重取第一页,取回来整页替换,失败留着旧的;
 *  - 本机已送达的晃儿提醒:同样留着上次读到的一份,挂上和从后台回来时重读;
 *  - 本机点开过的消息记成已读:后台重取回来时后端可能还没处理完标已读,取回的那条照样显示已读,角标不跳回去。
 * 按登录账号分:换了账号(或退出)就丢掉上一份,不让别人的通知闪出来。
 * 消息盒子第一页还存一份到本机(宿主 `readCache` / `writeCache`,也按账号分,退出登录时宿主删掉):App 重开后先摆上它
 * (`Pager.prime`),后端第一页回来整页换掉。
 */
import { bizApi, Pager } from '../../api';
import type { InboxEntry } from '../../api';
import { host } from '../../bridge/host';
import type { DeliveredReminder } from '../../bridge/host';

/** 本机缓存的 key 与版本(条目形状变了就加版本,旧的当没有)。 */
export const INBOX_CACHE_KEY = 'inbox-v1';

type Store = {
  account: string | null;
  inbox: Pager<InboxEntry>;
  reminders: DeliveredReminder[];
  readIds: Set<string>;
};

let store: Store | null = null;
const reminderListeners = new Set<() => void>();

/** 读出的缓存:不是数组、缺字段的条目丢掉。 */
export function parseInboxCache(json: string | null): InboxEntry[] {
  if (!json) {
    return [];
  }
  try {
    const v: unknown = JSON.parse(json);
    if (!Array.isArray(v)) {
      return [];
    }
    return v.filter(
      (e): e is InboxEntry =>
        e != null &&
        typeof e.id === 'string' &&
        typeof e.title === 'string' &&
        typeof e.read === 'boolean',
    );
  } catch {
    return [];
  }
}

function saveFirstPage(s: Store) {
  if (store !== s || s.account == null) {
    return;
  }
  const items = s.inbox.state.items.slice(0, s.inbox.pageSize);
  host.writeCache(INBOX_CACHE_KEY, JSON.stringify(items));
}

function current(): Store {
  const account = host.session().accountId ?? null;
  if (store == null || store.account !== account) {
    const readIds = new Set<string>();
    let s!: Store;
    const inbox = new Pager<InboxEntry>((c, l) =>
      bizApi.inbox({ cursor: c, limit: l }).then(page => {
        const fixed = {
          ...page,
          items: page.items.map(e =>
            !e.read && readIds.has(e.id) ? { ...e, read: true } : e,
          ),
        };
        if (c == null) {
          // 第一页:等 Pager 换上之后再存(Pager 的 then 排在这之后)
          setTimeout(() => saveFirstPage(s), 0);
        }
        return fixed;
      }),
    );
    s = { account, inbox, reminders: [], readIds };
    store = s;
    if (account != null) {
      host.readCache(INBOX_CACHE_KEY).then(json => {
        if (store === s) {
          inbox.prime(parseInboxCache(json));
        }
      });
    }
  }
  return store;
}

/** 当前账号的消息盒子(共用一份;页面挂上时调 `revalidate()`)。 */
export function inboxPager(): Pager<InboxEntry> {
  return current().inbox;
}

/** 本机标一条已读(列表里改掉,之后重取回来也按已读显示;本机缓存一起改)。 */
export function markReadLocally(id: string): void {
  const s = current();
  s.readIds.add(id);
  s.inbox.update(it => (it.id === id ? { ...it, read: true } : it));
  saveFirstPage(s);
}

/** 上次读到的本机提醒(没读过为空列表)。 */
export function cachedReminders(): DeliveredReminder[] {
  return current().reminders;
}

/** 重读本机提醒;读完通知订阅者。读的过程中换了账号就丢掉结果。 */
export function reloadReminders(): void {
  const s = current();
  host.deliveredReminders().then(list => {
    if (store !== s) {
      return;
    }
    s.reminders = list;
    reminderListeners.forEach(l => l());
  });
}

export function subscribeReminders(listener: () => void): () => void {
  reminderListeners.add(listener);
  return () => {
    reminderListeners.delete(listener);
  };
}

/** 单测用:丢掉共用的那份。 */
export function resetNoticesStore(): void {
  store = null;
}
