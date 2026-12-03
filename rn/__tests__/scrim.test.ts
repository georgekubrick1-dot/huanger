import { scrimStack } from '../src/ui/scrim';

/** 业务页浮层共用一层蒙层(0.6.18):叠几层都只暗一层,关掉任一层深度不变。 */
describe('scrimStack', () => {
  afterEach(() => scrimStack.reset());

  it('只有最早打开、还开着的浮层画蒙层', () => {
    const sheet = {};
    const dialog = {};
    scrimStack.register(sheet);
    scrimStack.register(dialog);
    expect(scrimStack.owns(sheet)).toBe(true);
    expect(scrimStack.owns(dialog)).toBe(false);
    expect(scrimStack.depth()).toBe(2);
  });

  it('关上面那层后下面仍是唯一一层;关下面那层蒙层交给上面', () => {
    const sheet = {};
    const dialog = {};
    scrimStack.register(sheet);
    scrimStack.register(dialog);
    scrimStack.unregister(dialog);
    expect(scrimStack.owns(sheet)).toBe(true);
    scrimStack.register(dialog);
    scrimStack.unregister(sheet);
    expect(scrimStack.owns(dialog)).toBe(true);
  });

  it('重复登记不加深', () => {
    const a = {};
    scrimStack.register(a);
    scrimStack.register(a);
    expect(scrimStack.depth()).toBe(1);
  });
});
