/**
 * 业务页 bundle 入口:把 src/pages/registry.ts 里的每一页注册成一个 RN 根组件(moduleName = 登记名)。
 * @format
 */
import { AppRegistry } from 'react-native';
import { pages } from './src/pages/registry';
import { withRnRoot } from './src/RnRoot';
import { ChatShopCard } from './src/pages/discover/ChatShopCard';
import { ChatRouteCard } from './src/pages/discover/ChatRouteCard';

AppRegistry.registerComponent('XhChatShopCard', () => ChatShopCard);
AppRegistry.registerComponent('XhChatRouteCard', () => ChatRouteCard);

// 根组件先包好再登记:原生更新属性(会员中心返回时的 resumed)会重新调一次 provider,
// 每次现包一个新的组件类型,React 会把整棵树卸掉重挂(丢滚动位置、重新加载)。
Object.entries(pages).forEach(([name, Page]) => {
  const Root = withRnRoot(Page, name);
  AppRegistry.registerComponent(name, () => Root);
});
