import React, { useEffect, useMemo, useState } from 'react';
import { host } from '../../bridge/host';
import { DefaultAvatar } from '../../ui/media';
import { Image, Pressable, StyleSheet, Text, View } from 'react-native';
import Svg, {
  Defs,
  LinearGradient,
  Path,
  Rect,
  Stop,
  SvgXml,
} from 'react-native-svg';
import {
  AvatarAction,
  FormRow,
  Medal,
  MenuRow,
  NavigationButton,
} from '../../../vendor/xianhuang/design-rn/src';
import type {
  EditRowProps,
  FormRowProps,
  MedalId,
  MenuRowProps,
} from '../../../vendor/xianhuang/design-rn/src';
import { artwork } from '../../../vendor/xianhuang/design-rn/src/generated/assets';
import { medalArtwork as MEDAL_IDS } from '../../../vendor/xianhuang/design-rn/src/generated/medals';
import type { FeaturedBadge, MembershipInfo } from '../../api';
import { DECORATIVE_FONT } from '../../fonts';
import { count } from '../../biz/copy';
import { levelLabel } from '../../biz/levelLabel';
import { useBiz } from '../../theme';
import type { Biz } from '../../theme';
import { MedalImage } from '../../ui';
import {
  artLevel,
  medalAssetPath,
  medalSmallAssetPath,
  shownTrack,
} from '../../biz/membership';

/*
 * 个人页三张(我的 XhMe、用户主页 XhUser、编辑资料 XhEditProfile)共用的 Figma 定稿件。
 * 定稿:Figma DQraXcxb3jE2SSWiaMJLzy「个人信息」(本人主页 4018:2686、他人视角 1895:9510、编辑资料 983:2624),
 * 375 宽 = dp。有组件的一律用设计库 @xianhuang/design-rn(vendor/xianhuang/design-rn,见 docs/dev/rn.md):
 * NavigationButton、AvatarAction、EditRow、FormRow、MenuRow、Tag、Medal。设计库只有浅色(颜色写死、不收 style),
 * 深色下行组件换成这里的「深色替身」:同一份原稿图标(vendored artwork)换成 semantic 颜色、几何照组件源码。
 */

/** 定稿尺寸(dp)。 */
export const FIG = {
  cover: 345,
  coverFade: 100,
  waveTop: 308,
  avatarRing: 79.5,
  avatar: 70,
  avatarLeft: 17,
  avatarTop: 186.5,
  nameLeft: 106.5,
  nameTop: 203.5,
  badgesTop: 232,
  countsTop: 283,
  actionTop: 278,
  inset: 16,
  contentTop: 351,
} as const;

/** 个人主页深色定稿原值;仅作用于个人页,不改全站 semantic。 */
export const PROFILE_DARK = {
  page: '#232323',
  ink: '#E5E5E5',
  tagPaper: '#404040',
  /** 个性标签字色,照 Figma「组件/基础/标签 Tag」深色;ProfileTag 内同值 */
  tagInk: '#C0C0C0',
  routeBadge: '#4B3329',
  coverPillBorder: '#FB8149',
} as const;

/** 编辑资料页深色定稿(设计稿「编辑资料 · 深色」取色):只给编辑资料页用,不动「我的」/用户主页。 */
export const EDIT_DARK = {
  /** 没传封面时的封面底色,比页面亮一档,和页面之间不画线 */
  cover: '#404040',
  /** 卡片比页面更深,不描边,行间不画分隔线 */
  card: '#181717',
  /** 完整度进度条底槽 */
  track: '#4B3329',
  /** 次要文字、箭头、没填的取值(未设置/未填写/占位) */
  sub: '#C0C0C0',
} as const;

/** 页面颜色:深浅色分别照个人主页定稿,其余辅助色沿用 semantic。 */
export function look(b: Biz) {
  const c = b.c;
  const dark = b.isDark;
  return {
    dark,
    page: dark ? PROFILE_DARK.page : '#FAF6F0',
    ink: dark ? PROFILE_DARK.ink : '#232323',
    body: dark ? PROFILE_DARK.ink : '#404040',
    muted: dark ? c.text.muted : '#909090',
    divider: dark ? c.border.subtle : 'rgba(229,229,229,0.6)',
    card: dark ? c.surface.default : '#FFFFFF',
    cardBorder: dark ? c.border.subtle : 'rgba(229,229,229,0.35)',
    waveBack: dark ? c.surface.neutral : '#E5E5E5',
    brand: c.brand.primary,
    send: dark ? c.brand.primarySoft : '#FB8149',
    /** 等级徽章胶囊上的字:胶囊透明只留描边,字跟着底色走(浅色 #656565 原值,深色次要文字色)。 */
    paperInk: dark ? c.text.secondary : '#656565',
    onPhoto: '#FFFFFF',
  };
}
export type Look = ReturnType<typeof look>;

