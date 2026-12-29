import { tabPageColor } from '../src/theme/pageBackground';
import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import {
  FriendsPage,
  InboxPage,
  NOTICES_WAIT_MS,
  noticeIcon,
  unreadText,
} from '../src/pages/friends/FriendsPage';
import { messageTime } from '../src/ui/miniapp';
import { defaultAvatarIndex } from '../src/ui/media';
import { mergeReminders } from '../src/pages/friends/reminders';
import { parseReminders } from '../src/bridge/host';
import { XhThemeProvider } from '../src/theme';
import type { ColorScheme } from '../src/theme';
import type { InboxEntry } from '../src/api';
import {
  INBOX_CACHE_KEY,
  parseInboxCache,
  resetNoticesStore,
} from '../src/pages/friends/noticesStore';
import {
  CONVERSATIONS_CACHE_KEY,
  parseConversationsCache,
  resetConversationsStore,
} from '../src/pages/friends/conversationsStore';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, flatStyle, pressable } from './helpers';

beforeEach(() => {
  resetFakeHost();
  resetNoticesStore();
  resetConversationsStore();
});

// 每个用例画出来的页面用完都卸掉:还挂着的会订阅宿主事件、留下列表的定时器
const mounted: ReactTestRenderer.ReactTestRenderer[] = [];
afterEach(async () => {
  await act(async () => mounted.splice(0).forEach(t => t.unmount()));
});

const flush = () => act(async () => new Promise<void>(r => setTimeout(r, 0)));

async function render(el: React.ReactElement, scheme?: ColorScheme) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(
      <XhThemeProvider scheme={scheme}>{el}</XhThemeProvider>,
    );
  });
  mounted.push(tree);
  await flush();
  return tree;
}

const json = (status: number, body: unknown) => ({
  status,
  body: JSON.stringify(body),
});

const CONVS = 'GET /v1/im/conversations?limit=20';
const INBOX = 'GET /v1/inbox?limit=20';

const conv = (id: string, extra: object = {}) => ({
  id,
  title: '',
  peer: { accountId: `p-${id}`, displayName: `晃友${id}` },
  lastMessage: { text: `你好${id}` },
  lastMessageAt: '2020-01-02T03:04:00Z',
  unreadCount: 0,
  canSend: true,
  ...extra,
});

