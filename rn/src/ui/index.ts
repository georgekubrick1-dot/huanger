/**
 * 业务页公共组件。页面只从这里 import;清单与对照的 Compose 组件见 docs/dev/rn.md「公共组件清单与用法」。
 */
export { XhIcon, xhIconNames } from './icons';
export type { XhIconName } from './icons';
export { XhButton, XhIconButton, buttonColors } from './buttons';
export { XhBackButton } from './backButton';
export type { BackAppearance } from './backButton';
export type { XhButtonVariant } from './buttons';
export { XhTag, XhChip, LevelBadge, tagColors } from './tags';
export { ProfileTag, TagGlyph } from './ProfileTag';
export { tagIcon } from './tagIcons';
export type { TagIconName } from './tagIcons';
export type { TagTone } from './tags';
export { XhTabs, XhSegmented } from './tabs';
export type { TabItem } from './tabs';
export {
  NetImage,
  ShopCover,
  Avatar,
  MedalImage,
  useCoverChain,
  useCoverRefresh,
  COVER_REFRESH_DEBOUNCE_MS,
} from './media';
export { avatarInitial } from './text';
export {
  Spinner,
  CenterState,
  LoadingState,
  GhostState,
  EmptyState,
  ErrorState,
  LoadableView,
  PagerFooter,
  pageStatus,
} from './states';
export {
  XhScreen,
  XhTopBar,
  XhBottomBar,
  XhSectionTitle,
  XhRefreshControl,
} from './screen';
export { XhCard, ListRow, UserRow, XhDivider } from './cards';
export {
  SpotCard,
  RouteCard,
  ResultCard,
  RouteResultCard,
  Price,
  FavoriteHeart,
  Gradient,
  SHOP_CARD,
} from './bizCards';
export {
  XhBottomSheet,
  XhActionSheet,
  XhDialog,
  toast,
  useKeyboardTop,
} from './overlays';
export type { SheetAction } from './overlays';
export { XhPagedList, PREFETCH_DISTANCE } from './paged';
export { useMini, messageTime, favoriteTime } from './miniapp';
export type { Mini } from './miniapp';
export { MiniSectionHeader, MiniRouteCard, MiniBuddyCard } from './miniCards';
export type { MiniFavorite, MiniRoute, SectionKind } from './miniCards';
export { libMedia, libText, libList, libCount } from './designLib';
export { TreasureShopCard, decorativeSocial } from './TreasureShopCard';
export type { TreasureShop, TreasureShopFavorite } from './TreasureShopCard';
export { useScrimColor, scrimStack } from './scrim';