// ---------- 原稿图标(深色替身、页面装饰用) ----------

const RECOLOR = ['#232323', '#404040', '#656565', '#555555'];

/** 设计库原稿 SVG;深色下把墨色线条换成 [ink]。只读 vendored artwork,不改设计库。 */
export function DesignIcon({
  name,
  size,
  ink,
}: {
  name: keyof typeof artwork;
  size: number;
  ink?: string;
}) {
  const item = artwork[name];
  const xml = useMemo(() => {
    if (item.kind !== 'svg') {
      return '';
    }
    let x: string = item.xml;
    if (ink) {
      for (const k of RECOLOR) {
        x = x.split(k).join(ink);
      }
    }
    return x;
  }, [item, ink]);
  if (item.kind !== 'svg') {
    return (
      <Image
        fadeDuration={0}
        source={item.source}
        style={{ width: size, height: size }}
        resizeMode="contain"
      />
    );
  }
  return <SvgXml xml={xml} width={size} height={size} />;
}

function Chevron({ color }: { color: string }) {
  return (
    <Svg width={5} height={10} viewBox="0 0 5 10">
      <Path
        d="M0.6 0.8 L4.3 5 L0.6 9.2"
        stroke={color}
        strokeWidth={1}
        fill="none"
        strokeLinecap="round"
      />
    </Svg>
  );
}

// ---------- 行组件:浅色用设计库,深色用替身 ----------

export function XEditRow(
  p: EditRowProps & { testID?: string; children?: React.ReactNode },
) {
  const b = useBiz();
  const L = look(b);
  const { testID } = p;
  // 设计库 EditRow 右侧固定画「+」,产品要求去掉,所以深浅色都走本地替身(浅色图标保持原色)。
  // 图标放进和 XMenuRow 同宽的 28 图标栏、和标题上对齐,标题与菜单文字同一条竖线。
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={p.hint ? `${p.title}，${p.hint}` : p.title}
      onPress={() => p.onPress?.({ id: p.id })}
      style={s.editRow}
    >
      <View style={s.editHead}>
        <View style={s.editIcon}>
          <DesignIcon
            name={p.icon}
            size={16}
            ink={L.dark ? L.ink : undefined}
          />
        </View>
        <View style={s.fill}>
          <Text numberOfLines={1} style={[s.t13b, { color: L.ink }]}>
            {p.title}
          </Text>
          {p.hint ? (
            <Text numberOfLines={2} style={[s.t10, s.hint, { color: L.muted }]}>
              {p.hint}
            </Text>
          ) : null}
        </View>
      </View>
      {p.children ? <View style={s.editBody}>{p.children}</View> : null}
    </Pressable>
  );
}

export function XFormRow(
  p: FormRowProps & { testID?: string; placeholder?: string },
) {
  const b = useBiz();
  const L = look(b);
  const { testID, placeholder, ...props } = p;
  if (!L.dark) {
    return (
      <View testID={testID}>
        <FormRow {...props} value={props.value || placeholder || ''} />
      </View>
    );
  }
  // 深色照「编辑资料 · 深色」:填了的值 #E5E5E5,没填(未设置/未填写/占位)和箭头 #C0C0C0
  const filled = !!p.value;
  const small = p.icon === 'profile-pencil' || p.icon === 'profile-tag';
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`${p.label}，${p.value || placeholder || '未设置'}`}
      onPress={() => p.onPress?.({ fieldId: p.fieldId })}
      style={s.formRow}
    >
      <View style={s.formIcon}>
        <DesignIcon name={p.icon} size={small ? 18 : 28} ink={L.ink} />
      </View>
      <Text numberOfLines={1} style={[s.t13, s.formLabel, { color: L.ink }]}>
        {p.label}
      </Text>
      <Text
        numberOfLines={1}
        style={[s.t13, s.formValue, { color: filled ? L.ink : EDIT_DARK.sub }]}
      >
        {p.value || placeholder || '未设置'}
      </Text>
      <Chevron color={EDIT_DARK.sub} />
    </Pressable>
  );
}

export function XMenuRow(p: MenuRowProps & { testID?: string }) {
  const b = useBiz();
  const L = look(b);
  const { testID, ...props } = p;
  if (!L.dark) {
    return (
      <View testID={testID}>
        <MenuRow {...props} />
      </View>
    );
  }
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={p.label}
      onPress={() => p.onPress?.({ id: p.id })}
      style={s.menuRow}
    >
      <View style={s.menuIcon}>
        <DesignIcon name={p.icon} size={24} ink={L.ink} />
      </View>
      <Text numberOfLines={1} style={[s.t14, s.fill, { color: L.ink }]}>
        {p.label}
      </Text>
      {p.showChevron ? (
        <DesignIcon name="detail-light" size={16} ink={L.muted} />
      ) : null}
    </Pressable>
  );
}

