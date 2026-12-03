/**
 * 业务页的导航:统一的 `nav.*`,背后是原生桥。业务页自己的页面栈在 Compose 宿主(`BizNavigator`)里,RN 页不另建栈:
 *  - `nav.open(bizPage.xxx(...))`:打开一张业务页(按 BizPage 编码);宿主决定画 Compose 还是 RN 实现;
 *  - `nav.openRn('XhXxx', props)`:压一张 RN 页(登记名见 src/pages/registry.ts),props 只能是 JSON 能表达的值;
 *  - `nav.back()`:返回;已是第一页时退出业务页(回到进来之前的那一页);
 *  - `nav.tab('Discover')`:换底部 Tab(丢掉详情页);`nav.huanger()` 回对话页;
 *  - `nav.conversation(id)` 回对话页打开某个对话;`nav.settings()` 打开设置页;`nav.external(url)` 外链。
 * 页面里只用 nav,不直接调 host 的导航方法,单测里看 fakeState.calls 即可。
 */
import { host } from '../bridge/host';
import { bizPage } from './pages';
import type { BizTab } from './pages';

export type RnProps = Record<
  string,
  | string
  | number
  | boolean
  | null
  | ReadonlyArray<unknown>
  | Record<string, unknown>
>;

export const nav = {
  open: (page: string): void => host.openPage(page),
  openRn: (component: string, props: RnProps = {}): void =>
    host.openRnPage(component, props),
  back: (): void => host.goBack(),
  tab: (t: BizTab): void => host.openPage(bizPage.tab(t)),
  huanger: (): void => host.openHuanger(),
  /** 回对话页并把一句话填进输入框(用户自己点发送)。 */
  askHuanger: (text: string): void => host.askHuanger(text),
  /** 回对话页并替用户直接发出这句话;发不出(没准备好等)时退回填进输入框。 */
  sendToHuanger: (text: string): void => host.sendToHuanger(text),
  /** 回对话页打开对话;给了定位串(见 `nav/focus.ts`)时滚到那条消息并闪烁,找不到就停在末尾。 */
  conversation: (id: string, focus?: string | null): void =>
    focus ? host.openConversationAt(id, focus) : host.openConversation(id),
  settings: (): void => host.openSettings(),
  /** 团购等外链:优先 App 链接,没有用网页链接(同 Compose `openExternal` 的取法;打不开时宿主提示)。 */
  external: (url: string | null | undefined, appUrl?: string | null): void => {
    const target = [appUrl, url].find(u => u != null && u.trim() !== '');
    if (target) {
      host.openExternal(target);
    } else {
      host.toast('这个团购暂时没有购买链接');
    }
  },
};

export { bizPage, DEFAULT_CITY, inboxTarget, favoriteTarget } from './pages';
export type { BizTab } from './pages';
