/**
 * 晃儿宿主桥(TurboModule `XhHost`)的合同。安卓实现在 app/src/main/java/ai/xianhuang/agent/rn/XhHostModule.kt,
 * 由 codegen 从本文件生成 Java 基类 `NativeXhHostSpec`。改这里的签名必须同步改 Kotlin 实现并重新构建 APK;
 * 已发布 App 里的 JS bundle 与原生同版本打包,不存在新 JS 配旧原生的情况(不走远程热更新)。
 *
 * 业务页不要直接 import 本文件,用 src/bridge/host.ts 的封装。
 */
import type { CodegenTypes, TurboModule } from 'react-native';
import { TurboModuleRegistry } from 'react-native';

export type HostConfig = {
  /** 后端根地址(与 -PhuangerApi 一致),如 https://api.example.com。 */
  apiRoot: string;
  /** 晃儿接口前缀:根地址 + /v1/huanger。 */
  huangerApi: string;
  appVersion: string;
  /** debug / perf / release。 */
  buildType: string;
  packageName: string;
  /** 「总等级」按 App 语言的写法(安卓 levelup_total),读屏念等级徽章用;0.7.1 起有。 */
  overallLevelLabel: string;
};

export type Session = {
  signedIn: boolean;
  accountId: string | null;
  /** 打码后的手机号,如 138****0000。 */
  phoneMasked: string | null;
};

export type Points = {
  remaining: number;
  daily: number;
  usedToday: number;
  isMember: boolean;
  /** 高级会员到期时刻(毫秒);不是会员为 null。 */
  memberUntil: number | null;
};

export type ApiResponse = {
  status: number;
  body: string;
};

/** 手机此刻的位置(WGS-84 经纬度,同 Compose `BizPages.location()`)。 */
export type HostLocation = {
  gcjLat?: number;
  gcjLng?: number;
  lat: number;
  lng: number;
};

/** 投稿位置(GCJ-02,带地址;同 Compose `TipSpot`)。 */
export type TipSpotResult = {
  lat: number;
  lng: number;
  address: string | null;
};

/** pickVideo 的结果。 */
export type PickedVideo = {
  handle: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  /** 本机读到的时长(只作显示,真实时长以后端 ffprobe 为准)。 */
  durationMs: number | null;
  thumbnail: string | null;
};

