import React, { useCallback, useEffect, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  AppState,
  Image,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  View,
  useWindowDimensions,
} from 'react-native';
import type { ImageSourcePropType } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { bizApi, errorText, ME, useLoadable } from '../../api';
import type { Loadable, UserInfo } from '../../api';
import { host } from '../../bridge/host';
import { bizPage, nav } from '../../nav';
import {
  Avatar,
  Gradient,
  Spinner,
  XhBackButton,
  XhDialog,
  XhRefreshControl,
  toast,
} from '../../ui';
import {
  BOARDS,
  BOARD_META,
  autoSharePromptKey,
  WORK_PROMPT,
  beijingMdHm,
  beijingShort,
  bottomButton,
  campaignApi,
  clipName,
  countdownLabel,
  countdownText,
  updatedText,
  entryValue,
  formatRank,
  formatValue,
  likesNotStarted,
  membersText,
  myBar,
  needsAutoShare,
  phaseAt,
  SCHOOL_META,
  schoolBar,
  schoolMark,
} from './campaignModel';
import type {
  BoardEntry,
  BoardView,
  CampaignBoard,
  CampaignCurrent,
  CampaignTab,
  SchoolBoardView,
  SchoolEntry,
} from './campaignModel';
import { EnrollSheet } from './EnrollSheet';

/* 切好的底图(rn/assets/campaign/,1080 宽);文字和数据由代码画在上面。 */
const ART = {
  /**
   * 头图(1080×1034):上面 HERO_TOP 是伸到状态栏底下的背景,下面 842 是正文(坐标照旧);
   * 下半截是「个人榜 / 学校榜」页签,两张图只差哪个页签亮
   */
  hero: require('../../../assets/campaign/hero.webp'),
  heroSchool: require('../../../assets/campaign/hero_school.webp'),
  boardSchool: require('../../../assets/campaign/board_school.webp'),
  footer: require('../../../assets/campaign/footer.webp'),
  btn: require('../../../assets/campaign/btn_frame.webp'),
  /** 排名条上「找晃儿办事」的按钮框(设计稿 143×47) */
  btnWork: require('../../../assets/campaign/btn_work.webp'),
  ringBlue: require('../../../assets/campaign/ring_blue.webp'),
  ringPurple: require('../../../assets/campaign/ring_purple.webp'),
  ringMe: require('../../../assets/campaign/ring_me.webp'),
  board: {
    popular: require('../../../assets/campaign/board_popular.webp'),
    publish: require('../../../assets/campaign/board_publish.webp'),
    usage: require('../../../assets/campaign/board_usage.webp'),
    invite: require('../../../assets/campaign/board_invite.webp'),
  } as Record<CampaignBoard, ImageSourcePropType>,
};
/** 底图原始高度(宽都是 1080)。 */
const BOARD_H: Record<CampaignBoard, number> = {
  popular: 1459,
  publish: 1459,
  usage: 1459,
  invite: 1430,
};
const HERO_H = 842;
/** 头图正文上方伸到状态栏底下的背景高度(设计稿留 72,再向上镜像补 120,够高状态栏) */
const HERO_TOP = 192;
/** 学校榜底图和人气榜同一张框(1080×1459),标题换成「学校榜」。 */
const SCHOOL_H = 1459;
/** 页签在头图上的位置(1080 宽坐标)。 */
const TABS: { tab: CampaignTab; label: string; left: number }[] = [
  { tab: 'person', label: '个人榜', left: 140 },
  { tab: 'school', label: '学校榜', left: 550 },
];

/** 名次列表与我的排名条的位置(1080 宽坐标,照设计稿量的)。 */
const LIST = { left: 165, top: 823, width: 751, height: 451, rowH: 102 };
const BAR = { left: 70, top: 1274, width: 915, height: 102 };
/**
 * 名次列表底:自上而下由亮紫渐到灰、到底渐隐(设计稿取色),半透明透出底图。
 * 颜色按底图暗底反推,叠上去和设计稿一致。
 */
const LIST_STOPS: Array<[number, string]> = [
  [0, 'rgba(142, 16, 238, 0.92)'],
  [0.22, 'rgba(132, 51, 195, 0.90)'],
  [0.47, 'rgba(119, 75, 157, 0.82)'],
  [0.67, 'rgba(98, 75, 122, 0.72)'],
  [0.92, 'rgba(60, 54, 82, 0.40)'],
  [1, 'rgba(50, 44, 77, 0.25)'],
];
/** 双数行(05、07…)叠一层半透明白,圆角浮起(设计稿)。 */
const ROW_LIFT = 'rgba(255, 255, 255, 0.2)';
const rowBg = (i: number) => (i % 2 === 1 ? ROW_LIFT : 'transparent');
/** 排名条横向渐变:两头暗、中间亮紫(设计稿取色)。 */
const BAR_STOPS: Array<[number, string]> = [
  [0, '#19142c'],
  [0.31, '#7c40ac'],
  [0.49, '#8e0bf2'],
  [0.75, '#67448c'],
  [1, '#140430'],
];

/** 偶数行(02、04…)是圆角浮起的那条。 */
const rowRadius = (i: number, u: number) => (i % 2 === 1 ? 14 * u : 0);