/** 行间分隔 0.5 高。 */
export function Hairline({
  left = 0,
  right = 0,
}: {
  left?: number;
  right?: number;
}) {
  const L = look(useBiz());
  return (
    <View
      style={[
        s.hairline,
        { marginLeft: left, marginRight: right, backgroundColor: L.divider },
      ]}
    />
  );
}

// ---------- 勋章 ----------

const MEDAL_CATEGORY: Record<string, string> = {
  DINING_RADAR: 'food-radar',
  FUN_DETECTIVE: 'fun-detective',
  PHOTO_SPOT_HUNTER: 'photo-hunter',
  GROWTH_AMBASSADOR: 'inviter',
  DINING_FOODIE: 'foodie',
  PLACE_PLAYER: 'organizer',
  ACTIVE_DAYS: 'membership-days',
  LOCAL_GUIDE: 'local-recommender',
  LOCAL_RECOMMENDER: 'local-recommender',
  PHOTOGRAPHY_OFFICER: 'photo-studio',
  TOTAL: 'overall-level',
};
const NO_LEVEL = new Set(['local-recommender', 'photo-studio']);

/** 后端勋章 code + 等级 → 设计库勋章 id;设计库没有的为 null(不画)。 */
export function medalId(code: string, level: number | null): MedalId | null {
  const cat = MEDAL_CATEGORY[code];
  if (!cat) {
    return null;
  }
  const id = NO_LEVEL.has(cat)
    ? `medal-${cat}`
    : `medal-${cat}-l${artLevel(level)}`;
  return id in MEDAL_IDS ? (id as MedalId) : null;
}

/** 等级徽章胶囊的描边:取设计库 tag-outline 那条手绘轮廓,浅色品牌橙 60%、深色浅橙 70%(原稿 42% 在深底上太淡)。 */
function levelOutline(dark: boolean): string {
  const a = artwork['tag-outline'];
  const xml = a.kind === 'svg' ? a.xml : '';
  return xml
    .replace('opacity="0.42"', `opacity="${dark ? 0.7 : 0.6}"`)
    .replace('stroke="#FD6715"', `stroke="${dark ? '#F19665' : '#FD6715'}"`);
}

/**
 * 总等级徽章的读屏文字:「总等级 L10」。等级跟着传进来的数,不取勋章图的名字(设计库图名会带别的等级);
 * 「总等级」三个字按 App 语言由宿主给(安卓 levelup_total,十种语言),旧宿主没给时用中文。
 */
export function levelBadgeA11yLabel(
  level: number,
  total?: string | null,
): string {
  return `${total?.trim() || '总等级'} ${levelLabel(level)}`;
}

/**
 * ProfileLevelBadge(Figma 1903:11584,设计库 RN 版没有,这里照节点实现):22 圆总等级勋章压在左边,
 * 后面是手绘胶囊:浅色奶白纸底叠淡橙、深灰字;深色黑底白字。轮廓取 Tag 原稿的 tag-outline。
 * 个人页上整体放大到 26 高(B26)。
 */
export function ProfileLevelBadge({ level }: { level: number }) {
  const L = look(useBiz());
  const k = 26 / 22;
  const lv = artLevel(level);
  // L1~L10 都用 APK assets 里从 Figma 切的 26px 小图(设计库副本还是旧稿)
  const medalSource = { uri: `asset:/${medalSmallAssetPath('TOTAL', lv)}` };
  const ink = L.dark ? '#FFFFFF' : '#656565';
  return (
    <View
      testID="profile-level-badge"
      accessible
      accessibilityLabel={levelBadgeA11yLabel(
        level,
        host.config().overallLevelLabel,
      )}
      style={{ width: 44 * k, height: 22 * k }}
    >
      <View
        style={[
          s.abs,
          { left: 11 * k, top: 2 * k, width: 33 * k, height: 18.3 * k },
        ]}
      >
        <View testID="profile-level-paper" style={StyleSheet.absoluteFill}>
          <SvgXml
            xml={
              artwork['tag-paper'].kind === 'svg'
                ? artwork['tag-paper'].xml.replace(
                    '#FAF6F0',
                    L.dark ? '#232323' : '#FAF6F0',
                  )
                : ''
            }
            width="100%"
            height="100%"
            preserveAspectRatio="none"
          />
          {!L.dark && artwork['tag-tint'].kind === 'svg' ? (
            <SvgXml
              xml={artwork['tag-tint'].xml}
              width="100%"
              height="100%"
              preserveAspectRatio="none"
              style={StyleSheet.absoluteFill}
            />
          ) : null}
          <SvgXml
            xml={levelOutline(L.dark)}
            width="100%"
            height="100%"
            preserveAspectRatio="none"
            style={StyleSheet.absoluteFill}
          />
        </View>
        <Text
          testID="profile-level-text"
          style={[
            s.levelText,
            {
              left: 15 * k,
              top: 1.7 * k,
              color: ink,
            },
          ]}
          allowFontScaling={false}
        >
          {`L${level}`}
        </Text>
      </View>
      {/* L0 借 L1 的图。设计库 Medal 会把图名(如「闲晃总等级 L7，已点亮」)写进 content-desc
          (0.7.1 r2:画面 L10、节点却是 L7),这里直接画原图、不带任何朗读,外层徽章是唯一的朗读 */}
      <View
        testID="profile-level-medal"
        style={s.levelMedal}
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        pointerEvents="none"
      >
        <Image
          testID={`profile-level-medal-l${lv}`}
          fadeDuration={0}
          source={medalSource}
          style={s.levelMedalImage}
          resizeMode="contain"
          accessible={false}
          importantForAccessibility="no"
        />
      </View>
    </View>
  );
}

