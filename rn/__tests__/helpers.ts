/* 单测公用的小工具(不是测试文件:jest.config 的 testMatch 只认 *.test.*)。 */
import type { ReactTestInstance } from 'react-test-renderer';

/** 把 style(数组、嵌套、函数式 Pressable 的结果)拍平成一个对象。 */
export function flatStyle(node: ReactTestInstance): Record<string, unknown> {
  let s = node.props.style;
  if (typeof s === 'function') {
    s = s({ pressed: false });
  }
  const list = ([] as unknown[]).concat(s).flat(Infinity).filter(Boolean);
  return Object.assign({}, ...(list as object[]));
}

/** testID 对应的宿主元素(View / Text,样式已经是最终的)。 */
export function byTestId(
  root: ReactTestInstance,
  id: string,
): ReactTestInstance {
  const all = root.findAll(
    n => n.props.testID === id && typeof n.type === 'string',
  );
  if (!all.length) {
    throw new Error(`没有 testID=${id}`);
  }
  return all[0]!;
}

/** testID 对应的、带 onPress 的那一层(组件实例)。 */
export function pressable(
  root: ReactTestInstance,
  id: string,
): ReactTestInstance {
  const all = root.findAll(
    n => n.props.testID === id && typeof n.props.onPress === 'function',
  );
  if (all.length) {
    return all[0]!;
  }
  // 设计库组件不收 testID:页面在外面包一层带 testID 的 View,点里面第一个可点的
  const inner = root
    .findAll(n => n.props.testID === id)
    .flatMap(n => n.findAll(c => typeof c.props.onPress === 'function'));
  if (!inner.length) {
    throw new Error(`没有可点的 testID=${id}`);
  }
  return inner[0]!;
}

/** 页面上所有文字拼起来(只看 Text 的字符串子节点)。 */
export function allText(root: ReactTestInstance): string {
  return root
    .findAll(n => typeof n.type === 'string' && n.type.includes('Text'))
    .flatMap(n => ([] as unknown[]).concat(n.props.children))
    .filter(c => typeof c === 'string' || typeof c === 'number')
    .join('|');
}

/**
 * 让 testID 对应的网络图片彻底失败:NetImage 失败后会隔一会儿自动重试 1 次,这里把首次和重试都报失败
 * (中间等过重试间隔)。[act] 由调用方传入(react-test-renderer 的 act)。
 */
export async function failImage(
  root: ReactTestInstance,
  id: string,
  act: (cb: () => Promise<void>) => Promise<void>,
  waitMs = 650,
): Promise<void> {
  const img = () =>
    root.findAll(
      n => n.props.testID === id && typeof n.props.onError === 'function',
    )[0];
  for (let i = 0; i < 2; i++) {
    const n = img();
    if (!n) {
      return;
    }
    await act(async () => n.props.onError());
    if (i === 0) {
      await act(() => new Promise<void>(r => setTimeout(r, waitMs)));
    }
  }
}