const C = {
  page: '#120a2e',
  text: '#ffffff',
  sub: 'rgba(255,255,255,0.72)',
  muted: 'rgba(255,255,255,0.5)',
  row: 'rgba(140,82,255,0.55)',
  rowAlt: 'rgba(255,255,255,0.14)',
  bar: 'rgba(30,16,70,0.92)',
  accent: '#c9a2ff',
};

/**
 * AI Phone Use 大赛活动页(RN `XhCampaign`,侧栏大赛入口进来;活动开发文档第 4 节,后端 docs/huanger-campaign.md)。
 * 头图 + 倒计时 +「个人榜 / 学校榜」页签。个人榜:四张榜依次排列(领奖台前三、4–50 名可在卡片里滑、我的排名条);
 * 学校榜:一张,只有学校(学校榜梳理 v3)。底部报名按钮;下拉刷新,回前台重拉。
 * 阶段按服务器时间算,每分钟刷新倒计时。
 */
export function CampaignPage() {
  const { width } = useWindowDimensions();
  const insets = useSafeAreaInsets();
  const u = width / 1080;
  const [tick, setTick] = useState(0);
  const current = useLoadable(() => campaignApi.current(), [tick]);
  const [skew, setSkew] = useState(0);
  const [now, setNow] = useState(() => Date.now());
  const [sheet, setSheet] = useState(false);
  const [tab, setTab] = useState<CampaignTab>('person');
  const [refreshing, setRefreshing] = useState(false);
  /** 我的排名条要画自己的头像和昵称(和「我的」页共用缓存)。 */
  const meUser = useLoadable(() => bizApi.user(ME), [tick], {
    key: 'user-me',
    persist: true,
  }).value;
  const self = meUser.kind === 'ready' ? meUser.value : null;

  const cur = current.value.kind === 'ready' ? current.value.value : null;
  useEffect(() => {
    if (cur) {
      setSkew(Date.parse(cur.campaign.serverNow) - Date.now());
    }
  }, [cur]);
  /** 已报名、自动分享却关着(0.6.19 前报名的):提示一次开启,看过就记下不再提示。 */
  const [askAuto, setAskAuto] = useState(false);
  const [autoBusy, setAutoBusy] = useState(false);
  const askId = cur && needsAutoShare(cur) ? cur.campaign.id : null;
  useEffect(() => {
    if (!askId) {
      return;
    }
    let alive = true;
    const key = autoSharePromptKey(askId);
    host.readCache(key).then(seen => {
      if (alive && seen == null) {
        setAskAuto(true);
        host.writeCache(key, 'true');
      }
    });
    return () => {
      alive = false;
    };
  }, [askId]);
  const enableAuto = async () => {
    setAutoBusy(true);
    try {
      await campaignApi.enableAutoShare();
      setAskAuto(false);
      toast('已开启路书自动分享');
      setTick(x => x + 1);
    } catch (e) {
      toast(errorText(e));
    } finally {
      setAutoBusy(false);
    }
  };
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 60_000);
    const sub = AppState.addEventListener('change', s => {
      if (s === 'active') {
        setNow(Date.now());
        setTick(x => x + 1);
      }
    });
    return () => {
      clearInterval(t);
      sub.remove();
    };
  }, []);
  const serverNow = now + skew;
  const reload = useCallback(() => {
    setRefreshing(true);
    setTick(x => x + 1);
  }, []);
  useEffect(() => {
    if (current.value.kind !== 'loading') {
      setRefreshing(false);
    }
  }, [current.value.kind]);

  const phase = cur ? phaseAt(cur.campaign, serverNow) : null;
  const button = cur && phase ? bottomButton(cur, phase) : null;
  /** 「详细规则」:打开 App 内的参赛公告页(内容照公告精简版录入)。 */
  const openRules = () => nav.openRn('XhCampaignRules');

  return (
    <View
      style={[styles.page, { backgroundColor: C.page }]}
      testID="campaign-page"
    >
      <ScrollView
        refreshControl={
          <XhRefreshControl refreshing={refreshing} onRefresh={reload} />
        }
        contentContainerStyle={{ paddingBottom: insets.bottom }}
      >
        {/* 头图从屏幕顶边铺起、状态栏压在上面:图里正文上方留了 HERO_TOP 高的背景,底对齐到状态栏下沿 */}
        <View
          testID="campaign-hero"
          style={[styles.clip, { width, height: insets.top + HERO_H * u }]}
        >
          <Image
            source={tab === 'school' ? ART.heroSchool : ART.hero}
            style={[
              styles.abs,
              styles.heroArt,
              {
                top: insets.top - HERO_TOP * u,
                width,
                height: (HERO_TOP + HERO_H) * u,
              },
            ]}
            accessibilityIgnoresInvertColors
          />
          <View style={{ width, height: HERO_H * u, marginTop: insets.top }}>
            <Pressable
              testID="campaign-rules"
              accessibilityRole="link"
              accessibilityLabel="详细规则"
              onPress={openRules}
              style={[
                styles.abs,
                {
                  left: 900 * u,
                  top: 18 * u,
                  width: 140 * u,
                  height: 70 * u,
                },
              ]}
            />
            <View
              style={[
                styles.abs,
                styles.center,
                { left: 490 * u, top: 538 * u, width: 300 * u, height: 92 * u },
              ]}
            >
              <Text
                testID="campaign-countdown"
                accessibilityLabel={
                  cur ? countdownLabel(cur.campaign, serverNow) : undefined
                }
                numberOfLines={2}
                adjustsFontSizeToFit
                style={[styles.countdown, { fontSize: 30 * u * 1.15 }]}
              >
                {cur ? countdownText(cur.campaign, serverNow) : ''}
              </Text>
            </View>
            {TABS.map(x => (
              <Pressable
                key={x.tab}
                testID={`campaign-tab-${x.tab}`}
                accessibilityRole="tab"
                accessibilityLabel={x.label}
                accessibilityState={{ selected: tab === x.tab }}
                onPress={() => setTab(x.tab)}
                style={[
                  styles.abs,
                  {
                    left: x.left * u,
                    top: 690 * u,
                    width: 390 * u,
                    height: 115 * u,
                  },
                ]}
              />
            ))}
          </View>
        </View>
        {current.value.kind === 'failed' ? (
          <Retry
            text={errorText(current.value.error)}
            onPress={() => setTick(x => x + 1)}
          />
        ) : current.value.kind === 'ready' && cur == null ? (
          <Text style={styles.empty}>活动暂未开始，敬请期待</Text>
        ) : null}
        {cur && tab === 'school' ? (
          <SchoolSection
            cur={cur}
            tick={tick}
            width={width}
            serverNow={serverNow}
            onEnroll={() => setSheet(true)}
          />
        ) : null}
        {cur && tab === 'person'
          ? BOARDS.map(board => (
              <BoardSection
                key={board}
                board={board}
                cur={cur}
                tick={tick}
                width={width}
                serverNow={serverNow}
                self={self}
                onEnroll={() => setSheet(true)}
              />
            ))
          : null}
        {cur ? (
          <View style={styles.footerWrap}>
            <Text style={styles.hint} testID="campaign-update-hint">
              每 30 分钟更新，数据有延迟，以最终公示为准
            </Text>
          </View>
        ) : null}
        {button ? (
          <View style={{ width, height: 234 * u }}>
            {/* 底图上半截画死了「立即报名」:只露下半截的装饰线,按钮自己画在上面 */}
            <View
              style={[
                styles.abs,
                styles.clip,
                styles.originX,
                { top: 130 * u, width, height: 104 * u },
              ]}
            >
              <Image
                source={ART.footer}
                style={{ width, height: 234 * u, marginTop: -130 * u }}
              />
            </View>
            <Pressable
              testID="campaign-enroll-button"
              accessibilityRole="button"
              accessibilityLabel={button.label}
              accessibilityState={{ disabled: !button.enabled }}
              disabled={!button.enabled}
              onPress={() =>
                button.action === 'guide'
                  ? nav.openRn('XhCampaignGuide')
                  : setSheet(true)
              }
              style={[
                styles.abs,
                styles.center,
                !button.enabled && styles.dim,
                styles.origin,
                { left: 290 * u, width: 500 * u, height: 135 * u },
              ]}
            >
              <Image
                source={ART.btn}
                style={[
                  styles.abs,
                  styles.origin,
                  { width: 500 * u, height: 135 * u },
                ]}
              />
              <Text
                numberOfLines={1}
                adjustsFontSizeToFit
                style={[
                  styles.btnText,
                  {
                    fontSize: (button.label.length > 6 ? 34 : 56) * u,
                    paddingHorizontal: 40 * u,
                  },
                ]}
              >
                {button.label}
              </Text>
            </Pressable>
          </View>
        ) : null}
      </ScrollView>
      <View style={[styles.abs, styles.backPos, { top: insets.top + 4 }]}>
        <XhBackButton appearance="overlay" />
      </View>
      {cur ? (
        <EnrollSheet
          open={sheet}
          cur={cur}
          onClose={() => setSheet(false)}
          onEnrolled={() => {
            setSheet(false);
            toast('报名成功');
            setTick(x => x + 1);
          }}
        />
      ) : null}
      <XhDialog
        open={askAuto}
        onClose={() => setAskAuto(false)}
        title="开启路书自动分享"
        message="参赛需要开着路书自动分享：办成的任务生成路书后自动分享到路书广场，成绩才会计入榜单。现在开启吗？"
        confirmLabel="开启"
        cancelLabel="以后再说"
        busy={autoBusy}
        onConfirm={enableAuto}
        testID="campaign-auto-share"
      />
    </View>
  );
}