/** 昵称下的徽章行:总等级 + 佩戴的成就勋章(最多 3 枚,设计库有图的)。 */
export function BadgeRow({
  member,
  fallback,
  badges,
  onPress,
  trailing,
}: {
  member: MembershipInfo | null;
  fallback: number | null;
  /** 没有会员数据(看别人)时用接口给的佩戴勋章。 */
  badges?: FeaturedBadge[];
  onPress?: () => void;
  trailing?: React.ReactNode;
}) {
  const level = member?.total.level ?? fallback ?? 0;
  const worn: FeaturedBadge[] = member
    ? member.featured.filter(shownTrack).map(code => {
        const t = member.tracks.find(x => x.code === code);
        return { code, level: t ? t.level : null };
      })
    : badges ?? [];
  const medals = worn
    .map(({ code, level: raw }) => {
      const lv = raw != null ? Math.max(1, raw) : null;
      return {
        code,
        level: lv,
        id: medalId(code, lv),
        small: medalSmallAssetPath(code, lv),
        asset: medalAssetPath(code, lv, true),
      };
    })
    // 成长线一律用 APK 里从 Figma 切好的 24px 小图(和安卓同一套);认证类没有小图的走设计库,
    // 再没有才拿大图缩;都没有的不画
    .filter(m => m.small != null || m.id != null || m.asset != null)
    .slice(0, 3);
  return (
    <View style={s.badgeRow}>
      <Pressable
        testID="me-level"
        accessibilityRole="button"
        accessibilityLabel="会员中心"
        disabled={!onPress}
        onPress={onPress}
        style={s.badgeRow}
      >
        {/* 0 级也画(同小程序「L0」):徽章是会员中心的入口,不画就进不去;0 级借 L1 的勋章图 */}
        <ProfileLevelBadge level={level} />
        {medals.map(m => (
          <View key={m.code} testID={`me-medal-${m.code}`}>
            {m.small ? (
              <Image
                testID={`me-medal-small-${m.code}`}
                fadeDuration={0}
                source={{ uri: `asset:/${m.small}` }}
                style={s.smallMedal}
                resizeMode="contain"
              />
            ) : m.id ? (
              <Medal badgeId={m.id} scene="profile-intro-card" />
            ) : (
              <MedalImage code={m.code} level={m.level} lit size={24} />
            )}
          </View>
        ))}
      </Pressable>
      {trailing}
    </View>
  );
}

// ---------- 封面头部 ----------

const WAVE = [
  'M0 309C78 344 112 314 192 329C266 337 315 347 375 340V692H0V309Z',
  'M0 326C94 319 152 323 219 339C286 357 333 340 375 344V692H0V326Z',
  'M0 331C70 340 127 314 185 337C256 368 315 356 375 341V692H0V331Z',
];

/**
 * 封面墙:封面(用户设了 [url] 就只加载它、不再加载默认图;没设或取不到才用 App 内置默认封面;资料未到时只画底色)+ 整块 #232323 58% 遮罩 + 底部 100 高 0→15% 黑渐变 + 三层波浪纸边 + 手写寄语。
 */
