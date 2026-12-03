import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { MePage } from '../src/pages/me/MePage';
import {
  PRIVACY_URL,
  PersonaPage,
  personaStatusLine,
} from '../src/pages/me/PersonaPage';
import { personaOf } from '../src/api/bizApi';
import { XhThemeProvider } from '../src/theme';
import { fakeState, resetFakeHost } from '../src/testing/fakeHost';
import { allText, byTestId, pressable } from './helpers';

beforeEach(resetFakeHost);

const mounted: ReactTestRenderer.ReactTestRenderer[] = [];
afterEach(async () => {
  await act(async () => mounted.splice(0).forEach(t => t.unmount()));
});

const flush = () => act(async () => new Promise<void>(r => setTimeout(r, 0)));

async function render(el: React.ReactElement) {
  let tree!: ReactTestRenderer.ReactTestRenderer;
  await act(async () => {
    tree = ReactTestRenderer.create(<XhThemeProvider>{el}</XhThemeProvider>);
  });
  mounted.push(tree);
  await flush();
  return tree;
}

const press = async (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  act(async () =>
    pressable(tree.root, id).props.onPress({ stopPropagation() {} }),
  );

/** 按读屏文字点设计库按钮(ButtonGroup 不收 testID)。 */
const pressLabel = async (
  tree: ReactTestRenderer.ReactTestRenderer,
  label: string,
) =>
  act(async () =>
    tree.root
      .findAll(
        n =>
          n.props.accessibilityLabel === label &&
          typeof n.props.onPress === 'function',
      )[0]!
      .props.onPress({ stopPropagation() {} }),
  );

/** testID 外壳里那个设计库按钮是否不可点。 */
const off = (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  tree.root
    .findAll(n => n.props.testID === id)
    .flatMap(n => n.findAll(c => c.props.accessibilityState != null))[0]!.props
    .accessibilityState.disabled;

const has = (tree: ReactTestRenderer.ReactTestRenderer, id: string) =>
  tree.root.findAll(n => n.props.testID === id).length > 0;

const ok = (body: unknown, status = 200) => ({
  status,
  body: JSON.stringify(body),
});

const state = (latest: object | null, extra: object = {}) =>
  ok({ latest, remainingToday: 3, available: true, ...extra });

const ready = {
  id: 'g1',
  mode: 'FACE',
  status: 'READY',
  avatarMediaId: 'm-ai',
  imageUrl: 'https://img/ai.png',
  createdAt: '2026-11-10T10:00:00Z',
  completedAt: '2026-11-10T10:01:00Z',
};

const posts = (path: string) =>
  fakeState.calls.filter(
    c => c[0] === 'request' && c[1] === 'POST' && c[2] === path,
  );

describe('创建AI形象', () => {
  it('「我的」顶栏「创建AI形象」打开独立页', async () => {
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ accountId: 'a1', displayName: '我' }),
    );
    const tree = await render(<MePage />);
    await act(async () =>
      tree.root
        .findAll(
          n => n.props.accessibilityLabel === '创建AI形象' && n.props.onPress,
        )[0]!
        .props.onPress({ stopPropagation() {} }),
    );
    expect(fakeState.calls).toContainEqual(['openRnPage', 'XhPersona', '{}']);
  });

  it('照小程序人脸资料页:先拍照/选照片才出现提交,上传用 PERSONA_FACE,带幂等键发 FACE,随后显示生成中', async () => {
    fakeState.responses.set('GET /account/persona', state(null));
    fakeState.handlers.set('POST /account/persona', () =>
      ok({ id: 'g2', mode: 'FACE', status: 'QUEUED' }, 202),
    );
    fakeState.picks = ['file:///pick/1.jpg', 'file:///pick/2.jpg'];
    const tree = await render(<PersonaPage />);
    const text0 = allText(tree.root);
    expect(text0).toContain('人脸资料');
    expect(text0).toContain('创建AI形象');
    expect(text0).toContain('上传一张正面照');
    expect(text0).toContain('今天还能生成 3 次');
    expect(has(tree, 'persona-submit-group')).toBe(false);
    expect(has(tree, 'persona-random')).toBe(true);
    await pressLabel(tree, '拍照');
    expect(fakeState.calls).toContainEqual(['takePhoto']);
    expect(byTestId(tree.root, 'persona-photo')).toBeTruthy();
    expect(has(tree, 'persona-random')).toBe(false);
    await pressLabel(tree, '更换照片');
    expect(fakeState.calls).toContainEqual(['pickImage']);
    expect(allText(tree.root)).toContain('确认照片后，同意用途并创建专属形象');
    await pressLabel(tree, '同意用途并创建');
    await flush();
    expect(fakeState.calls).toContainEqual([
      'uploadImage',
      'file:///pick/2.jpg',
      'PERSONA_FACE',
    ]);
    const [call] = posts('/account/persona');
    expect(JSON.parse(call![3] as string)).toEqual({
      mode: 'FACE',
      faceMediaId: 'm-1',
    });
    expect(JSON.stringify(call![4])).toContain('Idempotency-Key');
    expect(allText(tree.root)).toContain('AI 形象排队中');
    expect(off(tree, 'persona-random')).toBe(true);
  });

  it('移除照片先确认;隐私政策打开外链', async () => {
    fakeState.responses.set('GET /account/persona', state(null));
    fakeState.picks = ['file:///pick/1.jpg'];
    const tree = await render(<PersonaPage />);
    await pressLabel(tree, '选择照片');
    expect(has(tree, 'persona-photo')).toBe(true);
    await press(tree, 'persona-clear');
    expect(allText(tree.root)).toContain('删除本次照片？');
    await pressLabel(tree, '删除');
    expect(has(tree, 'persona-photo')).toBe(false);
    await press(tree, 'persona-privacy');
    expect(fakeState.calls).toContainEqual(['openExternal', PRIVACY_URL]);
  });

  it('生成好了在预览区显示,设为头像走 PATCH /account/me;暂时跳过 = 随机生成,不带照片', async () => {
    fakeState.responses.set(
      'GET /account/persona',
      state({ id: 'g3', mode: 'RANDOM', status: 'PROCESSING' }),
    );
    fakeState.responses.set('PATCH /account/me', ok({}));
    fakeState.responses.set(
      'GET /v1/social/users/me',
      ok({ accountId: 'a1', displayName: '我' }),
    );
    const tree = await render(<PersonaPage pollMs={20} />);
    expect(allText(tree.root)).toContain('AI 形象正在生成');
    fakeState.responses.set(
      'GET /account/persona',
      state(ready, { remainingToday: 2 }),
    );
    await act(async () => new Promise<void>(r => setTimeout(r, 60)));
    await flush();
    expect(allText(tree.root)).toContain('AI 形象已生成');
    expect(allText(tree.root)).toContain('更新AI形象');
    expect(byTestId(tree.root, 'persona-result')).toBeTruthy();
    expect(fakeState.calls).toContainEqual(['toast', 'AI 形象已生成']);
    await press(tree, 'persona-adopt');
    await flush();
    const patch = fakeState.calls.find(
      c => c[0] === 'request' && c[1] === 'PATCH' && c[2] === '/account/me',
    );
    expect(JSON.parse(patch![3] as string)).toEqual({ avatarMediaId: 'm-ai' });
    expect(fakeState.calls).toContainEqual(['toast', '已设为头像']);
    expect(allText(tree.root)).toContain('已设为头像');

    // 已有形象时同小程序:不再有「暂时跳过」
    expect(has(tree, 'persona-random')).toBe(false);

    fakeState.responses.set('GET /account/persona', state(null));
    fakeState.handlers.set('POST /account/persona', () =>
      ok({ id: 'g4', mode: 'RANDOM', status: 'QUEUED' }, 202),
    );
    const t2 = await render(<PersonaPage />);
    await press(t2, 'persona-random');
    await flush();
    expect(JSON.parse(posts('/account/persona')[0]![3] as string)).toEqual({
      mode: 'RANDOM',
    });
    expect(fakeState.calls).toContainEqual(['toast', '已选择随机AI形象']);
  });

  it('次数用完、服务不可用时按钮不可点;后端报错显示原因', async () => {
    fakeState.responses.set(
      'GET /account/persona',
      state(null, { remainingToday: 0 }),
    );
    const tree = await render(<PersonaPage />);
    expect(allText(tree.root)).toContain('今天的生成次数已用完');
    expect(off(tree, 'persona-random')).toBe(true);

    fakeState.responses.set('GET /account/persona', state(null));
    fakeState.responses.set(
      'POST /account/persona',
      ok(
        {
          error: {
            code: 'PERSONA_IN_PROGRESS',
            message: 'AI 形象正在生成，请稍等',
          },
        },
        409,
      ),
    );
    const t2 = await render(<PersonaPage />);
    await press(t2, 'persona-random');
    await flush();
    expect(allText(t2.root)).toContain('AI 形象正在生成，请稍等');
  });

  it('状态文案与解析', () => {
    expect(
      personaStatusLine({ latest: null, remainingToday: 3, available: false })
        .text,
    ).toBe('AI 形象服务暂不可用，请稍后再来。');
    expect(
      personaStatusLine({
        latest: personaOf({ status: 'FAILED' }),
        remainingToday: 1,
        available: true,
      }).text,
    ).toContain('上次没有生成成功');
    expect(personaOf({ status: '??', mode: 'X', imageUrl: '' })).toMatchObject({
      status: 'FAILED',
      mode: 'RANDOM',
      imageUrl: null,
    });
  });
});