function Retry({ text, onPress }: { text: string; onPress: () => void }) {
  return (
    <Pressable
      testID="campaign-retry"
      accessibilityRole="button"
      onPress={onPress}
      style={styles.retry}
    >
      <Text style={styles.retryText}>{text}</Text>
      <Text style={styles.retryText}>加载失败，点击重试</Text>
    </Pressable>
  );
}

/** 一张榜:标题底图上画领奖台前三、4–50 名列表、我的排名条。 */
function BoardSection({
  board,
  cur,
  tick,
  width,
  serverNow,
  self,
  onEnroll,
}: {
  board: CampaignBoard;
  cur: CampaignCurrent;
  tick: number;
  width: number;
  serverNow: number;
  self: UserInfo | null;
  onEnroll: () => void;
}) {
  const u = width / 1080;
  const [retry, setRetry] = useState(0);
  const id = cur.campaign.id;
  const data: Loadable<BoardView> = useLoadable(
    () => campaignApi.board(id, board),
    [id, board, tick, retry],
  ).value;
  const meta = BOARD_META[board];
  const phase = phaseAt(cur.campaign, serverNow);
  const view = data.kind === 'ready' ? data.value : null;
  /** 开赛前按报名先后排(后端给);老后端没有就照旧在点赞开始前空着 */
  const preStart = view?.preStart === true;
  const notStarted =
    !preStart &&
    board === 'popular' &&
    likesNotStarted(cur.campaign, serverNow);
  const top = notStarted ? [] : view?.top ?? [];
  const podium = [
    top.find(e => e.rank === 1),
    top.find(e => e.rank === 2),
    top.find(e => e.rank === 3),
  ];
  const rest = top.filter(e => e.rank > 3);
  const bar = view
    ? myBar(board, view.me, cur, phase, serverNow, preStart)
    : null;
  const work = () =>
    board === 'invite'
      ? host.memberAction('Account')
      : nav.askHuanger(WORK_PROMPT);

  return (
    <View
      testID={`campaign-board-${board}`}
      style={{ width, height: BOARD_H[board] * u }}
    >
      <Image
        source={ART.board[board]}
        accessibilityLabel={meta.title}
        style={[
          styles.abs,
          styles.origin,
          { width, height: BOARD_H[board] * u },
        ]}
      />
      {/* 领奖台:第二、第一、第三(位置照底图) */}
      <Podium
        u={u}
        cx={280}
        cy={440}
        d={118}
        textTop={600}
        w={220}
        e={podium[1]}
        unit={meta.unit}
      />
      <Podium
        u={u}
        cx={545}
        cy={385}
        d={140}
        textTop={600}
        w={250}
        e={podium[0]}
        unit={meta.unit}
      />
      <Podium
        u={u}
        cx={812}
        cy={440}
        d={118}
        textTop={600}
        w={220}
        e={podium[2]}
        unit={meta.unit}
      />
      {/* 名次列表 4–50 */}
      <View
        style={[
          styles.abs,
          styles.listBox,
          {
            left: LIST.left * u,
            top: LIST.top * u,
            width: LIST.width * u,
            height: LIST.height * u,
            borderTopLeftRadius: 16 * u,
            borderTopRightRadius: 16 * u,
          },
        ]}
      >
        <Gradient stops={LIST_STOPS} />
        {data.kind === 'loading' ? (
          <View style={[styles.fill, styles.center]}>
            <Spinner />
          </View>
        ) : data.kind === 'failed' ? (
          <Pressable
            testID={`campaign-board-${board}-retry`}
            accessibilityRole="button"
            onPress={() => setRetry(x => x + 1)}
            style={[styles.fill, styles.center]}
          >
            <Text style={styles.retryText}>加载失败，点击重试</Text>
          </Pressable>
        ) : notStarted ? (
          <View style={[styles.fill, styles.center]}>
            <Text style={styles.retryText}>
              {`${beijingMdHm(cur.campaign.likeStartAt)} 开始统计点赞`}
            </Text>
          </View>
        ) : (
          <AutoRoll
            testID={`campaign-board-${board}-list`}
            u={u}
            items={rest}
            keyOf={e => e.accountId}
            render={(e, i) => <Row e={e} u={u} i={i} unit={meta.unit} />}
          />
        )}
      </View>
      {/* 我的排名条 */}
      {bar ? (
        <View
          testID={`campaign-board-${board}-me`}
          style={[
            styles.abs,
            styles.row,
            {
              left: BAR.left * u,
              top: BAR.top * u,
              width: BAR.width * u,
              height: BAR.height * u,
              borderRadius: 12 * u,
              paddingLeft: 55 * u,
              paddingRight: 83 * u,
            },
          ]}
        >
          <Gradient horizontal stops={BAR_STOPS} style={styles.clipRound} />
          <Text
            numberOfLines={1}
            adjustsFontSizeToFit
            style={[
              styles.rank,
              styles.barRank,
              { width: 80 * u, fontSize: 26 * u },
            ]}
          >
            {bar.rank}
          </Text>
          <View style={[styles.center, { width: 90 * u, height: 92 * u }]}>
            {self ? (
              <View style={[styles.abs, styles.center, styles.fill]}>
                <Avatar
                  testID={`campaign-board-${board}-me-avatar`}
                  url={self.avatarUrl}
                  name={self.displayName}
                  seed={self.accountId}
                  size={54 * u}
                />
              </View>
            ) : null}
            <Image
              source={ART.ringMe}
              style={{ width: 90 * u, height: 92 * u }}
            />
          </View>
          <View
            style={[styles.grow, { marginLeft: 35 * u, marginRight: 16 * u }]}
          >
            {self ? (
              <Text
                testID={`campaign-board-${board}-me-name`}
                numberOfLines={1}
                style={[styles.barName, { fontSize: 24 * u }]}
              >
                {clipName(self.displayName)}
              </Text>
            ) : null}
            <Text
              numberOfLines={2}
              style={[styles.barLine, { fontSize: 24 * u }]}
            >
              {bar.text}
            </Text>
          </View>
          {bar.action ? (
            <Pressable
              testID={`campaign-board-${board}-action`}
              accessibilityRole="button"
              onPress={bar.action === 'enroll' ? onEnroll : work}
              style={[styles.center, { width: 143 * u, height: 47 * u }]}
            >
              <Image
                source={ART.btnWork}
                style={[
                  styles.abs,
                  styles.origin,
                  { width: 143 * u, height: 47 * u },
                ]}
              />
              <Text style={[styles.barBtnText, { fontSize: 21 * u }]}>
                {bar.action === 'enroll' ? '立即报名' : '找晃儿办事'}
              </Text>
            </Pressable>
          ) : null}
        </View>
      ) : null}
      {view?.updatedAt ? (
        <Text
          style={[
            styles.abs,
            styles.updated,
            styles.originX,
            { width, top: 1388 * u, fontSize: 22 * u },
          ]}
        >
          {updatedText({ final: view.final, updatedAt: view.updatedAt }, phase)}
        </Text>
      ) : null}
    </View>
  );
}