/** 本进程里解析过的封面:对象地址(去掉签名参数)→ 本地文件。再进主页首帧就能画,不先露底色。 */
const resolvedCovers = new Map<string, string>();
const coverKey = (url: string) => url.split(/[?#]/)[0]!;
function coverHit(
  url: string | null | undefined,
): { url: string; uri: string } | null {
  const uri = url ? resolvedCovers.get(coverKey(url)) : undefined;
  return url && uri ? { url, uri } : null;
}

export function ProfileCover({
  width,
  url,
}: {
  width: number;
  url?: string | null;
}) {
  const L = look(useBiz());
  const k = width / 375;
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  const [resolved, setResolved] = useState<{
    url: string;
    uri: string;
  } | null>(() => coverHit(url));
  useEffect(() => {
    let active = true;
    setFailedUrl(null);
    // 这张已经解析过(本进程里):当场摆上,不先空一帧
    setResolved(coverHit(url));
    if (url) {
      host.cacheProfileCover(url).then(local => {
        if (active) {
          const uri = local || url;
          if (local) {
            resolvedCovers.set(coverKey(url), uri);
          }
          setResolved({ url, uri });
        }
      });
    }
    return () => {
      active = false;
    };
  }, [url]);
  // url: undefined = 资料还没取到(先只画底色,免得默认封面闪一下再换);
  // null / '' = 没设封面,画内置默认;有值 = 只加载用户的图(先走本地缓存),取图失败才退回默认。
  const custom = url != null && url !== '' && failedUrl !== url;
  const uri = custom
    ? resolved?.url === url
      ? resolved.uri
      : null
    : url === undefined
    ? null
    : 'asset:/profile/cover-v1.webp';
  return (
    <View
      testID="profile-cover"
      pointerEvents="none"
      style={{ width, height: (FIG.waveTop + 40) * k }}
    >
      <View
        style={[
          s.abs,
          { width, height: FIG.cover * k, backgroundColor: L.waveBack },
        ]}
      />
      {uri ? (
        <Image
          key={uri}
          testID={custom ? 'profile-cover-custom' : 'profile-cover-default'}
          source={{ uri }}
          fadeDuration={0}
          onError={() => {
            if (custom && url) {
              if (uri !== url) {
                setResolved({ url, uri: url });
              } else {
                setFailedUrl(url);
              }
            }
          }}
          style={[s.abs, { width, height: FIG.cover * k }]}
          resizeMode="cover"
        />
      ) : null}
      {/* 定稿 11-13 版:封面上整块压一层 #232323 58% 遮罩,再叠底部渐变。 */}
      <View
        testID="profile-cover-scrim"
        style={[s.abs, s.coverScrim, { width, height: FIG.cover * k }]}
      />
      <Svg
        width={width}
        height={FIG.coverFade * k}
        style={[s.abs, { top: (FIG.cover - FIG.coverFade) * k }]}
      >
        <Defs>
          <LinearGradient id="fade" x1="0" y1="0" x2="0" y2="1">
            <Stop offset="0" stopColor="#000000" stopOpacity={0} />
            <Stop offset="1" stopColor="#000000" stopOpacity={0.15} />
          </LinearGradient>
        </Defs>
        <Rect width="100%" height="100%" fill="url(#fade)" />
      </Svg>
      <Svg
        width={width}
        height={40 * k}
        viewBox="0 308 375 40"
        preserveAspectRatio="none"
        style={[s.abs, { top: FIG.waveTop * k }]}
      >
        {/* 深色:后两层灰阶叠出纸边;最前一层与下方面板同色且不透明,波浪下沿和面板连成一块、没有分界。 */}
        <Path
          d={WAVE[0]}
          fill={L.dark ? '#4A4A4A' : L.waveBack}
          fillOpacity={L.dark ? 1 : 0.8}
        />
        <Path d={WAVE[1]} fill={L.dark ? '#323232' : L.page} />
        <Path d={WAVE[2]} fill={L.page} fillOpacity={L.dark ? 1 : 0.67} />
      </Svg>
      <Image
        fadeDuration={0}
        source={{ uri: 'asset:/profile/slogan-v1.png' }}
        style={{
          ...s.abs,
          left: 269 * k,
          top: 112.8 * k,
          width: 97 * k,
          height: 37 * k,
        }}
        resizeMode="contain"
      />
    </View>
  );
}

const RING_PAD = 2;

/** 头像:79.5 圆、#FFBF94→#FFA678 渐变、2.6 白描边,里面 70 的图(没有图时首字)。 */
export function ProfileAvatar({
  url,
  name,
  seed,
}: {
  url: string | null;
  name: string;
  /** 选默认头像用的账号 id。 */
  seed?: string | null;
}) {
  const [failedUrl, setFailedUrl] = useState<string | null>(null);
  return (
    <View style={s.ring}>
      {/* 79.5dp 在 3x 屏是 238.5px,画布按整像素取整会把右、下两侧的白描边切掉半像素多;
          画布四周各放出 RING_PAD,用 viewBox 平移回原坐标,描边就不贴画布边了。 */}
      <Svg
        width={FIG.avatarRing + RING_PAD * 2}
        height={FIG.avatarRing + RING_PAD * 2}
        viewBox={`${-RING_PAD} ${-RING_PAD} ${FIG.avatarRing + RING_PAD * 2} ${
          FIG.avatarRing + RING_PAD * 2
        }`}
        style={s.ringSvg}
      >
        <Defs>
          <LinearGradient id="ring" x1="0" y1="0" x2="1" y2="1">
            <Stop offset="0" stopColor="#FFBF94" />
            <Stop offset="1" stopColor="#FFA678" />
          </LinearGradient>
        </Defs>
        <Rect
          x={1.3}
          y={1.3}
          width={FIG.avatarRing - 2.6}
          height={FIG.avatarRing - 2.6}
          rx={(FIG.avatarRing - 2.6) / 2}
          fill="url(#ring)"
          stroke="#FFFFFF"
          strokeWidth={2.6}
        />
      </Svg>
      <View style={s.avatar}>
        {/* 有头像时不先铺默认插画、也不铺 NetImage 的浅橙占位底:缓存命中(Fresco 缓存键已去掉签名参数)首帧就是真图;
            磁盘解码那几十毫秒只露白底,不会默认头像 → 橙底 → 真图一层层换(0.6.18.3)。取图失败才退回默认头像。 */}
        {url && failedUrl !== url ? (
          <Image
            fadeDuration={0}
            testID="profile-avatar-img"
            accessibilityLabel={`${name}的头像`}
            source={{ uri: url }}
            resizeMode="cover"
            onError={() => setFailedUrl(url)}
            style={[StyleSheet.absoluteFill, { borderRadius: FIG.avatar / 2 }]}
          />
        ) : (
          <DefaultAvatar size={FIG.avatar} seed={seed ?? name} />
        )}
      </View>
    </View>
  );
}

/** 没设头像时的默认头像:和全局 [DefaultAvatar] 同一套(设计稿 3 张插画,按账号固定选)。 */
export { DefaultAvatar };

/** 封面上的「0 关注」:16 Semibold 数字 + 12 正文,白字。 */
export function CoverCount({
  n,
  label,
  onPress,
  testID,
}: {
  n: number | '—';
  label: string;
  onPress: () => void;
  testID?: string;
}) {
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={`查看${label}`}
      onPress={onPress}
      hitSlop={10}
      style={s.count}
    >
      <Text style={s.countN}>{typeof n === 'number' ? count(n) : n}</Text>
      <Text style={s.countL}>{label}</Text>
    </Pressable>
  );
}

/** 封面右侧胶囊(他人主页「私信」81×30;「编辑资料」改用 GlassPill):白底、#FB8149 0.7 描边。设计库 Button 固定 37 高,不合这里的尺寸。 */
export function CoverPill({
  label,
  height,
  renderIcon,
  a11y,
  bold,
  onPress,
  testID,
}: {
  label: string;
  height: number;
  /** 图标按当前墨色画(深色下跟着换)。 */
  renderIcon: (ink: string) => React.ReactNode;
  bold?: boolean;
  onPress: () => void;
  /** 无障碍名字,不给就用 label。 */
  a11y?: string;
  testID?: string;
}) {
  const ink = '#232323';
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={a11y ?? label}
      onPress={onPress}
      hitSlop={{ top: (44 - height) / 2, bottom: (44 - height) / 2 }}
      style={[s.pill, s.directPill, { height }]}
    >
      {renderIcon(ink)}
      <Text style={[bold ? s.pillBold : s.pillText, { color: ink }]}>
        {label}
      </Text>
    </Pressable>
  );
}

