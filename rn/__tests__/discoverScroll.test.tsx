import React from 'react';
import Renderer, { act } from 'react-test-renderer';
import { FlatList } from 'react-native';
import { Pager } from '../src/api/paging';
import { XhPagedList } from '../src/ui/paged';
import { XhThemeProvider } from '../src/theme';

test('cached list restores measured offset without return prefetch and user drag allows pagination', async () => {
  const loader = jest.fn(async () => ({
    items: [{ id: 'a' }],
    nextCursor: '2',
  }));
  const pager = new Pager(loader);
  pager.loadMore();
  await new Promise<void>(resolve => setTimeout(resolve, 0));
  const scrollToOffset = jest
    .spyOn(FlatList.prototype, 'scrollToOffset')
    .mockImplementation(() => {});
  const element = (
    <XhThemeProvider>
      <XhPagedList
        pager={pager}
        state={pager.state}
        rememberScroll
        renderItem={() => null}
        keyOf={x => x.id}
        emptyText="empty"
      />
    </XhThemeProvider>
  );
  const create = () =>
    Renderer.create(element, { createNodeMock: () => ({ scrollToOffset }) });
  let tree!: Renderer.ReactTestRenderer;
  await act(async () => {
    tree = create();
  });
  const native = () => tree.root.findByType(FlatList);
  await act(async () => native().props.onContentSizeChange(360, 3000));
  await act(async () =>
    native().props.onScroll({ nativeEvent: { contentOffset: { y: 720 } } }),
  );
  await act(async () => tree.unmount());
  await act(async () => {
    tree = create();
  });
  await act(async () => native().props.onEndReached());
  expect(loader).toHaveBeenCalledTimes(1);
  await act(async () => native().props.onContentSizeChange(360, 3000));
  expect(scrollToOffset).toHaveBeenLastCalledWith({
    offset: 720,
    animated: false,
  });
  await act(async () => native().props.onScrollBeginDrag());
  await act(async () => native().props.onEndReached());
  expect(loader).toHaveBeenCalledTimes(2);
  await act(async () => tree.unmount());
});