/** 学校榜:领奖台前三、4–50 名、我的学校。只有学校,点了不跳转。 */
function SchoolSection({
  cur,
  tick,
  width,
  serverNow,
  onEnroll,
}: {
  cur: CampaignCurrent;
  tick: number;
  width: number;
  serverNow: number;
  onEnroll: () => void;
}) {
  const u = width / 1080;
  const [retry, setRetry] = useState(0);
  const id = cur.campaign.id;
  const data: Loadable<SchoolBoardView> = useLoadable(
    () => campaignApi.schoolBoard(id),
    [id, tick, retry],
  ).value;
  const phase = phaseAt(cur.campaign, serverNow);
  const notStarted = likesNotStarted(cur.campaign, serverNow);
  const view = data.kind === 'ready' ? data.value : null;
  const top = notStarted ? [] : view?.top ?? [];
  const at = (r: number) => top.find(e => e.rank === r);
  const rest = top.filter(e => e.rank > 3);
  const bar = view ? schoolBar(view.me, cur, phase, serverNow) : null;
  const unit = SCHOOL_META.unit;

  return (
    <View
      testID="campaign-board-school"
      style={{ width, height: SCHOOL_H * u }}
    >
      <Image
        source={ART.boardSchool}
        accessibilityLabel={SCHOOL_META.title}
        style={[styles.abs, styles.origin, { width, height: SCHOOL_H * u }]}
      />
      <SchoolPodium
        u={u}
        cx={280}
        cy={440}
        d={118}
        w={220}
        e={at(2)}
        unit={unit}
      />
      <SchoolPodium
        u={u}
        cx={545}
        cy={385}
        d={140}
        w={250}
        e={at(1)}
        unit={unit}
      />
      <SchoolPodium
        u={u}
        cx={812}
        cy={440}
        d={118}
        w={220}
        e={at(3)}
        unit={unit}
      />
      <View
        style={[
          styles.abs,
          styles.listBox,
          {
            left: LIST.left * u,
            top: LIST.top * u,
            width: LIST.width * u,
            height: LIST.height * u,
            borderTopLeftRadius: 16 * u,
            borderTopRightRadius: 16 * u,
          },
        ]}
      >
        <Gradient stops={LIST_STOPS} />
        {data.kind === 'loading' ? (
          <View style={[styles.fill, styles.center]}>
            <Spinner />
          </View>
        ) : data.kind === 'failed' ? (
          <Pressable
            testID="campaign-board-school-retry"
            accessibilityRole="button"
            onPress={() => setRetry(x => x + 1)}
            style={[styles.fill, styles.center]}
          >
            <Text style={styles.retryText}>加载失败，点击重试</Text>
          </Pressable>
        ) : notStarted ? (
          <View style={[styles.fill, styles.center]}>
            <Text style={styles.retryText}>
              {`${beijingMdHm(cur.campaign.likeStartAt)} 开始统计点赞`}
            </Text>
            <Text style={[styles.retryText, styles.gapTop]}>
              学校得分 = 本校所有参赛同学所有路书的点赞之和
            </Text>
          </View>
        ) : (
          <AutoRoll
            testID="campaign-board-school-list"
            u={u}
            items={rest}
            keyOf={e => e.schoolId}
            render={(e, i) => <SchoolRow e={e} u={u} i={i} unit={unit} />}
          />
        )}
      </View>
      {bar ? (
        <View
          testID="campaign-board-school-me"
          style={[
            styles.abs,
            styles.row,
            {
              left: BAR.left * u,
              top: BAR.top * u,
              width: BAR.width * u,
              height: BAR.height * u,
              borderRadius: 12 * u,
              paddingLeft: 55 * u,
              paddingRight: 83 * u,
            },
          ]}
        >
          <Gradient horizontal stops={BAR_STOPS} style={styles.clipRound} />
          <Text
            numberOfLines={1}
            adjustsFontSizeToFit
            style={[
              styles.rank,
              styles.barRank,
              { width: 80 * u, fontSize: 26 * u },
            ]}
          >
            {bar.rank}
          </Text>
          <SchoolBadge
            u={u}
            size={90}
            name={view?.me.schoolName ?? ''}
            ring={ART.ringMe}
          />
          <Text
            numberOfLines={2}
            style={[
              styles.barText,
              { fontSize: 24 * u, marginLeft: 35 * u, marginRight: 16 * u },
            ]}
          >
            {bar.text}
          </Text>
          {bar.action ? (
            <Pressable
              testID="campaign-board-school-action"
              accessibilityRole="button"
              onPress={
                bar.action === 'enroll'
                  ? onEnroll
                  : () => nav.askHuanger(WORK_PROMPT)
              }
              style={[styles.center, { width: 143 * u, height: 47 * u }]}
            >
              <Image
                source={ART.btnWork}
                style={[
                  styles.abs,
                  styles.origin,
                  { width: 143 * u, height: 47 * u },
                ]}
              />
              <Text style={[styles.barBtnText, { fontSize: 21 * u }]}>
                {bar.action === 'enroll' ? '立即报名' : '找晃儿办事'}
              </Text>
            </Pressable>
          ) : null}
        </View>
      ) : null}
      {view?.updatedAt ? (
        <Text
          style={[
            styles.abs,
            styles.updated,
            styles.originX,
            { width, top: 1388 * u, fontSize: 22 * u },
          ]}
        >
          {updatedText({ final: view.final, updatedAt: view.updatedAt }, phase)}
        </Text>
      ) : null}
    </View>
  );
}

