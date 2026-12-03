/* eslint-env jest */
// 单测里没有原生宿主:用一个可控的假 XhHost 顶替 TurboModule(见 src/testing/fakeHost.ts)
jest.mock(
  './src/native/NativeXhHost',
  () => require('./src/testing/fakeHost').fakeNative,
);
// 安全区:单测里没有原生测量,四边按 0(库自带的 jest/mock.tsx 是未转译的 TS,不能直接用)
jest.mock('react-native-safe-area-context', () => {
  const actual = jest.requireActual('react-native-safe-area-context');
  const insets = { top: 0, right: 0, bottom: 0, left: 0 };
  const frame = { x: 0, y: 0, width: 360, height: 800 };
  return {
    ...actual,
    useSafeAreaInsets: () => insets,
    useSafeAreaFrame: () => frame,
    initialWindowMetrics: { insets, frame },
  };
});
// 装饰字体(霞鹜文楷子集)在 RnRoot 里配置;单测直接画页面,这里同样配上,设计库 Tag 就不再提示缺字体
require('./src/fonts');