/**
 * 压在封面照片上的半透明深色胶囊,与编辑资料页「更换封面」同一套样式:
 * 底 rgba(35,35,35,0.38)、1 宽 rgba(255,255,255,0.38) 描边、白字 12/600、白图标。
 * 照片不随深浅色变,两种模式都一样。「我的」编辑资料、顶栏创建AI形象、编辑资料页预览主页共用。
 * `touchWidth` 给了就把点击区撑成 touchWidth×44(顶栏用,同设计库 NavigationButton 的 112×44);
 * 不给就按胶囊本身大小,上下 hitSlop 补到 44。
 */
export function GlassPill({
  label,
  width,
  height,
  icon,
  onPress,
  a11y,
  touchWidth,
  testID,
}: {
  label: string;
  width: number;
  height: number;
  icon: React.ReactNode;
  onPress: () => void;
  a11y?: string;
  touchWidth?: number;
  testID?: string;
}) {
  const pill = (
    <View style={[s.glassPill, { width, height }]}>
      {icon}
      <Text style={s.glassText} numberOfLines={1}>
        {label}
      </Text>
    </View>
  );
  if (touchWidth) {
    return (
      <Pressable
        testID={testID}
        accessibilityRole="button"
        accessibilityLabel={a11y ?? label}
        onPress={onPress}
        style={[s.glassTouch, { width: touchWidth }]}
      >
        {pill}
      </Pressable>
    );
  }
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel={a11y ?? label}
      onPress={onPress}
      hitSlop={{ top: (44 - height) / 2, bottom: (44 - height) / 2 }}
      style={[s.glassPill, { width, height }]}
    >
      {icon}
      <Text style={s.glassText} numberOfLines={1}>
        {label}
      </Text>
    </Pressable>
  );
}

