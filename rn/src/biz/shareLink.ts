// 店铺、景区、路线的分享链接,与 Kotlin 的 ShareLinks(app/.../ui/biz/ShareLinks.kt)一致:
// https://xianhuang.fun/open/<shop|scenic|route>/<id>。点开已装闲晃就直接进 App,没装落到主站落地页(tools/share-landing/)。
// 主站 /s/ 是景区预约 H5,不能用。scenic 与后端 /v1/places/spots/scenic/:id 同名;酒店不分享。
import { isDraftRoute } from '../api/models';
import type { RouteInfo, ShopItem, SpotItem } from '../api/models';
import * as copy from './copy';

const ORIGIN = 'https://xianhuang.fun/open/';
const ID = /^[A-Za-z0-9._:~-]{1,64}$/;

export type ShareKind = 'shop' | 'scenic' | 'route';

/** 分享链接;id 不能放进 URL 路径(带斜杠、空格、过长)时为 null。 */
export function shareUrl(kind: ShareKind, id: string): string | null {
  if (!ID.test(id) || /^\.+$/.test(id)) return null;
  return `${ORIGIN}${kind}/${id}`;
}

function message(
  lead: string,
  details: (string | null | undefined)[],
  url: string | null,
): string | null {
  if (!url) return null;
  return [lead, ...details.filter(d => !!d && d.trim()), url].join('\n');
}

/** 店铺分享的一段话:店名、地址、链接。 */
export function shopShareText(
  shop: Pick<ShopItem, 'id' | 'name' | 'address'>,
): string | null {
  return message(
    `闲晃店铺「${shop.name}」`,
    [shop.address],
    shareUrl('shop', shop.id),
  );
}

/** 景区分享的一段话:名字、地址、链接;酒店不分享(null)。 */
export function spotShareText(
  spot: Pick<SpotItem, 'type' | 'id' | 'name' | 'address'>,
): string | null {
  if (spot.type !== 'Scenic') return null;
  return message(
    `闲晃景区「${spot.name}」`,
    [spot.address],
    shareUrl('scenic', spot.id),
  );
}

/** 路线分享的一段话:标题、出发时间、几站、链接;草稿不分享(null)。 */
export function routeShareText(info: RouteInfo): string | null {
  const r = info.route;
  if (isDraftRoute(r)) return null;
  const when = copy.dateTime(r.departureAt);
  return message(
    `闲晃路线「${r.title}」`,
    [
      when ? `出发：${when}` : null,
      r.nodes.length
        ? `共${r.nodes.length}站：${r.nodes.map(n => n.title).join(' → ')}`
        : null,
    ],
    shareUrl('route', r.id),
  );
}