export interface Spec extends TurboModule {
  getConfig(): HostConfig;
  recordUiAction(event: string): void;
  /** 'light' | 'dark':跟随设置里的外观(跟随系统 / 浅色 / 深色)。 */
  getColorScheme(): string;
  getSession(): Session;
  /** 当前访问令牌;forceRefresh 为真时先刷新一次(上一个被拒了)。没登录为 null。 */
  getAccessToken(forceRefresh: boolean): Promise<string | null>;
  /** 点数与会员;refresh 为真时先从后端取一次。没登录为 null。 */
  getPoints(refresh: boolean): Promise<Points | null>;
  /**
   * 经 App 的业务 HTTP 客户端调后端(自动带令牌、401 时刷新、带设备头)。path 以 / 开头,接在 apiRoot 后面;
   * body 为 JSON 文本或 null。网络失败时 status 为 0。
   */
  request(
    method: string,
    path: string,
    body: string | null,
  ): Promise<ApiResponse>;
  /**
   * 同 request,另带几个页面自己的请求头(JSON 对象文本)。只收 `Idempotency-Key`(报名、发布、开私聊、投稿的幂等键)
   * 和 `X-Invoke-Mode`(业务工具调用方式);令牌、设备头仍由 App 带,写了别的头整次请求被拒。
   */
  requestWithHeaders(
    method: string,
    path: string,
    body: string | null,
    headersJson: string,
  ): Promise<ApiResponse>;
  /**
   * GET 一张图片(路线静态地图 `/v1/routes/:id/map/image`),同样经业务 HTTP 带令牌、401 刷新、带设备头。
   * 2xx 且是图片时 body 是 `data:image/png;base64,…`(超过 4 MB 或不是图片时 status 照旧、body 为空串);
   * 非 2xx 时 body 是后端的错误 JSON;网络失败 status 为 0。path 的规矩同 request。
   */
  requestImage(path: string): Promise<ApiResponse>;
  /**
   * 定一次位(系统定位,同 Compose 发现页「离我最近」用的 `BizPages.location()`):没给权限时弹系统授权框;
   * 拒绝、定位总开关关着、一时定不到都为 null。
   */
  getLocation(): Promise<HostLocation | null>;
  /**
   * 选一张图(系统照片选择器,不要权限),压成 JPEG(长边 ≤1600)存进 App 缓存,返回 `file://` 地址;取消为 null,
   * 读不出 reject(message「读不出这张图片」)。同 Compose `rememberImagePicker`。
   */
  pickImage(): Promise<string | null>;
  /**
   * 系统相机拍一张(不要相机权限),同 pickImage 压成 JPEG 存进 App 缓存,返回 `file://` 地址;取消为 null,
   * 没有相机 reject「没有可用的相机」,读不出 reject「读不出这张图片」。
   */
  takePhoto(): Promise<string | null>;
  /**
   * 把 pickImage 给的图传到后端(申请凭证、直传、确认,同 core `BizApi.media.uploadImage`),结果同 request:
   * 成功 status 200、body `{"mediaId":"…"}`;后端拒绝时是它的状态码和错误 JSON;网络失败 status 0。
   * purpose 只收 `AVATAR`(头像)、`PROFILE_COVER`(主页封面)、`SHOP_TIP_IMAGE`(投稿图片)、`PERSONA_FACE`(AI 形象自拍),uri 只认 pickImage 给的,否则 reject。
   */
  uploadImage(uri: string, purpose: string): Promise<ApiResponse>;
  /** 投稿位置:GCJ-02 经纬度加地址(同 Compose `BizPages.tipSpot()`);没权限、定不到为 null。 */
  getTipSpot(): Promise<TipSpotResult | null>;
  /**
   * 干饭雷达选一个视频(系统照片选择器,只看视频);取消为 null,读不出 reject「读不出这个视频」。原片不复制,
   * 给的是宿主记下的句柄 `video:<uuid>`(只在本次进程有效),thumbnail 是缓存里的封面 `file://`(可能为 null)。
   */
  pickVideo(): Promise<PickedVideo | null>;
  /**
   * 按句柄读原片第 partNumber 片(大小 partSize)PUT 到后端签好的 OSS 地址(只收 https,不带令牌和 Content-Type)。
   * 结果 `{status, body}`;本机读不出 status -1,网络失败 status 0;句柄、地址不合规 reject。
   */
  uploadVideoPart(
    handle: string,
    partNumber: number,
    partSize: number,
    url: string,
  ): Promise<ApiResponse>;
  /** 会员中心「推荐行动」(`SubmitTip` 进情报站、`ShareRoutebook` 进路书页、`AskHuanger` 回晃儿),同 Compose 会员中心。 */
  memberAction(action: string): void;

  /** 打开一张业务页(BizPage 的编码,如 "membership"、"user|<id>"、"route|<id>")。 */
  openPage(page: string): void;
  /** 在业务页栈上压一张 RN 页(component 为 src/pages/registry.ts 里注册的名字)。 */
  openRnPage(component: string, propsJson: string): void;
  /** 返回上一页;已经是第一页时退出业务页。 */
  goBack(): void;
  /** 回到晃儿对话页。 */
  openHuanger(): void;
  /** 回到晃儿对话页,把这句话填进输入框(不自动发;输入框里已经写了别的就不覆盖)。 */
  askHuanger(text: string): void;
  /** 回到晃儿对话页,替用户直接发出这句话(同对话路线卡的「发布」);发不出时退回填进输入框。 */
  sendToHuanger(text: string): void;
  /** 回到对话页并打开某个对话。 */
  openConversation(conversationId: string): void;
  /**
   * 回到对话页打开某个对话,并滚到 focus(定位串,见 `src/nav/focus.ts`)指的那条消息闪烁几下;
   * 找不到那条时只打开对话、停在末尾(0.6.17)。
   */
  openConversationAt(conversationId: string, focus: string): void;
  /** 打开设置页(Compose)。 */
  openSettings(): void;
  /** 用系统浏览器或对应 App 打开外链(http/https 或 App 链接)。 */
  openExternal(url: string): void;
  toast(message: string): void;
  /**
   * 让宿主重拉未读数(私聊 + 「晃儿通知」),底栏晃友 Tab 的点跟着变:晃儿通知标已读后、进出晃友页时调。
   * 只是通知一声,不等结果。
   */
  refreshUnread(): void;
  /**
   * 本机晃儿定时提醒已送达的记录(晃友页「晃儿提醒」和消息盒子合在一起显示),JSON 数组文本:
   * `[{triggerId, threadId, text, atMs}]`。只含固定提醒(有提醒文字的),同 Compose `ReminderFeed.local`。
   */
  getDeliveredReminders(): Promise<string>;
  /**
   * 本机列表缓存(先显示上次的、后台取新的;宿主 `RnCache`):按当前登录账号分,没登录、没有、读不出为 null。
   * key 只收小写字母、数字、`-`(≤40 个)。
   */
  readCache(key: string): Promise<string | null>;
  /** 写缓存(JSON 文本,≤256KB);写成功为 true,key 不合规、没登录、太大为 false。退出登录时宿主整个删掉。 */
  writeCache(key: string, json: string): Promise<boolean>;
  /** 个人封面:优先返回本账号磁盘缓存的 file URI,首次下载并缓存;失败为 null。 */
  cacheProfileCover(url: string): Promise<string | null>;