/** 学校图标:学校库没有校徽,用学校名第一个字;列表里外面套一圈和个人榜一样的框。 */
function SchoolBadge({
  u,
  size,
  name,
  ring,
}: {
  u: number;
  size: number;
  name: string;
  ring?: ImageSourcePropType;
}) {
  const inner = ring ? size * 0.58 : size;
  return (
    <View style={[styles.center, { width: size * u, height: size * u }]}>
      <View
        style={[
          styles.abs,
          styles.center,
          styles.badge,
          {
            width: inner * u,
            height: inner * u,
            borderRadius: (inner / 2) * u,
          },
        ]}
      >
        <Text style={[styles.badgeText, { fontSize: inner * 0.5 * u }]}>
          {schoolMark(name)}
        </Text>
      </View>
      {ring ? (
        <Image source={ring} style={{ width: size * u, height: size * u }} />
      ) : null}
    </View>
  );
}

function SchoolPodium({
  u,
  cx,
  cy,
  d,
  w,
  e,
  unit,
}: {
  u: number;
  cx: number;
  cy: number;
  d: number;
  w: number;
  e: SchoolEntry | undefined;
  unit: string;
}) {
  const fs = 24 * u;
  return (
    <>
      {e ? (
        <View
          style={[
            styles.abs,
            { left: (cx - d / 2) * u, top: (cy - d / 2) * u },
          ]}
        >
          <SchoolBadge u={u} size={d} name={e.schoolName} />
        </View>
      ) : null}
      <View
        testID={e ? `school-podium-${e.rank}` : undefined}
        style={[
          styles.abs,
          styles.podiumText,
          { left: (cx - w / 2) * u, top: 600 * u, width: w * u },
        ]}
      >
        {e ? (
          <>
            <Text
              numberOfLines={2}
              adjustsFontSizeToFit
              style={[styles.name, { fontSize: fs }]}
            >
              {e.schoolName}
            </Text>
            <Text style={[styles.item, { fontSize: fs * 0.85 }]}>
              {membersText(e.members)}
            </Text>
            <Text style={[styles.value, { fontSize: fs, marginTop: 10 * u }]}>
              {`${formatValue(e.value)}${unit}`}
            </Text>
          </>
        ) : (
          <Text style={[styles.name, { fontSize: fs, marginTop: 30 * u }]}>
            虚位以待
          </Text>
        )}
      </View>
    </>
  );
}