describe('晃友(小程序消息页样式)', () => {
  it('会话列表:名字、预览、未读(过 99 写 99+)、时间;点开进私聊页;末尾「已显示全部会话」与去发现', async () => {
    fakeState.responses.set(
      CONVS,
      json(200, {
        items: [
          conv('c1', { unreadCount: 3 }),
          conv('c2', { unreadCount: 120, title: '路线群' }),
        ],
      }),
    );
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    const text = allText(tree.root);
    expect(text).toContain('晃友');
    expect(text).toContain('晃儿通知');
    expect(text).toContain('安排进展和提醒，会在这里告诉你。');
    expect(text).toContain('晃友c1');
    expect(text).toContain('你好c1');
    expect(text).toContain('路线群');
    expect(text).toContain('|3|');
    expect(text).toContain('99+');
    expect(text).toContain('1/2 11:04');
    expect(text).toContain('已显示全部会话');
    expect(text).not.toContain('去发现，认识更多晃友');
    expect(
      tree.root.findAll(n => n.props.accessibilityLabel === '返回'),
    ).toHaveLength(0);
    await act(async () =>
      pressable(tree.root, 'conversation-c1').props.onPress(),
    );
    expect(fakeState.calls).toContainEqual(['openPage', 'conv|c1']);
    await act(async () => pressable(tree.root, 'notices-row').props.onPress());
    expect(fakeState.calls).toContainEqual(['openPage', 'inbox']);
    expect(
      tree.root.findAll(n => n.props.testID === 'find-friends'),
    ).toHaveLength(0);
  });

  it('进出晃友页都让宿主重拉未读(底栏晃友 Tab 的点)', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [] }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    const count = () =>
      fakeState.calls.filter(c => c[0] === 'refreshUnread').length;
    expect(count()).toBe(1);
    await act(async () => tree.unmount());
    expect(count()).toBe(2);
  });

  it('置顶「晃儿通知」显示最新一条与消息盒子未读数', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [] }));
    fakeState.responses.set(
      INBOX,
      json(200, {
        items: [
          {
            id: 'i1',
            title: '报名通过',
            occurredAt: '2026-11-08T01:45:00Z',
            read: false,
          },
          {
            id: 'i2',
            title: '旧消息',
            occurredAt: '2026-11-01T01:00:00Z',
            read: false,
          },
        ],
      }),
    );
    const tree = await render(<FriendsPage />);
    const text = allText(tree.root);
    expect(text).toContain('报名通过');
    expect(text).not.toContain('旧消息');
    expect(text).toContain('|2|');
  });

  it('没有私聊时不画大图标空态,只留「已显示全部会话」与去发现;取不到时出错可重试', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [] }));
    let tree = await render(<FriendsPage />);
    const text = allText(tree.root);
    expect(text).not.toContain('还没有会话');
    expect(text).not.toContain('参与路线或联系旅伴后');
    expect(
      tree.root.findAll(n => n.props.testID === 'chat-state'),
    ).toHaveLength(0);
    expect(text).toContain('已显示全部会话');
    expect(text).not.toContain('去发现，认识更多晃友');

    resetFakeHost();
    fakeState.responses.set(
      CONVS,
      json(503, { error: { code: 'DEPENDENCY_UNAVAILABLE', message: '' } }),
    );
    tree = await render(<FriendsPage />);
    expect(allText(tree.root)).toContain('消息暂时加载失败');
    fakeState.responses.set(CONVS, json(200, { items: [conv('c1')] }));
    await act(async () =>
      pressable(tree.root, 'chat-state-action').props.onPress(),
    );
    await flush();
    expect(allText(tree.root)).toContain('晃友c1');
  });

  it('标题下没有搜索框(11-10 用户拍板去掉)', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [conv('c1')] }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    expect(
      tree.root.findAll(n => n.props.testID === 'friends-search-input'),
    ).toHaveLength(0);
    expect(allText(tree.root)).not.toContain('搜索联系人或聊天记录');
  });

  it('没头像的会话用 3 张插画默认头像之一,按对方账号固定选', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [conv('c1')] }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    const n = defaultAvatarIndex('p-c1');
    const img = byTestId(tree.root, `avatar-default-${n}`);
    expect(img.props.source).toEqual({
      uri: `asset:/avatars/default-${n}.webp`,
    });
  });

  it('未读数从一位变两位时换新的角标文字重新测量,不沿用旧宽度被切', async () => {
    let unread = 9;
    fakeState.handlers.set(CONVS, () =>
      json(200, { items: [conv('c1', { unreadCount: unread })] }),
    );
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    const text = () => byTestId(tree.root, 'unread-badge-text');
    const before = text();
    expect(before.props.children).toBe('9');
    unread = 10;
    await act(async () => fakeEvents.conversations.emit('c1'));
    await flush();
    const after = text();
    expect(after.props.children).toBe('10');
    // 不是原地改字的同一个 Text
    expect(after).not.toBe(before);
    expect(flatStyle(byTestId(tree.root, 'unread-badge')).flexShrink).toBe(0);
  });

  it('原生侧报会话有变化(新消息、已读)时从第一页重拉', async () => {
    let n = 0;
    fakeState.handlers.set(CONVS, () =>
      json(200, { items: [conv('c1', { unreadCount: n++ === 0 ? 2 : 0 })] }),
    );
    const tree = await render(<FriendsPage />);
    expect(
      tree.root.findAll(x => x.props.testID === 'unread-badge'),
    ).not.toHaveLength(0);
    await act(async () => fakeEvents.conversations.emit('c1'));
    await flush();
    expect(
      fakeState.calls.filter(c => c[2] === '/v1/im/conversations?limit=20'),
    ).toHaveLength(2);
    expect(
      tree.root.findAll(x => x.props.testID === 'unread-badge'),
    ).toHaveLength(0);
  });

  /** 某个接口每次请求挂起,由用例手动放行。 */
  function deferred(key: string) {
    const pending: Array<(r: { status: number; body: string }) => void> = [];
    fakeState.handlers.set(
      key,
      () =>
        new Promise(resolve => pending.push(resolve)) as unknown as {
          status: number;
          body: string;
        },
    );
    return pending;
  }
  const rowsOf = (tree: ReactTestRenderer.ReactTestRenderer) =>
    tree.root.findAll(
      n =>
        typeof n.props.testID === 'string' &&
        n.props.testID.startsWith('conversation-c') &&
        typeof n.props.onPress === 'function',
    ).length;
  const noticesShown = (tree: ReactTestRenderer.ReactTestRenderer) =>
    tree.root.findAll(
      n => n.props.testID === 'notices-row' && typeof n.type === 'string',
    ).length > 0;

  it('首屏:会话和置顶「晃儿通知」都到了才一起显示,不先出置顶行再出会话', async () => {
    const convs = deferred(CONVS);
    const inbox = deferred(INBOX);
    const tree = await render(<FriendsPage />);
    expect(noticesShown(tree)).toBe(false);
    expect(rowsOf(tree)).toBe(0);

    await act(async () =>
      inbox.splice(0).forEach(r => r(json(200, { items: [] }))),
    );
    await flush();
    expect(noticesShown(tree)).toBe(false);

    await act(async () =>
      convs
        .splice(0)
        .forEach(r => r(json(200, { items: [conv('c1'), conv('c2')] }))),
    );
    await flush();
    expect(noticesShown(tree)).toBe(true);
    expect(rowsOf(tree)).toBe(2);
  });

  it('通知迟迟不回时不拖住会话:等一会儿先显示', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [conv('c1')] }));
    deferred(INBOX);
    const tree = await render(<FriendsPage />);
    expect(rowsOf(tree)).toBe(0);
    await act(
      async () => new Promise<void>(r => setTimeout(r, NOTICES_WAIT_MS + 50)),
    );
    expect(rowsOf(tree)).toBe(1);
    expect(noticesShown(tree)).toBe(true);
  });

  it('从私聊页返回(页面重新挂上):上次的整页立刻显示,后台取回来再换上', async () => {
    const items = Array.from({ length: 15 }, (_, i) => conv(`c${i + 1}`));
    fakeState.responses.set(CONVS, json(200, { items }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    let tree = await render(<FriendsPage />);
    expect(rowsOf(tree)).toBe(15);
    await act(async () => tree.unmount());

    const convs = deferred(CONVS);
    deferred(INBOX);
    tree = await render(<FriendsPage />);
    // 不转圈、不分段:置顶行和 15 个会话第一帧就在
    expect(noticesShown(tree)).toBe(true);
    expect(rowsOf(tree)).toBe(15);
    expect(convs.length).toBe(1);

    await act(async () =>
      convs.splice(0).forEach(r =>
        r(
          json(200, {
            items: [conv('c1', { unreadCount: 5 }), ...items.slice(1)],
          }),
        ),
      ),
    );
    await flush();
    expect(allText(tree.root)).toContain('|5|');
    expect(rowsOf(tree)).toBe(15);
  });

  it('App 重开时先摆上本机存的会话第一页;只认这个账号的', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [conv('c1')] }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    await render(<FriendsPage />);
    await flush();
    expect(
      parseConversationsCache(
        fakeState.cache.get(`a1/${CONVERSATIONS_CACHE_KEY}`) ?? null,
      ),
    ).toEqual([expect.objectContaining({ id: 'c1' })]);

    resetConversationsStore();
    resetNoticesStore();
    deferred(CONVS);
    const tree = await render(<FriendsPage />);
    await flush();
    expect(allText(tree.root)).toContain('晃友c1');

    resetConversationsStore();
    fakeState.session = { ...fakeState.session, accountId: 'a2' };
    const other = await render(<FriendsPage />);
    expect(allText(other.root)).not.toContain('晃友c1');
    expect(parseConversationsCache('{')).toEqual([]);
  });

  it('未读数文字;消息时间(北京时间)', () => {
    expect(unreadText(1)).toBe('1');
    expect(unreadText(99)).toBe('99');
    expect(unreadText(100)).toBe('99+');
    const now = Date.parse('2026-11-09T06:00:00Z');
    expect(messageTime('2026-11-09T01:05:00Z', now)).toBe('09:05');
    expect(messageTime('2026-11-08T01:05:00Z', now)).toBe('昨天 09:05');
    expect(messageTime('2026-10-24T12:27:00Z', now)).toBe('10/24 20:27');
    expect(messageTime(null, now)).toBe('');
  });

  it.each(['light', 'dark'] as const)(
    '%s:页面底和背景图跟着主题,用 AI 对话页窗影,不叠白雾',
    async scheme => {
      fakeState.responses.set(
        CONVS,
        json(200, { items: [conv('c1', { unreadCount: 1 })] }),
      );
      const tree = await render(<FriendsPage />, scheme);
      expect(flatStyle(byTestId(tree.root, 'rn-friends')).backgroundColor).toBe(
        tabPageColor(scheme === 'dark'),
      );
      expect(byTestId(tree.root, 'chat-background').props.source).toEqual(
        scheme === 'light'
          ? require('../assets/home/window-light.webp')
          : require('../assets/home/window-dark.webp'),
      );
      // 按屏宽铺、顶对齐,不按高度放大裁切(0.6.18.4)
      const bg = flatStyle(byTestId(tree.root, 'chat-background'));
      expect(bg.top).toBe(0);
      expect((bg.height as number) / (bg.width as number)).toBeCloseTo(
        1624 / 750,
        2,
      );
      expect(
        tree.root.findAll(n => n.props.testID === 'chat-background-wash'),
      ).toHaveLength(0);
    },
  );

  it('背景随宿主主题实时切换并可切回浅色', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [] }));
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await render(<FriendsPage />);
    const source = () => byTestId(tree.root, 'chat-background').props.source;
    expect(source()).toEqual(require('../assets/home/window-light.webp'));
    await act(async () => fakeEvents.scheme.emit('dark'));
    expect(source()).toEqual(require('../assets/home/window-dark.webp'));
    expect(
      tree.root.findAll(n => n.props.testID === 'chat-background-wash'),
    ).toHaveLength(0);
    await act(async () => fakeEvents.scheme.emit('light'));
    expect(source()).toEqual(require('../assets/home/window-light.webp'));
  });
});

