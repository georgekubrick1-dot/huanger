/**
 * 业务页的 API 层:请求客户端、错误与文案、分页、数据模型、全部业务接口。页面只从这里 import。
 * 用法见 docs/dev/rn.md「API 客户端」。
 */
export {
  api,
  seg,
  lim,
  withQuery,
  newIdempotencyKey,
  DEFAULT_LIMIT,
  MAX_LIMIT,
} from './client';
export type { Query, SendOptions } from './client';
export { BizError, errorOf, errorText, asBizError, NETWORK } from './errors';
export {
  Pager,
  emptyPageState,
  initialLoading,
  initialError,
  isEmpty,
  loading,
  ready,
  failed,
  settle,
} from './paging';
export type { Page, PageState, PageLoader, Loadable } from './paging';
export { usePager, usePagerState, useLoadable } from './hooks';
export { bizApi, ME, MAP_MIN, MAP_MAX } from './bizApi';
export type { BizApi } from './bizApi';
export * from './models';
