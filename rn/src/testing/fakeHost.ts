/** 单测用的假宿主:记录调用、可手动推事件。只在 jest 里用(jest.setup.js 把 NativeXhHost 换成它)。 */
import type {
  ApiResponse,
  HostConfig,
  HostLocation,
  Points,
  PickedVideo,
  Session,
  TipSpotResult,
} from '../native/NativeXhHost';

type Listener<T> = (v: T) => void;

function emitter<T>() {
  const ls = new Set<Listener<T>>();
  const on = (l: Listener<T>) => {
    ls.add(l);
    return { remove: () => ls.delete(l) };
  };
  return { on, emit: (v: T) => ls.forEach(l => l(v)), size: () => ls.size };
}

export const fakeState = {
  scheme: 'light',
  session: {
    signedIn: true,
    accountId: 'a1',
    phoneMasked: '138****0000',
  } as Session,
  points: {
    remaining: 820,
    daily: 1000,
    usedToday: 180,
    isMember: false,
    memberUntil: null,
  } as Points | null,
  /** getLocation 的结果;null 表示没权限或定不到。 */
  location: null as HostLocation | null,
  /** pickImage / takePhoto 依次给出的结果:地址、null(取消)或 Error(读不出)。用完了为 null。 */
  picks: [] as Array<string | null | Error>,
  /** getTipSpot 的结果。 */
  tipSpot: null as TipSpotResult | null,
  /** pickVideo 依次给出的结果。 */
  videoPicks: [] as Array<PickedVideo | null | Error>,
  /** getDeliveredReminders 返回的 JSON 文本。 */
  reminders: '[]',
  /** readCache / writeCache 的本机缓存:`<accountId>/<key>` → JSON 文本。 */
  cache: new Map<string, string>(),
  /**
   * 安排的桥方法(getPlans、setScheduleEnabled……)都转到这里:参数是方法名和参数,返回整份安排的 JSON 文本,
   * 抛错即 reject。默认是空的安排。
   */
  planCall: defaultPlanCall as (method: string, args: unknown[]) => string,
  responses: new Map<string, ApiResponse>(),
  handlers: new Map<string, () => ApiResponse>(),
  calls: [] as Array<[string, ...unknown[]]>,
};

function defaultPlanCall(): string {
  return JSON.stringify({ exact: true, schedules: [], agenda: [], labels: {} });
}

const plan =
  (name: string) =>
  async (...args: unknown[]): Promise<string> => {
    fakeState.calls.push([name, ...args]);
    return fakeState.planCall(name, args);
  };

const plansChange = emitter<string>();

const scheme = emitter<string>();
const session = emitter<Session>();
const points = emitter<Points>();
const conversations = emitter<string>();

export const fakeEvents = {
  scheme,
  session,
  points,
  conversations,
  plansChange,
};

const config: HostConfig = {
  apiRoot: 'https://api.example.test',
  huangerApi: 'https://api.example.test/v1/huanger',
  appVersion: '0.0.0-test',
  buildType: 'debug',
  packageName: 'xianhuang.mobile',
  overallLevelLabel: '总等级',
};

const record =
  (name: string) =>
  (...args: unknown[]) => {
    fakeState.calls.push([name, ...args]);
  };

/**
 * 按 `方法 路径` 找预设的响应(路径含查询串);也可以给一个函数,按调用次数返回不同响应(测分页、重试)。
 * 没预设的回 404。
 */
function respond(method: string, path: string): ApiResponse {
  const key = `${method} ${path}`;
  const fn = fakeState.handlers.get(key);
  if (fn) {
    return fn();
  }
  return (
    fakeState.responses.get(key) ?? {
      status: 404,
      body: '{"error":{"code":"NOT_FOUND","message":"没有这个接口"}}',
    }
  );
}

