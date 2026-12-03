/**
 * 业务页用的宿主桥封装:同步取配置、会话、深浅色,异步取令牌、点数、调后端,导航与外链,事件订阅。
 * 页面一律从这里拿,不直接用 NativeXhHost(测试里整个替换本模块即可)。
 */
import NativeXhHost from '../native/NativeXhHost';
import type {
  ApiResponse,
  HostConfig,
  HostLocation,
  Points,
  PickedVideo,
  Session,
  TipSpotResult,
} from '../native/NativeXhHost';

export type {
  ApiResponse,
  HostConfig,
  HostLocation,
  PickedVideo,
  Points,
  Session,
  TipSpotResult,
};
/** 能经桥上传的图片用途(同 core `MediaPurpose` 的这两个)。 */
export type UploadPurpose =
  | 'AVATAR'
  | 'PROFILE_COVER'
  | 'SHOP_TIP_IMAGE'
  | 'PERSONA_FACE';
export type ColorScheme = 'light' | 'dark';

export type UiAction =
  | 'action.rn.tip_resubmit'
  | 'action.rn.tip_view_resubmission'
  | 'action.rn.tip_refresh'
  | 'action.rn.tip_submit'
  | 'action.rn.tip_locate'
  | 'action.rn.profile_retry'
  | 'action.rn.route_more'
  | 'action.rn.route_toggle_panel'
  | 'action.rn.route_share'
  | 'action.rn.route_favorite'
  | 'action.rn.route_open_stop'
  | 'action.rn.route_message_owner'
  | 'action.rn.route_copy'
  | 'action.rn.route_open_delete'
  | 'action.rn.route_apply'
  | 'action.rn.route_withdraw'
  | 'action.rn.route_publish'
  | 'action.rn.route_manage'
  | 'action.rn.route_leave';

export function trackedPress<T extends unknown[]>(
  event: UiAction,
  action: (...args: T) => void,
) {
  return (...args: T): void => {
    recordUiAction(event);
    action(...args);
  };
}

export function recordUiAction(event: UiAction): void {
  try {
    NativeXhHost.recordUiAction(event);
  } catch {
    // Best effort: analytics must not interrupt the button action.
  }
}

export type Subscription = { remove(): void };

export function toScheme(value: string | null | undefined): ColorScheme {
  return value === 'dark' ? 'dark' : 'light';
}

export const host = {
  chatCardEvent: (
    token: string,
    event: 'height' | 'open' | 'publish',
    value: number,
  ): void => NativeXhHost.chatCardEvent(token, event, value),
  config: (): HostConfig => NativeXhHost.getConfig(),
  colorScheme: (): ColorScheme => toScheme(NativeXhHost.getColorScheme()),
  session: (): Session => NativeXhHost.getSession(),
  accessToken: (forceRefresh = false): Promise<string | null> =>
    NativeXhHost.getAccessToken(forceRefresh),
  points: (refresh = false): Promise<Points | null> =>
    NativeXhHost.getPoints(refresh),
  request: (
    method: string,
    path: string,
    body?: unknown,
    headers?: Record<string, string>,
  ): Promise<ApiResponse> => {
    const json = body === undefined ? null : JSON.stringify(body);
    return headers && Object.keys(headers).length > 0
      ? NativeXhHost.requestWithHeaders(
          method,
          path,
          json,
          JSON.stringify(headers),
        )
      : NativeXhHost.request(method, path, json);
  },
  /** 个人封面:本账号本地文件优先,缓存失败交给页面加载原图。 */
  cacheProfileCover: (url: string): Promise<string | null> =>
    NativeXhHost.cacheProfileCover(url).catch(() => null),
  /** GET 一张图片;2xx 时 body 是 data URI(见 NativeXhHost.requestImage)。 */
  requestImage: (path: string): Promise<ApiResponse> =>
    NativeXhHost.requestImage(path),
  /** 定一次位;没权限、定不到为 null(不抛错)。 */
  location: (): Promise<HostLocation | null> =>
    NativeXhHost.getLocation().catch(() => null),
  /** 选一张图(压好的 JPEG,`file://`);取消为 null;读不出抛错(message 是给用户看的那句)。 */
  pickImage: (): Promise<string | null> => NativeXhHost.pickImage(),
  /** 系统相机拍一张;结果同 pickImage(没有相机抛错,message 直接给用户看)。 */
  takePhoto: (): Promise<string | null> => NativeXhHost.takePhoto(),
  /** 上传 pickImage 给的图;结果同 request(成功 body 是 `{"mediaId"}`)。页面用 pages/me/upload.ts 的 uploadPicked。 */
  uploadImage: (uri: string, purpose: UploadPurpose): Promise<ApiResponse> =>
    NativeXhHost.uploadImage(uri, purpose),
  /** 投稿位置(GCJ-02 加地址);没权限、定不到为 null(不抛错)。 */
  tipSpot: (): Promise<TipSpotResult | null> =>
    NativeXhHost.getTipSpot().catch(() => null),
  /** 干饭雷达选视频;取消为 null;读不出抛错(message 给用户看)。 */
  pickVideo: (): Promise<PickedVideo | null> => NativeXhHost.pickVideo(),
  /** 传一片视频到签名地址;结果同 request(本机读不出 status -1)。页面用 pages/membership/tipVideoUpload.ts。 */
  uploadVideoPart: (
    handle: string,
    partNumber: number,
    partSize: number,
    url: string,
  ): Promise<ApiResponse> =>
    NativeXhHost.uploadVideoPart(handle, partNumber, partSize, url),
  /** 会员中心「推荐行动」交给宿主(进情报站、进路书页、回晃儿);`Account` 打开「账号与会员」(活动页:邀请码、登录手机号)。 */
  memberAction: (
    action: 'SubmitTip' | 'ShareRoutebook' | 'AskHuanger' | 'Account',
  ): void => NativeXhHost.memberAction(action),

  openPage: (page: string): void => NativeXhHost.openPage(page),
  openRnPage: (component: string, props: object = {}): void =>
    NativeXhHost.openRnPage(component, JSON.stringify(props)),
  goBack: (): void => NativeXhHost.goBack(),
  openHuanger: (): void => NativeXhHost.openHuanger(),
  askHuanger: (text: string): void => NativeXhHost.askHuanger(text),
  sendToHuanger: (text: string): void => NativeXhHost.sendToHuanger(text),
  openConversation: (id: string): void => NativeXhHost.openConversation(id),
  openConversationAt: (id: string, focus: string): void =>
    NativeXhHost.openConversationAt(id, focus),
  openSettings: (): void => NativeXhHost.openSettings(),
  openExternal: (url: string): void => NativeXhHost.openExternal(url),
  toast: (message: string): void => NativeXhHost.toast(message),
  /** 让宿主重拉未读数(底栏晃友 Tab 的点:私聊 + 晃儿通知)。 */
  refreshUnread: (): void => NativeXhHost.refreshUnread(),
  /** 本机已送达的晃儿提醒;取不到、格式不对时为空列表(消息盒子照样显示)。 */
  deliveredReminders: async (): Promise<DeliveredReminder[]> => {
    try {
      return parseReminders(await NativeXhHost.getDeliveredReminders());
    } catch {
      return [];
    }
  },
  /** 本机列表缓存(按当前账号分);没有、读不出时为 null。 */
  readCache: async (key: string): Promise<string | null> => {
    try {
      return (await NativeXhHost.readCache(key)) ?? null;
    } catch {
      return null;
    }
  },
  /** 写本机列表缓存;失败不报(只是缓存)。 */
  writeCache: async (key: string, json: string): Promise<void> => {
    try {
      await NativeXhHost.writeCache(key, json);
    } catch {
      // 只是缓存
    }
  },

  onColorScheme: (cb: (scheme: ColorScheme) => void): Subscription =>
    NativeXhHost.onColorSchemeChange(v => cb(toScheme(v))),
  onSession: (cb: (s: Session) => void): Subscription =>
    NativeXhHost.onSessionChange(cb),
  onPoints: (cb: (p: Points) => void): Subscription =>
    NativeXhHost.onPointsChange(cb),
  /** 私聊会话有变化(载荷是会话 id,整体刷新时为空串)。 */
  onConversations: (cb: (conversationId: string) => void): Subscription =>
    NativeXhHost.onConversationsChange(cb),
};