describe('晃儿通知(消息盒子 XhInbox)', () => {
  const at = (iso: string) => Date.parse(iso);

  async function openInboxPage() {
    const tree = await render(<InboxPage />);
    await flush();
    return tree;
  }

  it('消息盒子与本机提醒按时间倒序合在一起;点消息标已读并跳转,点本机提醒回到那个对话', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, {
        items: [
          {
            id: 'i1',
            title: '报名通过',
            summary: '去看看',
            occurredAt: '2026-11-08T01:45:00Z',
            read: false,
            targetType: 'ROUTE',
            targetId: 'r1',
          },
          {
            id: 'i2',
            title: '新粉丝',
            occurredAt: '2026-11-07T01:00:00Z',
            read: true,
          },
        ],
      }),
    );
    fakeState.responses.set('POST /v1/inbox/i1/read', json(204, {}));
    fakeState.reminders = JSON.stringify([
      {
        triggerId: 't1',
        threadId: 'c9',
        text: '给妈妈打电话',
        atMs: at('2026-11-08T01:00:00Z'),
      },
    ]);
    const tree = await openInboxPage();
    const text = allText(tree.root);
    expect(text).toContain('晃儿通知');
    expect(text.indexOf('报名通过')).toBeLessThan(text.indexOf('给妈妈打电话'));
    expect(text.indexOf('给妈妈打电话')).toBeLessThan(text.indexOf('新粉丝'));
    expect(text).toContain('已加载全部通知');
    expect(
      tree.root.findAll(
        n => n.props.testID === 'dot-unread' && typeof n.type === 'string',
      ),
    ).toHaveLength(1);

    const items = tree.root.findAll(
      n =>
        n.props.testID === 'reminder-item' &&
        typeof n.props.onPress === 'function',
    );
    await act(async () => items[0]!.props.onPress());
    await flush();
    expect(fakeState.calls).toContainEqual(['openPage', 'route|r1']);
    expect(
      fakeState.calls.some(
        c => c[1] === 'POST' && c[2] === '/v1/inbox/i1/read',
      ),
    ).toBe(true);
    // 后端标完已读后让宿主重拉未读,底栏晃友 Tab 的点跟着灭
    const markAt = fakeState.calls.findIndex(
      c => c[1] === 'POST' && c[2] === '/v1/inbox/i1/read',
    );
    expect(
      fakeState.calls.findIndex(
        (c, i) => i > markAt && c[0] === 'refreshUnread',
      ),
    ).toBeGreaterThan(markAt);
    expect(
      tree.root.findAll(
        n => n.props.testID === 'dot-unread' && typeof n.type === 'string',
      ),
    ).toHaveLength(0);

    await act(async () => items[1]!.props.onPress());
    // 0.7.2.1:回到那个对话,定位到建这条提醒的那条回复(没记那一轮的旧记录按提醒原文找)
    expect(fakeState.calls).toContainEqual([
      'openConversationAt',
      'c9',
      `text:给妈妈打电话|run:reminder:t1:${at(
        '2026-11-08T01:00:00Z',
      )}|trigger:t1`,
    ]);
  });

  it('「闲晃有新版本」那一条:点开交给宿主拉起版本更新浮层(release|版本名)', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, {
        items: [
          {
            id: 'r97',
            title: '闲晃有新版本 0.6.17',
            summary: '新版本提醒更醒目',
            occurredAt: '2026-11-14T01:00:00Z',
            read: false,
            targetType: 'APP_RELEASE',
            targetId: '0.6.17',
          },
        ],
      }),
    );
    fakeState.responses.set('POST /v1/inbox/r97/read', json(204, {}));
    const tree = await openInboxPage();
    const item = tree.root.findAll(
      n =>
        n.props.testID === 'reminder-item' &&
        typeof n.props.onPress === 'function',
    )[0]!;
    await act(async () => item.props.onPress());
    await flush();
    expect(fakeState.calls).toContainEqual(['openPage', 'release|0.6.17']);
    expect(noticeIcon('release|0.6.17')).toBe('system');
  });

  it('消息盒子取不到时本机提醒照样显示,顶上一条「通知暂时加载失败」可重试', async () => {
    fakeState.responses.set(INBOX, json(500, {}));
    fakeState.reminders = JSON.stringify([
      {
        triggerId: 't1',
        threadId: 'c9',
        text: '带伞',
        atMs: at('2026-11-08T01:00:00Z'),
      },
    ]);
    const tree = await openInboxPage();
    const text = allText(tree.root);
    expect(text).toContain('带伞');
    expect(text).toContain('通知暂时加载失败');
    fakeState.responses.set(
      INBOX,
      json(200, { items: [{ id: 'i9', title: '新消息', read: false }] }),
    );
    await act(async () => pressable(tree.root, 'inbox-retry').props.onPress());
    await flush();
    expect(allText(tree.root)).toContain('新消息');
  });

  it('两边都没有时空态「暂无通知消息」;返回', async () => {
    fakeState.responses.set(INBOX, json(200, { items: [] }));
    const tree = await openInboxPage();
    expect(allText(tree.root)).toContain('暂无通知消息');
    await act(async () =>
      tree.root
        .findAll(
          n =>
            n.props.accessibilityLabel === '返回' &&
            typeof n.props.onPress === 'function',
        )[0]!
        .props.onPress({ stopPropagation: () => {} }),
    );
    expect(fakeState.calls).toContainEqual(['goBack']);
  });

  it('类型图标:路线、店铺景区、其他', () => {
    expect(noticeIcon('route|r1')).toBe('route');
    expect(noticeIcon('shop|s1')).toBe('dining');
    expect(noticeIcon('spot|Scenic|s1')).toBe('dining');
    expect(noticeIcon(null)).toBe('system');
  });

  it('合并规则同 ReminderFeed.merge:没时间的放最后;消息盒子没取完时更早的本机提醒先不放', () => {
    const inbox: InboxEntry[] = [
      {
        id: 'i1',
        title: 'a',
        summary: null,
        occurredAt: '2026-11-08T01:45:00Z',
        read: false,
        target: null,
      },
      {
        id: 'i2',
        title: 'b',
        summary: null,
        occurredAt: '2026-11-07T01:00:00Z',
        read: false,
        target: null,
      },
      {
        id: 'i3',
        title: 'c',
        summary: null,
        occurredAt: null,
        read: false,
        target: null,
      },
    ];
    const t1 = at('2026-11-08T01:00:00Z');
    const local = [
      { triggerId: 't1', threadId: 'c9', text: 'x', atMs: t1 },
      { triggerId: 't1', threadId: 'c9', text: 'x', atMs: t1 },
    ];
    expect(mergeReminders(inbox, local, true).map(r => r.key)).toEqual([
      'i:i1',
      `l:t1:${t1}`,
      'i:i2',
      'i:i3',
    ]);
    expect(
      mergeReminders(inbox.slice(0, 1), local, false).map(r => r.key),
    ).toEqual(['i:i1']);
  });

  it('桥给的本机提醒:缺字段的丢掉,不是数组为空', () => {
    expect(
      parseReminders(
        '[{"triggerId":"t","threadId":"c","text":"x","atMs":1},{"triggerId":"t"}]',
      ),
    ).toEqual([{ triggerId: 't', threadId: 'c', text: 'x', atMs: 1 }]);
    expect(parseReminders('{}')).toEqual([]);
    expect(parseReminders('')).toEqual([]);
  });

  it('0.6.17 晃儿通知带 originRun(定位到建它的那一轮);原对话已删时 threadId 为空串', () => {
    expect(
      parseReminders(
        '[{"triggerId":"t","threadId":"c","text":"x","atMs":1,"originRun":"r1"},{"triggerId":"u","threadId":"","text":"y","atMs":2}]',
      ),
    ).toEqual([
      { triggerId: 't', threadId: 'c', text: 'x', atMs: 1, originRun: 'r1' },
      { triggerId: 'u', threadId: '', text: 'y', atMs: 2 },
    ]);
  });
});

