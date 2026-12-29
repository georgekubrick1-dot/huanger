import { useEffect, useRef, useState } from 'react';

/*
 * 业务页浮层共用一层蒙层(0.6.18,同 Compose `OverlayScrim`):底部弹层、操作菜单、对话框叠几层屏幕都只暗一层。
 * 每个开着的浮层登记一次;最早登记、还开着的那个画蒙层,后面叠上来的蒙层透明。纯逻辑部分单测见 scrim.test.ts。
 */
type Listener = () => void;
const open: object[] = [];
const listeners = new Set<Listener>();
const notify = () => listeners.forEach(l => l());

export const scrimStack = {
  register(token: object) {
    if (!open.includes(token)) {
      open.push(token);
      notify();
    }
  },
  unregister(token: object) {
    const i = open.indexOf(token);
    if (i >= 0) {
      open.splice(i, 1);
      notify();
    }
  },
  owns: (token: object) => open[0] === token,
  depth: () => open.length,
  subscribe(l: Listener) {
    listeners.add(l);
    return () => {
      listeners.delete(l);
    };
  },
  reset() {
    open.length = 0;
    notify();
  },
};

/** 这一层浮层开着时登记;返回蒙层该用的颜色(叠在上面的那层是透明)。 */
export function useScrimColor(visible: boolean, color: string): string {
  const token = useRef({}).current;
  const [, tick] = useState(0);
  // 渲染时就登记,第一帧就知道自己是不是叠在上面的那层,不先闪一下双层
  if (visible) scrimStack.register(token);
  useEffect(() => {
    const off = scrimStack.subscribe(() => tick(n => n + 1));
    return off;
  }, []);
  useEffect(() => {
    if (!visible) scrimStack.unregister(token);
    return () => scrimStack.unregister(token);
  }, [visible, token]);
  return visible && scrimStack.owns(token) ? color : 'transparent';
}