/** 本机一条已送达的晃儿提醒(同 Compose `ReminderRow.Local`)。 */
export type DeliveredReminder = {
  triggerId: string;
  /** 定这条提醒的对话,点开回到这里;空串表示原对话已删,点开去安排页。 */
  threadId: string;
  text: string;
  atMs: number;
  /** 建这条提醒的那一轮(点开定位到那条消息用);旧记录没有。 */
  originRun?: string;
};

/** 解析桥给的 JSON;缺字段的条目丢掉。 */
export function parseReminders(json: string): DeliveredReminder[] {
  const v: unknown = JSON.parse(json || '[]');
  if (!Array.isArray(v)) {
    return [];
  }
  return v.flatMap((o: Record<string, unknown>) =>
    o &&
    typeof o.triggerId === 'string' &&
    typeof o.threadId === 'string' &&
    typeof o.text === 'string' &&
    typeof o.atMs === 'number'
      ? [
          {
            triggerId: o.triggerId,
            threadId: o.threadId,
            text: o.text,
            atMs: o.atMs,
            ...(typeof o.originRun === 'string'
              ? { originRun: o.originRun }
              : {}),
          },
        ]
      : [],
  );
}

/**
 * 安排(本机的定时任务与晃儿记下的事):每个方法 resolve 改完后的整份安排的 JSON 文本(形状见 src/pages/plan/types.ts),
 * 失败 reject,message 是给用户看的那句。读写、调度全在 App 的 Kotlin 里(RnPlans),这里只转一道。
 */
export const hostPlans = {
  get: (): Promise<string> => NativeXhHost.getPlans(),
  setEnabled: (id: string, enabled: boolean): Promise<string> =>
    NativeXhHost.setScheduleEnabled(id, enabled),
  runNow: (id: string): Promise<string> => NativeXhHost.runScheduleNow(id),
  remove: (id: string): Promise<string> => NativeXhHost.removeSchedule(id),
  removeGroup: (group: string): Promise<string> =>
    NativeXhHost.removeScheduleGroup(group),
  preview: (id: string, value: string): Promise<string> =>
    NativeXhHost.previewScheduleTime(id, value),
  reschedule: (id: string, value: string): Promise<string> =>
    NativeXhHost.rescheduleSchedule(id, value),
  markAgendaDone: (id: string): Promise<string> =>
    NativeXhHost.markAgendaDone(id),
  removeAgenda: (id: string): Promise<string> => NativeXhHost.removeAgenda(id),
  openAlarmSettings: (): void => NativeXhHost.openExactAlarmSettings(),
  /** 报宿主:顶上切到了 'Timeline' / 'Repeating'。 */
  setView: (view: string): void => NativeXhHost.setPlanView(view),
  /** 对话里晃儿记下、改了安排里的事。 */
  onChange: (cb: () => void): Subscription =>
    NativeXhHost.onPlansChange(() => cb()),
};

export type Host = typeof host;

/* 调后端请用 src/api(api / bizApi):鉴权、错误映射成和 Compose 同样的文案、分页都在那里。 */
