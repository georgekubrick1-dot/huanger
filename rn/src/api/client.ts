/**
 * 业务接口的请求客户端。所有请求经原生桥 `host.request`(App 的业务 HTTP:带访问令牌、401 串行刷新后重发一次、带设备头),
 * 页面不拿令牌、不拼主机名;路径接在后端根地址后面(`/v1/...`、`/account/...`),和 core 的 `BizApi` 同一套路径。
 * 失败一律抛 {@link BizError},页面显示用 `errorText(e)`。
 */
import { host } from '../bridge/host';
import { BizError, asBizError, badResponse, errorOf } from './errors';

export type Query = Record<
  string,
  string | number | boolean | null | undefined
>;

export type SendOptions = {
  /** 幂等键:报名、发布、开私聊、投稿每次点击生成一次({@link newIdempotencyKey}),网络重试用同一个。 */
  idempotencyKey?: string;
  /** 其余页面自带的头;桥只收 `X-Invoke-Mode`(见 rn/src/native/NativeXhHost.ts)。 */
  headers?: Record<string, string>;
};

/** 列表默认一页条数(同 core `Pager.DEFAULT_LIMIT`)。 */
export const DEFAULT_LIMIT = 20;
/** 后端单页上限。 */
export const MAX_LIMIT = 50;

export const IDEMPOTENCY_HEADER = 'Idempotency-Key';

/** 路径里的一段(id 等):百分号编码,空格写 %20(同 BizApi.seg)。 */
export function seg(s: string): string {
  return encodeURIComponent(s);
}

/** 条数夹到 1..50。 */
export function lim(limit: number = DEFAULT_LIMIT): number {
  return Math.min(MAX_LIMIT, Math.max(1, Math.floor(limit)));
}

/** 拼查询串;值为 null / undefined / 空字符串的参数不发。 */
export function withQuery(path: string, query?: Query): string {
  if (!query) {
    return path;
  }
  const parts = Object.entries(query)
    .filter(([, v]) => v !== null && v !== undefined && v !== '')
    .map(
      ([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`,
    );
  if (parts.length === 0) {
    return path;
  }
  return path + (path.includes('?') ? '&' : '?') + parts.join('&');
}

/** 幂等键(UUID v4 形状)。 */
export function newIdempotencyKey(): string {
  const hex = '0123456789abcdef';
  let s = '';
  for (let i = 0; i < 32; i++) {
    let n = Math.floor(Math.random() * 16);
    if (i === 12) {
      n = 4;
    } else if (i === 16) {
      n = 8 + (n % 4);
    }
    s += hex[n];
  }
  return `${s.slice(0, 8)}-${s.slice(8, 12)}-${s.slice(12, 16)}-${s.slice(
    16,
    20,
  )}-${s.slice(20)}`;
}

async function raw(
  method: string,
  path: string,
  body: unknown,
  opts?: SendOptions,
): Promise<string> {
  const headers: Record<string, string> = { ...(opts?.headers ?? {}) };
  if (opts?.idempotencyKey) {
    headers[IDEMPOTENCY_HEADER] = opts.idempotencyKey;
  }
  let res;
  try {
    // 和 BizHttp.sendJson 一样:POST/PUT/PATCH 没有体时发 {}
    const b =
      body === undefined && method !== 'GET' && method !== 'DELETE' ? {} : body;
    res = await host.request(method, path, b, headers);
  } catch (e) {
    // 桥拒绝(路径或请求头不合规)、原生异常
    const err = asBizError(e);
    throw new BizError(0, 'BAD_REQUEST', err.message);
  }
  if (res.status < 200 || res.status > 299) {
    throw errorOf(res.status, res.body);
  }
  return res.body;
}

function decode<T>(body: string): T {
  try {
    return JSON.parse(body.trim() ? body : '{}') as T;
  } catch {
    throw badResponse();
  }
}

export const api = {
  /** GET 并解析 JSON。 */
  async get<T>(path: string, query?: Query): Promise<T> {
    return decode<T>(await raw('GET', withQuery(path, query), undefined));
  },
  /** 发 JSON(对象、数组或不给)并解析返回的 JSON。 */
  async send<T>(
    method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
    path: string,
    body?: unknown,
    opts?: SendOptions,
  ): Promise<T> {
    return decode<T>(await raw(method, path, body, opts));
  },
  /** 不要响应体(204 或不关心)。 */
  async call(
    method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
    path: string,
    body?: unknown,
    opts?: SendOptions,
  ): Promise<void> {
    await raw(method, path, body, opts);
  },
};

export type Api = typeof api;