function SchoolRow({
  e,
  u,
  i,
  unit,
}: {
  e: SchoolEntry;
  u: number;
  i: number;
  unit: string;
}) {
  const fs = 24 * u;
  return (
    <View
      testID={`campaign-school-row-${e.rank}`}
      style={[
        styles.row,
        {
          height: LIST.rowH * u,
          backgroundColor: rowBg(i),
          borderRadius: rowRadius(i, u),
          paddingLeft: 20 * u,
          paddingRight: 76 * u,
        },
      ]}
    >
      <Text style={[styles.rank, styles.left, { width: 40 * u, fontSize: fs }]}>
        {formatRank(e.rank)}
      </Text>
      <View style={{ marginLeft: 20 * u }}>
        <SchoolBadge
          u={u}
          size={88}
          name={e.schoolName}
          ring={i % 4 < 2 ? ART.ringBlue : ART.ringPurple}
        />
      </View>
      <View style={[styles.grow, { marginLeft: 41 * u }]}>
        <Text
          numberOfLines={1}
          style={[styles.name, styles.left, { fontSize: fs }]}
        >
          {e.schoolName}
        </Text>
        <Text
          numberOfLines={1}
          style={[styles.item, styles.left, { fontSize: fs * 0.8 }]}
        >
          {membersText(e.members)}
        </Text>
      </View>
      <Text
        style={[
          styles.value,
          styles.right,
          { fontSize: fs, minWidth: 100 * u },
        ]}
      >
        {`${formatValue(e.value)}${unit}`}
      </Text>
    </View>
  );
}