/** 设计库导航图标的白色版(overlay 版本身是白的;create-ai 只有品牌橙,这里换成白)。 */
export function WhiteNavIcon({ name }: { name: 'preview' | 'create-ai' }) {
  const item = artwork[`nav-${name}-overlay`];
  const xml = useMemo(
    () =>
      item.kind === 'svg' ? item.xml.split('#FB8149').join('#FFFFFF') : '',
    [item],
  );
  return <SvgXml xml={xml} width={16} height={16} />;
}

/**
 * 顶部三颗导航:返回 / 创建AI形象 / 分享(设计库 NavigationButton,surface)。
 * 一级页(底部 Tab 的「我的」)没有上一级,`onBack` 给 null 不画返回,创建AI形象在顶栏水平居中;不传 onShare,右边不放分享。
 * 用户主页不传 onCreateAi:他人主页有返回和分享,本人预览主页只有返回。
 */
export function ProfileTopBar({
  top,
  onBack,
  onCreateAi,
  onShare,
  middle,
}: {
  top: number;
  onBack: (() => void) | null;
  onCreateAi?: () => void;
  onShare?: () => void;
  middle?: React.ReactNode;
}) {
  const centerPiece =
    middle ??
    (onCreateAi ? (
      <GlassPill
        label="创建AI形象"
        width={96}
        height={28}
        touchWidth={112}
        icon={<WhiteNavIcon name="create-ai" />}
        onPress={onCreateAi}
      />
    ) : null);
  return (
    // 浮在封面照片上:照片不随深浅色变,导航胶囊两种模式都用设计库原样(浅色胶囊)
    <View testID="profile-top-bar" style={[s.topBar, { top }]}>
      {onBack ? null : (
        <View
          testID="profile-top-bar-center"
          pointerEvents="box-none"
          style={s.topCenter}
        >
          {centerPiece}
        </View>
      )}
      {onBack ? (
        <NavigationButton label="返回" icon="back" onPress={onBack} />
      ) : (
        <View style={s.slot} />
      )}
      <View style={s.fill} />
      {/* 有返回(他人主页):创建AI形象紧挨着分享,中间只留 4;没有返回(「我的」一级页):整条顶栏水平居中 */}
      {onBack ? centerPiece : null}
      {onBack && centerPiece ? <View style={s.topGap} /> : null}
      {onShare ? (
        <NavigationButton label="分享" icon="share" onPress={onShare} />
      ) : (
        <View style={s.slot} />
      )}
    </View>
  );
}

/** 「个性标签」行右边的纸飞机与虚线轨迹(Figma 4018:2871,97×30,原样导出)。 */
export function PaperPlane() {
  return (
    <Svg width={97} height={30} viewBox="0 0 97 30" pointerEvents="none">
      <Path
        d="M1 18C1.42229 18.4223 1.85696 18.8211 2.30245 19.197M27.2206 21.968C26.7256 22.2487 26.196 22.509 25.6366 22.7466M27.2206 21.968C26.9831 21.6716 26.7577 21.3648 26.5447 21.0481M27.2206 21.968C27.9696 21.5433 28.6395 21.0718 29.2139 20.5614M27.2206 21.968C27.609 22.4529 28.0294 22.9103 28.4798 23.339M61 20C60.4955 20.3784 59.991 20.7419 59.4868 21.0907M5.18381 21.2394C6.21386 21.8469 7.27831 22.3578 8.36199 22.7794M11.7438 23.8031C12.9111 24.0621 14.0824 24.23 15.24 24.3151M18.7735 24.3227C19.9847 24.2384 21.1577 24.066 22.2693 23.8163M25.4321 19.0567C25.2754 18.7132 25.1312 18.3609 25 18C24.7086 17.1987 24.4703 16.4452 24.2804 15.7402M23.7134 11.069C23.9247 8.76395 25.1431 7.8846 26.6755 8.54638M29.9157 11.8949C30.2871 12.5138 30.6511 13.2151 31 14C31.361 14.8122 31.5102 15.6082 31.4742 16.3753M31.4798 25.531C32.5379 26.1171 33.6883 26.5923 34.9172 26.9488M38.5719 27.6318C39.766 27.7425 41.0104 27.7565 42.2958 27.6682M45.9811 27.1523C47.1561 26.9066 48.3554 26.5802 49.5731 26.1694M53.032 24.7932C54.1258 24.2918 55.2295 23.723 56.3388 23.0843"
        strokeWidth={0.8}
        stroke="#DCD4CB"
        fill="none"
      />
      <Path
        d="M72 1L54 7L57.9 8.8L57.5 16L61.5 11.7L66 18L72 1ZM72 1L58 9.8"
        strokeWidth={1.1}
        strokeLinejoin="round"
        stroke="#FFD0A5"
        fill="none"
      />
      <Path
        d="M79 8C84.3333 6.66667 89.6667 6.66667 95 8"
        strokeWidth={0.6}
        stroke="#CDC6BE"
        fill="none"
      />
    </Svg>
  );
}

