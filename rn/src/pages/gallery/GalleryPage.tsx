import React, { useMemo, useState } from 'react';
import { StyleSheet, Text, View } from 'react-native';
import source from '../../../vendor/xianhuang/SOURCE.json';
import { XhThemeProvider, useBiz } from '../../theme';
import type { ColorScheme } from '../../theme';
import { Pager } from '../../api/paging';
import type { PageState } from '../../api/paging';
import { BizError } from '../../api/errors';
import type { RouteItem, ShopItem, SpotItem, UserItem } from '../../api/models';
import {
  Avatar,
  EmptyState,
  ErrorState,
  ListRow,
  LevelBadge,
  LoadingState,
  NetImage,
  PagerFooter,
  ResultCard,
  RouteCard,
  RouteResultCard,
  SpotCard,
  TreasureShopCard,
  UserRow,
  XhActionSheet,
  XhBottomSheet,
  XhButton,
  XhCard,
  XhChip,
  XhDialog,
  XhIcon,
  XhIconButton,
  XhScreen,
  XhSectionTitle,
  XhSegmented,
  XhTabs,
  XhTag,
  toast,
  xhIconNames,
} from '../../ui';
import { miniShop } from '../discover/miniModels';

/*
 * 组件画廊(开发者选项里进):一屏画出全部公共组件,供深浅色截图验收。
 * 默认跟随宿主深浅色;顶上的「跟随 | 浅色 | 深色」可以当场切。`scheme` 属性可从宿主固定(截图时)。
 * 示例数据是写死的假数据,不调后端;网络图片故意给不存在的地址,看占位与失败态。
 */

const shop: ShopItem = {
  id: 's1',
  name: '巷子里的热干面',
  category: '小吃快餐',
  district: '江汉区',
  businessArea: '江汉路',
  address: null,
  distanceM: 850,
  avgPrice: 18,
  rating: 4.6,
  oneLiner: null,
  coverUrl: null,
  features: ['老字号', '早餐'],
  dealSummary: '双人早餐套餐 ¥26',
  note: '芝麻酱给得很足',
};

const spot: SpotItem = {
  type: 'Scenic',
  id: 'p1',
  name: '黄鹤楼',
  category: '名胜古迹',
  level: '5A',
  district: '武昌区',
  address: null,
  rating: 4.8,
  distanceM: 3200,
  coverUrl: 'https://invalid.example/cover.jpg',
  isFree: false,
};

const route: RouteItem = {
  id: 'r1',
  title: '江城一日:从户部巷到东湖绿道',
  cityName: '武汉',
  date: '2026-11-15',
  description: null,
  status: 'PUBLISHED',
  recruitmentStatus: 'OPEN',
  meetingName: null,
  maxParticipants: 8,
  memberCount: 3,
  applyDeadlineAt: null,
  requiresApproval: true,
  coverUrl: null,
  nodes: [],
  ownerId: null,
  departureAt: null,
  estimatedEndAt: null,
  requirements: null,
  publishedAt: null,
  meetingNote: null,
  costMode: 'SELF_PAY',
  pricePerPersonCents: null,
  splitStatus: null,
  formedAt: null,
  displayPrice: null,
  hostName: null,
  hostAvatarUrl: null,
  hostLevel: null,
  tags: [],
  distanceKm: null,
  memberAvatarUrls: [],
};

const user: UserItem = {
  accountId: 'u1',
  displayName: '晃友小王',
  avatarUrl: null,
  signature: '周末就想出去走走',
  level: 3,
  relation: { following: false, followedBy: true },
};

const footer = (over: Partial<PageState<number>>): PageState<number> => ({
  items: [1],
  loading: false,
  refreshing: false,
  endReached: false,
  error: null,
  total: null,
  note: null,
  ...over,
});

type Mode = 'host' | ColorScheme;

export function GalleryPage({ scheme }: { scheme?: ColorScheme }) {
  const [mode, setMode] = useState<Mode>(scheme ?? 'host');
  return (
    <XhThemeProvider scheme={mode === 'host' ? undefined : mode}>
      <Gallery mode={mode} onMode={setMode} />
    </XhThemeProvider>
  );
}