/** 名次列表一屏放得下几行;超过就自动轮播。 */
const ROLL_VISIBLE = Math.floor(LIST.height / LIST.rowH);
/** 每隔多久往上滚一行;手指拖过后停多久再接着滚。 */
const ROLL_EVERY_MS = 2500;
const ROLL_RESUME_MS = 4000;

/**
 * 4–50 名列表。放得下就静止(末尾「暂无更多」);放不下就每 2.5 秒往上滚一行、首尾相接循环:
 * 一个循环 = 名单一遍(行数为单数时两遍,让隔行底纹也对上),后面再接一屏,
 * 滚过一个循环就无动画跳回同一画面。手指能拖,拖时暂停、松手 4 秒后接着滚;
 * 系统开了「减弱动态效果」不自动滚。
 */
function AutoRoll<T>({
  u,
  items,
  keyOf,
  render,
  testID,
}: {
  u: number;
  items: T[];
  keyOf: (e: T) => string;
  render: (e: T, i: number) => React.ReactElement;
  testID?: string;
}) {
  const ref = useRef<ScrollView>(null);
  const offset = useRef(0);
  const pausedUntil = useRef(0);
  const [reduceMotion, setReduceMotion] = useState(false);
  const rowH = LIST.rowH * u;
  const n = items.length;
  const loop = n > ROLL_VISIBLE;
  /** 一个循环几行:隔行底纹两行一周期,单数名单要两遍才首尾对得上 */
  const cycle = n % 2 === 0 ? n : 2 * n;
  const loopH = cycle * rowH;
  const total = loop ? cycle + ROLL_VISIBLE : n;

  useEffect(() => {
    let alive = true;
    AccessibilityInfo.isReduceMotionEnabled?.()
      .then(v => alive && setReduceMotion(v))
      .catch(() => {});
    const sub = AccessibilityInfo.addEventListener?.(
      'reduceMotionChanged',
      setReduceMotion,
    );
    return () => {
      alive = false;
      sub?.remove();
    };
  }, []);

  // 换了一批数据(刷新、切榜)从头开始
  useEffect(() => {
    offset.current = 0;
    ref.current?.scrollTo({ y: 0, animated: false });
  }, [n, rowH]);

  useEffect(() => {
    if (!loop || reduceMotion) {
      return;
    }
    let jump: ReturnType<typeof setTimeout> | undefined;
    const timer = setInterval(() => {
      if (Date.now() < pausedUntil.current) {
        return;
      }
      const next = (Math.round(offset.current / rowH) + 1) * rowH;
      ref.current?.scrollTo({ y: next, animated: true });
      offset.current = next;
      if (next >= loopH) {
        // 第二遍的开头和第一遍开头长得一样,滚到了就悄悄跳回去
        jump = setTimeout(() => {
          offset.current = next - loopH;
          ref.current?.scrollTo({ y: offset.current, animated: false });
        }, 600);
      }
    }, ROLL_EVERY_MS);
    return () => {
      clearInterval(timer);
      if (jump) {
        clearTimeout(jump);
      }
    };
  }, [loop, reduceMotion, rowH, loopH]);

  const hold = () => {
    pausedUntil.current = Number.POSITIVE_INFINITY;
  };
  const release = (y: number) => {
    // 手动拖进第二遍也折回第一遍,下次接着循环
    offset.current = loop && y >= loopH ? y - loopH : y;
    if (offset.current !== y) {
      ref.current?.scrollTo({ y: offset.current, animated: false });
    }
    pausedUntil.current = Date.now() + ROLL_RESUME_MS;
  };

  return (
    <ScrollView
      ref={ref}
      testID={testID}
      nestedScrollEnabled
      showsVerticalScrollIndicator={false}
      style={styles.fill}
      onScrollBeginDrag={hold}
      onScrollEndDrag={e => release(e.nativeEvent.contentOffset.y)}
      onMomentumScrollEnd={e => release(e.nativeEvent.contentOffset.y)}
    >
      {Array.from({ length: total }, (_, k) => {
        const e = items[k % n] as T;
        return (
          <React.Fragment key={`${keyOf(e)}~${Math.floor(k / n)}`}>
            {render(e, k)}
          </React.Fragment>
        );
      })}
      {loop ? null : (
        <Text style={[styles.more, { paddingVertical: 24 * u }]}>暂无更多</Text>
      )}
    </ScrollView>
  );
}