export const fakeNative = {
  __esModule: true,
  default: {
    getConfig: () => config,
    getColorScheme: () => fakeState.scheme,
    getSession: () => fakeState.session,
    getAccessToken: async () => (fakeState.session.signedIn ? 'token' : null),
    getPoints: async () => fakeState.points,
    request: async (method: string, path: string, body: string | null) => {
      fakeState.calls.push(['request', method, path, body]);
      return respond(method, path);
    },
    requestWithHeaders: async (
      method: string,
      path: string,
      body: string | null,
      headersJson: string,
    ) => {
      fakeState.calls.push(['request', method, path, body, headersJson]);
      return respond(method, path);
    },
    /** 图片请求按 `IMAGE 路径` 找预设响应。 */
    requestImage: async (path: string) => {
      fakeState.calls.push(['requestImage', path]);
      return respond('IMAGE', path);
    },
    /** 个人封面本地缓存:测试里不落盘,返回 null 让页面直接加载原图。 */
    cacheProfileCover: async (url: string) => {
      fakeState.calls.push(['cacheProfileCover', url]);
      return null;
    },
    getLocation: async () => {
      fakeState.calls.push(['getLocation']);
      return fakeState.location;
    },
    pickImage: async () => {
      fakeState.calls.push(['pickImage']);
      const next = fakeState.picks.shift();
      if (next instanceof Error) {
        throw next;
      }
      return next ?? null;
    },
    /** 拍照和选图共用 picks 队列。 */
    takePhoto: async () => {
      fakeState.calls.push(['takePhoto']);
      const next = fakeState.picks.shift();
      if (next instanceof Error) {
        throw next;
      }
      return next ?? null;
    },
    /** 上传按 `UPLOAD <用途>` 找预设响应;没预设时回 `{"mediaId":"m-<序号>"}`。 */
    uploadImage: async (uri: string, purpose: string) => {
      fakeState.calls.push(['uploadImage', uri, purpose]);
      const key = `UPLOAD ${purpose}`;
      if (fakeState.handlers.has(key) || fakeState.responses.has(key)) {
        return respond('UPLOAD', purpose);
      }
      const n = fakeState.calls.filter(c => c[0] === 'uploadImage').length;
      return { status: 200, body: JSON.stringify({ mediaId: `m-${n}` }) };
    },
    getTipSpot: async () => {
      fakeState.calls.push(['getTipSpot']);
      return fakeState.tipSpot;
    },
    pickVideo: async () => {
      fakeState.calls.push(['pickVideo']);
      const next = fakeState.videoPicks.shift();
      if (next instanceof Error) {
        throw next;
      }
      return next ?? null;
    },
    /** 分片上传按 `PART <片号>` 找预设响应;没预设时回 200。 */
    uploadVideoPart: async (
      handle: string,
      partNumber: number,
      partSize: number,
      url: string,
    ) => {
      fakeState.calls.push([
        'uploadVideoPart',
        handle,
        partNumber,
        partSize,
        url,
      ]);
      const key = `PART ${partNumber}`;
      if (fakeState.handlers.has(key) || fakeState.responses.has(key)) {
        return respond('PART', String(partNumber));
      }
      return { status: 200, body: '' };
    },
    memberAction: record('memberAction'),
    openPage: record('openPage'),
    openRnPage: record('openRnPage'),
    goBack: record('goBack'),
    openHuanger: record('openHuanger'),
    askHuanger: record('askHuanger'),
    sendToHuanger: record('sendToHuanger'),
    openConversation: record('openConversation'),
    openConversationAt: record('openConversationAt'),
    openSettings: record('openSettings'),
    openExternal: record('openExternal'),
    toast: record('toast'),
    refreshUnread: record('refreshUnread'),
    getPlans: plan('getPlans'),
    setScheduleEnabled: plan('setScheduleEnabled'),
    runScheduleNow: plan('runScheduleNow'),
    removeSchedule: plan('removeSchedule'),
    removeScheduleGroup: plan('removeScheduleGroup'),
    previewScheduleTime: plan('previewScheduleTime'),
    rescheduleSchedule: plan('rescheduleSchedule'),
    markAgendaDone: plan('markAgendaDone'),
    removeAgenda: plan('removeAgenda'),
    openExactAlarmSettings: record('openExactAlarmSettings'),
    setPlanView: record('setPlanView'),
    chatCardEvent: record('chatCardEvent'),
    onPlansChange: plansChange.on,
    getDeliveredReminders: async () => fakeState.reminders,
    readCache: async (key: string) => {
      const id = fakeState.session.accountId;
      return id ? fakeState.cache.get(`${id}/${key}`) ?? null : null;
    },
    writeCache: async (key: string, json: string) => {
      const id = fakeState.session.accountId;
      if (!id) {
        return false;
      }
      fakeState.cache.set(`${id}/${key}`, json);
      return true;
    },
    onColorSchemeChange: scheme.on,
    onSessionChange: session.on,
    onPointsChange: points.on,
    onConversationsChange: conversations.on,
  },
};

export function resetFakeHost() {
  fakeState.scheme = 'light';
  fakeState.session = {
    signedIn: true,
    accountId: 'a1',
    phoneMasked: '138****0000',
  };
  fakeState.points = {
    remaining: 820,
    daily: 1000,
    usedToday: 180,
    isMember: false,
    memberUntil: null,
  };
  fakeState.location = null;
  fakeState.picks = [];
  fakeState.tipSpot = null;
  fakeState.videoPicks = [];
  fakeState.reminders = '[]';
  fakeState.cache.clear();
  fakeState.planCall = defaultPlanCall;
  fakeState.responses.clear();
  fakeState.handlers.clear();
  fakeState.calls.length = 0;
  // 页面的内存缓存(上次取到的样子)也清掉,各条测试互不影响
  require('../api/loadCache').clearLoadCache();
}