function Gallery({ mode, onMode }: { mode: Mode; onMode: (m: Mode) => void }) {
  const b = useBiz();
  const c = b.c;
  const [tab, setTab] = useState<'a' | 'b' | 'c'>('a');
  const [chip, setChip] = useState(0);
  const [sheet, setSheet] = useState(false);
  const [actions, setActions] = useState(false);
  const [dialog, setDialog] = useState<null | 'plain' | 'input'>(null);
  const [fav, setFav] = useState(false);
  const pager = useMemo(
    () => new Pager<number>(async () => ({ items: [], nextCursor: null })),
    [],
  );
  const half = { flex: 1 };
  return (
    <XhScreen
      title={`组件画廊 · ${b.isDark ? '深色' : '浅色'}`}
      testID="gallery"
    >
      <XhSegmented
        testID="gallery-scheme"
        items={[
          { value: 'host', label: '跟随设置' },
          { value: 'light', label: '浅色' },
          { value: 'dark', label: '深色' },
        ]}
        value={mode}
        onChange={onMode}
      />

      <XhSectionTitle title="按钮" />
      <View style={styles.wrap}>
        <XhButton label="主按钮" onPress={() => toast('点了主按钮')} />
        <XhButton label="次按钮" variant="secondary" onPress={() => {}} />
        <XhButton label="文字按钮" variant="text" onPress={() => {}} />
        <XhButton label="危险" variant="danger" onPress={() => {}} />
        <XhButton label="提交中" busy onPress={() => {}} />
        <XhButton label="不可用" disabled onPress={() => {}} />
        <XhButton label="关注" small onPress={() => {}} />
        <XhIconButton icon="more" label="更多" onPress={() => {}} />
        <XhIconButton icon="share" label="分享" onPress={() => {}} />
      </View>

      <XhSectionTitle title="标签 · 徽章 · 胶囊" />
      <View style={styles.wrap}>
        <XhTag label="老字号" />
        <XhTag label="中性" tone="neutral" />
        <XhTag label="已通过" tone="success" large />
        <XhTag label="待审核" tone="warning" large />
        <XhTag label="未通过" tone="danger" large />
        <LevelBadge level={3} />
      </View>
      <View style={styles.wrap}>
        {['推荐', '离我最近', '口碑最好'].map((t, i) => (
          <XhChip
            key={t}
            label={t}
            selected={chip === i}
            onPress={() => setChip(i)}
          />
        ))}
      </View>

      <XhSectionTitle title="页签 · 分段" />
      <XhTabs
        items={[
          { value: 'a', label: '宝藏店铺' },
          { value: 'b', label: '今日路线' },
          { value: 'c', label: '找晃友' },
        ]}
        value={tab}
        onChange={setTab}
        style={styles.bleed}
      />
      <XhSegmented
        items={[
          { value: 'a', label: '时间线' },
          { value: 'b', label: '重复的' },
        ]}
        value={tab === 'c' ? 'a' : tab}
        onChange={setTab}
      />

      <XhSectionTitle title="卡片 · 列表行" />
      <XhCard padding={0}>
        <ListRow
          icon="star"
          title="我的收藏"
          value="12"
          onPress={() => {}}
          divider
        />
        <ListRow
          icon="bell"
          title="消息盒子"
          subtitle="路线报名、审核结果都在这里"
          onPress={() => {}}
          divider
        />
        <ListRow icon="trash" title="退出登录" danger onPress={() => {}} />
      </XhCard>
      <XhCard padding={0}>
        <UserRow user={user} onPress={() => {}} onFollow={() => {}} />
      </XhCard>

      <View style={styles.row}>
        <TreasureShopCard
          shop={miniShop(shop)}
          onPress={() => {}}
          favorite={{ on: fav, busy: false, onPress: () => setFav(!fav) }}
          style={half}
        />
        <SpotCard spot={spot} onPress={() => {}} style={half} />
      </View>
      {/* 宝藏店铺卡边界:长店名长地址、没标签没价格、只有店名(没封面) */}
      <View style={styles.row}>
        <TreasureShopCard
          shop={{
            ...miniShop(shop),
            id: 'g-long',
            title: '蔡林记热干面(江汉路步行街旗舰店·老字号)',
            tags: ['热干面', '老地方', '热门推荐'],
            address: '江岸区江汉路步行街118号附2号门面',
            priceAmount: '1288',
          }}
          onPress={() => {}}
          style={half}
        />
        <TreasureShopCard
          shop={{
            ...miniShop(shop),
            id: 'g-bare',
            tags: [],
            priceAmount: null,
          }}
          onPress={() => {}}
          style={half}
        />
      </View>
      <View style={styles.row}>
        <TreasureShopCard
          shop={{
            id: 'g-min',
            title: '只有店名',
            coverUrl: null,
            tags: [],
            address: null,
            priceAmount: null,
            recommenders: null,
            experiencers: null,
          }}
          onPress={() => {}}
          style={half}
        />
        <View style={half} />
      </View>
      <RouteCard route={route} onPress={() => {}} />
      <View style={styles.row}>
        <ResultCard
          title="精选:武汉早餐地图"
          subtitle="12 家店"
          badge="精选"
          onPress={() => {}}
          style={half}
        />
        <ResultCard title="今天武汉晴" subtitle="12–20℃" style={half} />
      </View>
      <RouteResultCard
        title="周末东湖骑行"
        cityName="武汉"
        date={null}
        stopCount={5}
        status="DRAFT"
        onPress={() => {}}
      />

      <XhSectionTitle title="图片 · 头像" />
      <View style={styles.wrap}>
        <NetImage
          url={null}
          fallback="暂无图片"
          radius={8}
          style={styles.thumb}
        />
        <NetImage
          url="https://invalid.example/x.jpg"
          fallback="加载失败"
          radius={8}
          style={styles.thumb}
        />
        <Avatar url={null} name="晃友小王" size={44} />
        <Avatar url={null} name="" size={56} />
        {xhIconNames.slice(0, 8).map(n => (
          <XhIcon key={n} name={n} color={c.text.secondary} />
        ))}
      </View>

      <XhSectionTitle title="状态" />
      <XhCard padding={0}>
        <LoadingState style={styles.state} />
      </XhCard>
      <XhCard padding={0}>
        <EmptyState text="还没有收藏的店铺" style={styles.state} />
      </XhCard>
      <XhCard padding={0}>
        <ErrorState
          error={new BizError(0, 'NETWORK', '')}
          onRetry={() => {}}
          style={styles.state}
        />
      </XhCard>
      <XhCard padding={0}>
        <PagerFooter state={footer({ loading: true })} onRetry={() => {}} />
        <PagerFooter
          state={footer({ error: new BizError(500, 'X', 'x') })}
          onRetry={() => {}}
        />
        <PagerFooter
          state={footer({ endReached: true })}
          onRetry={() => pager.retry()}
        />
      </XhCard>

      <XhSectionTitle title="弹层" />
      <View style={styles.wrap}>
        <XhButton
          label="底部弹层"
          variant="secondary"
          onPress={() => setSheet(true)}
          testID="open-sheet"
        />
        <XhButton
          label="操作菜单"
          variant="secondary"
          onPress={() => setActions(true)}
          testID="open-actions"
        />
        <XhButton
          label="对话框"
          variant="secondary"
          onPress={() => setDialog('plain')}
          testID="open-dialog"
        />
        <XhButton
          label="带输入"
          variant="secondary"
          onPress={() => setDialog('input')}
        />
        <XhButton
          label="Toast"
          variant="secondary"
          onPress={() => toast('已收藏')}
        />
      </View>
      <Text style={b.type.hint}>{`令牌 ${source.tokenVersion} · ${(
        source.commit ?? ''
      ).slice(0, 9)}`}</Text>

      <XhBottomSheet
        open={sheet}
        onClose={() => setSheet(false)}
        title="选择城市"
      >
        {['武汉', '长沙', '成都'].map((name, i) => (
          <ListRow
            key={name}
            title={name}
            onPress={() => setSheet(false)}
            divider={i < 2}
          />
        ))}
      </XhBottomSheet>
      <XhActionSheet
        open={actions}
        onClose={() => setActions(false)}
        title="这条路线"
        actions={[
          { label: '分享', onPress: () => {} },
          { label: '举报', onPress: () => {}, description: '我们会尽快处理' },
          { label: '删除草稿', onPress: () => {}, danger: true },
        ]}
      />
      <XhDialog
        open={dialog === 'plain'}
        onClose={() => setDialog(null)}
        title="删除这份草稿？"
        message="删除后找不回来，需要时可以再让晃儿规划一条。"
        confirmLabel="删除"
        danger
        onConfirm={() => setDialog(null)}
      />
      <XhDialog
        open={dialog === 'input'}
        onClose={() => setDialog(null)}
        title="取消招募？"
        message="取消后路线不再招募，不能恢复。"
        confirmLabel="取消招募"
        cancelLabel="再想想"
        danger
        input={{
          placeholder: '取消原因（可不填）',
          maxLength: 200,
          multiline: true,
        }}
        onConfirm={() => setDialog(null)}
      />
    </XhScreen>
  );
}

const styles = StyleSheet.create({
  wrap: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
    alignItems: 'center',
  },
  row: { flexDirection: 'row', gap: 10 },
  bleed: { marginHorizontal: -16 },
  thumb: { width: 96, height: 72 },
  state: { minHeight: 120 },
});