function Podium({
  u,
  cx,
  cy,
  d,
  textTop,
  w,
  e,
  unit,
}: {
  u: number;
  cx: number;
  cy: number;
  d: number;
  textTop: number;
  w: number;
  e: BoardEntry | undefined;
  unit: string;
}) {
  const fs = 24 * u;
  return (
    <>
      {e ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={e.nickname}
          onPress={() => nav.open(bizPage.user(e.accountId))}
          style={[
            styles.abs,
            {
              left: (cx - d / 2) * u,
              top: (cy - d / 2) * u,
              width: d * u,
              height: d * u,
            },
          ]}
        >
          <Avatar
            url={e.avatarUrl}
            name={e.nickname}
            seed={e.accountId}
            size={d * u}
          />
        </Pressable>
      ) : null}
      <View
        testID={e ? `podium-${e.rank}` : undefined}
        style={[
          styles.abs,
          styles.podiumText,
          { left: (cx - w / 2) * u, top: textTop * u, width: w * u },
        ]}
      >
        {e ? (
          <>
            <Text numberOfLines={1} style={[styles.name, { fontSize: fs }]}>
              {e.schoolName}
            </Text>
            <Text numberOfLines={1} style={[styles.name, { fontSize: fs }]}>
              {clipName(e.nickname)}
            </Text>
            <Text
              numberOfLines={1}
              adjustsFontSizeToFit
              style={[
                styles.value,
                {
                  fontSize: e.enrolledAt != null ? fs * 0.8 : fs,
                  marginTop: 10 * u,
                },
              ]}
            >
              {entryValue(e, unit)}
            </Text>
          </>
        ) : (
          <Text style={[styles.name, { fontSize: fs, marginTop: 30 * u }]}>
            虚位以待
          </Text>
        )}
      </View>
    </>
  );
}

function Row({
  e,
  u,
  i,
  unit,
}: {
  e: BoardEntry;
  u: number;
  i: number;
  unit: string;
}) {
  const ring = i % 4 < 2 ? ART.ringBlue : ART.ringPurple;
  const fs = 24 * u;
  return (
    <Pressable
      testID={`campaign-row-${e.rank}`}
      accessibilityRole="button"
      onPress={() => nav.open(bizPage.user(e.accountId))}
      style={[
        styles.row,
        {
          height: LIST.rowH * u,
          backgroundColor: rowBg(i),
          borderRadius: rowRadius(i, u),
          paddingLeft: 20 * u,
          paddingRight: 76 * u,
        },
      ]}
    >
      <Text style={[styles.rank, styles.left, { width: 40 * u, fontSize: fs }]}>
        {formatRank(e.rank)}
      </Text>
      <View
        style={[
          styles.center,
          { width: 88 * u, height: 90 * u, marginLeft: 20 * u },
        ]}
      >
        <View style={[styles.abs, styles.center, styles.fill]}>
          <Avatar
            url={e.avatarUrl}
            name={e.nickname}
            seed={e.accountId}
            size={52 * u}
          />
        </View>
        <Image source={ring} style={{ width: 88 * u, height: 90 * u }} />
      </View>
      <View style={[styles.grow, { marginLeft: 41 * u }]}>
        <Text
          numberOfLines={1}
          style={[styles.name, styles.left, { fontSize: fs }]}
        >
          {e.schoolName}
        </Text>
        <Text
          numberOfLines={1}
          style={[styles.name, styles.left, { fontSize: fs }]}
        >
          {clipName(e.nickname)}
        </Text>
      </View>
      <Text
        numberOfLines={2}
        style={[
          styles.value,
          styles.right,
          {
            fontSize: e.enrolledAt != null ? fs * 0.8 : fs,
            minWidth: 100 * u,
          },
        ]}
      >
        {e.enrolledAt != null
          ? `${beijingShort(e.enrolledAt)}\n报名`
          : `${formatValue(e.value)}${unit}`}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  heroArt: { left: 0 },
  page: { flex: 1 },
  listBox: { overflow: 'hidden' },
  clipRound: { borderRadius: 12, overflow: 'hidden' },
  clip: { overflow: 'hidden' },
  origin: { left: 0, top: 0 },
  originX: { left: 0 },
  right: { textAlign: 'right' },
  dim: { opacity: 0.55 },
  backPos: { left: 12 },
  abs: { position: 'absolute' },
  fill: { flex: 1 },
  grow: { flex: 1 },
  center: { alignItems: 'center', justifyContent: 'center' },
  row: { flexDirection: 'row', alignItems: 'center' },
  left: { textAlign: 'left' },
  countdown: { color: C.text, fontWeight: '700' },
  empty: { color: C.sub, textAlign: 'center', paddingVertical: 48 },
  retry: { alignItems: 'center', paddingVertical: 32, gap: 6 },
  retryText: { color: C.sub, fontSize: 14, textAlign: 'center' },
  podiumText: { alignItems: 'center' },
  name: { color: C.text, fontWeight: '600', textAlign: 'center' },
  item: { color: C.accent, textAlign: 'center' },
  value: { color: C.text, fontWeight: '700' },
  rank: { color: C.text, fontWeight: '700' },
  more: { color: C.muted, textAlign: 'center', fontSize: 13 },
  barText: { flex: 1, color: C.text, fontWeight: '600' },
  barName: { color: C.text, fontWeight: '700' },
  barLine: { color: C.text, fontWeight: '600' },
  barRank: { textAlign: 'center' },
  barBtnText: { color: C.text, fontWeight: '700' },
  updated: { color: C.muted, textAlign: 'center' },
  footerWrap: { paddingVertical: 8 },
  hint: { color: C.muted, fontSize: 12, textAlign: 'center' },
  btnText: { color: C.text, fontWeight: '900', letterSpacing: 2 },
  badge: { backgroundColor: '#5b2bd6', borderWidth: 2, borderColor: '#d5b8ff' },
  badgeText: { color: C.text, fontWeight: '900' },
  gapTop: { marginTop: 8 },
});