describe('晃儿通知:先显示上次的,后台取新的再换上', () => {
  const entry = (id: string, title: string, read = false) => ({
    id,
    title,
    occurredAt: '2026-11-08T01:45:00Z',
    read,
  });

  /** 后端每次请求挂起,由用例手动放行。 */
  function deferredInbox() {
    const pending: Array<(r: { status: number; body: string }) => void> = [];
    // 宿主假实现的 request 是 async,返回的 Promise 会被展开
    fakeState.handlers.set(
      INBOX,
      () =>
        new Promise(resolve => pending.push(resolve)) as unknown as {
          status: number;
          body: string;
        },
    );
    return pending;
  }

  it('晃友页取过的消息,进晃儿通知立刻显示,不转圈;后台取回来后整页换成新的', async () => {
    fakeState.responses.set(CONVS, json(200, { items: [] }));
    fakeState.responses.set(
      INBOX,
      json(200, { items: [entry('i1', '旧通知')] }),
    );
    await render(<FriendsPage />);

    const pending = deferredInbox();
    const tree = await render(<InboxPage />);
    expect(allText(tree.root)).toContain('旧通知');
    expect(
      tree.root.findAll(n => n.props.testID === 'empty-state'),
    ).toHaveLength(0);
    expect(pending.length).toBeGreaterThan(0);

    await act(async () =>
      pending
        .splice(0)
        .forEach(r => r(json(200, { items: [entry('i2', '新通知')] }))),
    );
    await flush();
    const text = allText(tree.root);
    expect(text).toContain('新通知');
    expect(text).not.toContain('旧通知');
  });

  it('后台重取失败时留着上次的,不整页报错', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, { items: [entry('i1', '旧通知')] }),
    );
    let tree = await render(<InboxPage />);
    await act(async () => tree.unmount());

    fakeState.responses.set(INBOX, json(500, {}));
    tree = await render(<InboxPage />);
    await flush();
    const text = allText(tree.root);
    expect(text).toContain('旧通知');
    expect(text).not.toContain('通知暂时加载失败');
  });

  it('点开过的消息,后台取回来后端还标未读时也按已读显示', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, { items: [entry('i1', '报名通过')] }),
    );
    fakeState.responses.set('POST /v1/inbox/i1/read', json(204, {}));
    let tree = await render(<InboxPage />);
    const item = tree.root.find(
      n =>
        n.props.testID === 'reminder-item' &&
        typeof n.props.onPress === 'function',
    );
    await act(async () => item.props.onPress());
    await act(async () => tree.unmount());

    tree = await render(<InboxPage />);
    await flush();
    expect(
      tree.root.findAll(
        n => n.props.testID === 'dot-unread' && typeof n.type === 'string',
      ),
    ).toHaveLength(0);
  });

  it('第一次进、后端还没回来时,本机提醒先显示', async () => {
    const pending = deferredInbox();
    fakeState.reminders = JSON.stringify([
      { triggerId: 't1', threadId: 'c9', text: '喝水', atMs: 1 },
    ]);
    const tree = await render(<InboxPage />);
    await flush();
    expect(allText(tree.root)).toContain('喝水');
    expect(pending.length).toBe(1);
  });

  it('换了账号就不显示上一个账号的通知', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, { items: [entry('i1', '甲的通知')] }),
    );
    let tree = await render(<InboxPage />);
    await act(async () => tree.unmount());

    fakeState.session = { ...fakeState.session, accountId: 'a2' };
    deferredInbox();
    tree = await render(<InboxPage />);
    expect(allText(tree.root)).not.toContain('甲的通知');
  });

  it('App 重开(进程里没有)时先摆上本机存的第一页,后端回来再换', async () => {
    fakeState.cache.set(
      `a1/${INBOX_CACHE_KEY}`,
      JSON.stringify([entry('i1', '上次的通知')]),
    );
    const pending = deferredInbox();
    const tree = await render(<InboxPage />);
    expect(allText(tree.root)).toContain('上次的通知');

    await act(async () =>
      pending
        .splice(0)
        .forEach(r => r(json(200, { items: [entry('i2', '最新通知')] }))),
    );
    await flush();
    const text = allText(tree.root);
    expect(text).toContain('最新通知');
    expect(text).not.toContain('上次的通知');
    // 新的第一页存回本机
    expect(fakeState.cache.get(`a1/${INBOX_CACHE_KEY}`)).toContain('最新通知');
  });

  it('本机缓存只认这个账号的', async () => {
    fakeState.cache.set(
      `a2/${INBOX_CACHE_KEY}`,
      JSON.stringify([entry('i1', '乙的通知')]),
    );
    deferredInbox();
    const tree = await render(<InboxPage />);
    expect(allText(tree.root)).not.toContain('乙的通知');
  });

  it('点开一条后本机缓存里也记成已读', async () => {
    fakeState.responses.set(
      INBOX,
      json(200, { items: [entry('i1', '报名通过')] }),
    );
    fakeState.responses.set('POST /v1/inbox/i1/read', json(204, {}));
    const tree = await render(<InboxPage />);
    const item = tree.root.find(
      n =>
        n.props.testID === 'reminder-item' &&
        typeof n.props.onPress === 'function',
    );
    await act(async () => item.props.onPress());
    await flush();
    const saved = parseInboxCache(
      fakeState.cache.get(`a1/${INBOX_CACHE_KEY}`) ?? null,
    );
    expect(saved).toEqual([expect.objectContaining({ id: 'i1', read: true })]);
  });

  it('缓存坏了、不是数组、缺字段都当没有', () => {
    expect(parseInboxCache(null)).toEqual([]);
    expect(parseInboxCache('{')).toEqual([]);
    expect(parseInboxCache('{}')).toEqual([]);
    expect(parseInboxCache('[{"id":"x"},null]')).toEqual([]);
  });
});
