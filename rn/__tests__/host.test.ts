import { host, toScheme } from '../src/bridge/host';
import { fakeEvents, fakeState, resetFakeHost } from '../src/testing/fakeHost';

beforeEach(resetFakeHost);

describe('宿主桥封装', () => {
  it('深浅色只认 dark,其余按浅色', () => {
    expect(toScheme('dark')).toBe('dark');
    expect(toScheme('light')).toBe('light');
    expect(toScheme(undefined)).toBe('light');
  });

  it('深浅色事件转成 ColorScheme', () => {
    const seen: string[] = [];
    const sub = host.onColorScheme(s => seen.push(s));
    fakeEvents.scheme.emit('dark');
    fakeEvents.scheme.emit('weird');
    sub.remove();
    fakeEvents.scheme.emit('dark');
    expect(seen).toEqual(['dark', 'light']);
  });

  it('请求体序列化成 JSON,导航参数原样交给原生', async () => {
    fakeState.responses.set('POST /x', { status: 200, body: '{"ok":true}' });
    await host.request('POST', '/x', { a: 1 });
    host.openRnPage('XhMe', { id: '7' });
    await host.request('POST', '/y', undefined, { 'Idempotency-Key': 'k' });
    expect(fakeState.calls).toEqual([
      ['request', 'POST', '/x', '{"a":1}'],
      ['openRnPage', 'XhMe', '{"id":"7"}'],
      ['request', 'POST', '/y', null, '{"Idempotency-Key":"k"}'],
    ]);
  });
});