  /*
   * 安排(本机):定时任务(TriggerRuntime 的账本)和晃儿记下的事(agenda.json),读写都走 App 现有的 Kotlin 逻辑
   * (RnPlans),JS 不碰存储、不重写调度。每个方法都 resolve 改完后的整份安排(JSON 文本,形状见
   * src/pages/plan/types.ts 的 PlansSnapshot);失败 reject,message 是给用户看的那句(code `bad_time` / `plans_failed`)。
   */
  /** 整份安排:准时闹钟权限、定时任务(文字已按 App 语言算好)、记下的事、界面文字。 */
  getPlans(): Promise<string>;
  /** 开关:暂停或恢复一条定时任务。 */
  setScheduleEnabled(id: string, enabled: boolean): Promise<string>;
  /** 立即执行一次(不改下次时间);还在执行、已删时 reject。 */
  runScheduleNow(id: string): Promise<string>;
  removeSchedule(id: string): Promise<string>;
  /** 整组删除(同组的几条定时任务,如外卖跟进的查单 + 问反馈)。 */
  removeScheduleGroup(group: string): Promise<string>;
  /** 改时间的预览:`{valid, times: string[]}`(以后的有效本地时间 `yyyy-MM-dd HH:mm` 时给接下来 3 次)。 */
  previewScheduleTime(id: string, value: string): Promise<string>;
  /** 改下次时间(本地时间 `yyyy-MM-dd HH:mm`);不是以后的有效时间时 reject `bad_time`。 */
  rescheduleSchedule(id: string, value: string): Promise<string>;
  /** 记下的事标记完成。 */
  markAgendaDone(id: string): Promise<string>;
  removeAgenda(id: string): Promise<string>;
  /** 打开系统「闹钟和提醒」授权页(安卓 12 起)。 */
  openExactAlarmSettings(): void;
  /** 安排页顶上切到了 'Timeline'(时间线)或 'Repeating'(重复的):宿主记下,回到安排页、进程重建后照旧。 */
  setPlanView(view: string): void;

  /** 嵌入聊天卡片：height 是内容 dp 高度，open 交给该卡的 Compose 导航回调，publish 是路线卡的「发布到闲晃找搭子」。 */
  chatCardEvent(token: string, event: string, value: number): void;

  readonly onColorSchemeChange: CodegenTypes.EventEmitter<string>;
  readonly onSessionChange: CodegenTypes.EventEmitter<Session>;
  readonly onPointsChange: CodegenTypes.EventEmitter<Points>;
  /** 私聊会话有变化(新消息、已读、重连补齐;载荷是会话 id,整体刷新时为空串),晃友页据此重拉会话列表。 */
  readonly onConversationsChange: CodegenTypes.EventEmitter<string>;
  /** 晃儿在对话里记下、改了安排里的事(plan_add 等),安排页据此重读(载荷为空串)。 */
  readonly onPlansChange: CodegenTypes.EventEmitter<string>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('XhHost');