export { AvatarAction };

const s = StyleSheet.create({
  onPhoto: { color: '#FFFFFF' },
  directPill: { backgroundColor: '#FFFFFF', borderColor: '#FB8149' },
  glassPill: {
    borderRadius: 999,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.38)',
    backgroundColor: 'rgba(35,35,35,0.38)',
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
  },
  glassText: {
    fontSize: 12,
    lineHeight: 18,
    fontWeight: '600',
    color: '#FFFFFF',
  },
  glassTouch: { height: 44, alignItems: 'center', justifyContent: 'center' },
  abs: { position: 'absolute' },
  coverScrim: { backgroundColor: 'rgba(35,35,35,0.58)' },
  hairline: { height: 0.5 },
  slot: { width: 44 },
  topGap: { width: 4 },
  topCenter: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    bottom: 0,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
  },
  fill: { flex: 1, minWidth: 0 },
  t10: { fontSize: 10, lineHeight: 14 },
  t13: { fontSize: 13, lineHeight: 20 },
  t13b: { fontSize: 13, lineHeight: 20, fontWeight: '600' },
  t14: { fontSize: 14, lineHeight: 20 },
  hint: { marginTop: 4 },
  // 「我的」页四行(个性签名 / 个性标签 / 情报站 / 我的收藏)共用一条图标竖轴和文字竖线:
  // 图标栏 28 宽、间距 16,和 XMenuRow 一致。编辑行(个性签名 / 个性标签)图标和标题上对齐:
  // 标题 13 号字行高 20,字面顶约在 3 处,16 的图标下移 3 让两者顶边齐平;
  // 情报站 / 我的收藏(XMenuRow)仍是图标对文字垂直居中。标签列表排在下面、对齐文字竖线。
  editRow: {
    width: '100%',
    minHeight: 44,
    justifyContent: 'center',
    paddingVertical: 4,
  },
  editHead: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    gap: 16,
  },
  editIcon: {
    width: 28,
    paddingTop: 3,
    alignItems: 'center',
  },
  editBody: { marginLeft: 44 },
  formRow: {
    width: '100%',
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 12,
    gap: 12,
  },
  formIcon: {
    width: 28,
    height: 28,
    alignItems: 'center',
    justifyContent: 'center',
  },
  formLabel: { maxWidth: 78, flexShrink: 1 },
  formValue: {
    flex: 1,
    minWidth: 0,
    maxWidth: 154,
    marginLeft: 'auto',
    textAlign: 'right',
  },
  menuRow: {
    width: '100%',
    minHeight: 44,
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    gap: 16,
  },
  menuIcon: {
    width: 28,
    height: 28,
    alignItems: 'center',
    justifyContent: 'center',
  },
  badgeRow: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  levelText: {
    position: 'absolute',
    fontSize: 10 * (26 / 22),
    lineHeight: 14 * (26 / 22),
    fontWeight: '700',
    fontFamily: DECORATIVE_FONT,
  },
  levelMedal: { position: 'absolute', left: 0, top: 0, width: 26, height: 26 },
  levelMedalImage: { width: '100%', height: '100%' },
  // 同设计库 Medal profile-intro-card 成就系列:24×24
  smallMedal: { width: 24, height: 24 },
  ring: {
    width: FIG.avatarRing,
    height: FIG.avatarRing,
    alignItems: 'center',
    justifyContent: 'center',
  },
  ringSvg: { position: 'absolute', left: -RING_PAD, top: -RING_PAD },
  avatar: {
    width: FIG.avatar,
    height: FIG.avatar,
    borderRadius: FIG.avatar / 2,
    overflow: 'hidden',
    backgroundColor: '#FFFFFF',
    alignItems: 'center',
    justifyContent: 'center',
  },
  fallback: { alignItems: 'center', justifyContent: 'center' },
  count: { flexDirection: 'row', alignItems: 'center', gap: 3 },
  countN: { fontSize: 16, lineHeight: 22, fontWeight: '600', color: '#FFFFFF' },
  countL: { fontSize: 12, lineHeight: 18, color: '#FFFFFF' },
  pill: {
    width: 81,
    borderRadius: 999,
    borderWidth: 0.7,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 4,
  },
  pillText: { fontSize: 11, lineHeight: 16 },
  pillBold: { fontSize: 14, lineHeight: 20, fontWeight: '600' },
  topBar: {
    position: 'absolute',
    left: 4,
    right: 4,
    height: 44,
    flexDirection: 'row',
    alignItems: 'center',
  },
});
