/**
 * 业务接口的错误,对照 Compose 两层:
 *  - core 的 `BizApiError.of`(core/.../biz/BizHttp.kt):按后端统一格式 `{error:{code,message,requestId}}` 解析,
 *    不是标准格式时按状态码给码和一句通用的话;断网 status 0、code NETWORK;
 *  - App 的 `BizCopy.errorText`(app/.../ui/biz/BizCopy.kt):页面上显示的话(网络、登录失效、不存在三类改写)。
 * 文案逐字照抄(全角标点),两边要一起改。
 */
export class BizError extends Error {
  constructor(
    /** HTTP 状态码;断网、桥拒绝时为 0。 */
    readonly status: number,
    /** 后端错误码(业务接口大写,如 NOT_FOUND;晃儿接口是小写);断网 NETWORK。 */
    readonly code: string,
    message: string,
    readonly requestId?: string,
  ) {
    super(message);
    this.name = 'BizError';
  }

  get unauthorized(): boolean {
    return this.status === 401;
  }

  /** 值得稍后重试(网络、限流、服务暂时不可用)。 */
  get retryable(): boolean {
    return this.status === 0 || this.status === 429 || this.status >= 500;
  }
}

export const NETWORK = 'NETWORK';
export const BAD_RESPONSE = 'BAD_RESPONSE';
export const UNKNOWN = 'UNKNOWN';

const NETWORK_MESSAGE = '网络不太好，请稍后再试';

/** 非 2xx 的响应 → BizError(同 `BizApiError.of`)。 */
export function errorOf(status: number, body: string): BizError {
  if (status === 0) {
    return new BizError(0, NETWORK, NETWORK_MESSAGE);
  }
  let err: Record<string, unknown> | null = null;
  try {
    const o = JSON.parse(body) as Record<string, unknown> | null;
    const inner = o && typeof o === 'object' ? o.error : null;
    if (inner && typeof inner === 'object') {
      err = inner as Record<string, unknown>;
    } else if (o && typeof o === 'object' && typeof o.message === 'string') {
      // 晃儿网关的旧格式 {code?, message}
      err = o;
    }
  } catch {
    err = null;
  }
  const s = (k: string): string | undefined => {
    const v = err?.[k];
    return typeof v === 'string' && v.length > 0 ? v : undefined;
  };
  const code =
    s('code') ??
    (status === 401
      ? 'UNAUTHENTICATED'
      : status === 403
      ? 'FORBIDDEN'
      : status === 404
      ? 'NOT_FOUND'
      : status === 429
      ? 'RATE_LIMITED'
      : status >= 500 && status <= 599
      ? 'DEPENDENCY_UNAVAILABLE'
      : `HTTP_${status}`);
  const message =
    s('message') ??
    (status === 401
      ? '登录已失效，请重新登录'
      : status === 404
      ? '内容不存在或已删除'
      : status === 429
      ? '操作太频繁，请稍后再试'
      : `网络不太好，请稍后再试（${status}）`);
  return new BizError(status, code, message, s('requestId'));
}

/** 2xx 但解析不了(同 BizHttp.decode 的 BAD_RESPONSE)。 */
export function badResponse(): BizError {
  return new BizError(200, BAD_RESPONSE, '服务返回的内容看不懂，请稍后再试');
}

/** 别的异常也当成接口错误(同 `Throwable.asBizError`)。 */
export function asBizError(e: unknown): BizError {
  if (e instanceof BizError) {
    return e;
  }
  const message =
    e instanceof Error && e.message.trim()
      ? e.message
      : '出了点问题，请稍后再试';
  return new BizError(0, UNKNOWN, message);
}

/** 页面上显示的话(同 `BizCopy.errorText`)。 */
export function errorText(e: unknown): string {
  const err = asBizError(e);
  switch (err.code) {
    case NETWORK:
      return '网络不通，请检查网络后重试';
    case 'UNAUTHENTICATED':
    case 'ACCESS_TOKEN_EXPIRED':
      return '登录已失效，请重新登录';
    case 'NOT_FOUND':
      return '内容不存在或已下架';
    default:
      return err.message.trim() ? err.message : '出了点问题，请稍后再试';
  }
}
