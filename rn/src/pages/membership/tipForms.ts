/**
 * 情报投稿的纯逻辑,逐条照 Compose `TipForms`(app/.../ui/biz/TipForms.kt):提交前的检查、元与分互转、重提时回填、
 * 状态的说法。规则(字数、图片数、推荐理由个数)以后端 `GET /v1/tips/options` 为准;字数按码点数(一个 emoji 算一个字)。
 */
import { TIP_KINDS } from '../../api';
import type {
  TipDetails,
  TipItem,
  TipKind,
  TipRule,
  TipSpot,
  TipSubmission,
} from '../../api';

/** 表单里的一张图:localUri 是本机或网络地址(显示用),mediaId 上传好了才有。 */
export type TipFormImage = { localUri: string; mediaId: string | null };

/** 投稿表单。price 是人均或门票(元,字符串),extra 是推荐菜或最佳拍摄时间。 */
export type TipFormState = {
  name: string;
  body: string;
  spot: TipSpot | null;
  cityCode: string | null;
  images: TipFormImage[];
  reasons: string[];
  price: string;
  extra: string;
  category: string | null;
};

export const emptyForm = (cityCode: string | null): TipFormState => ({
  name: '',
  body: '',
  spot: null,
  cityCode,
  images: [],
  reasons: [],
  price: '',
  extra: '',
  category: null,
});

export const NAME_MAX = 80;
export const EXTRA_MAX = 50;
const MAX_YUAN = 100000;
const NUMBER = /^[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$/;

export const tipLabel = (k: TipKind): string =>
  TIP_KINDS.find(x => x.kind === k)!.label;
export const tipSlogan = (k: TipKind): string =>
  TIP_KINDS.find(x => x.kind === k)!.slogan;

export const tipForms = {
  chars(s: string): number {
    return Array.from(s.trim()).length;
  },

  /** 「38.5」元 → 3850 分;空的为 null;认不出返回 -1(页面提示)。 */
  cents(yuan: string): number | null {
    const t = yuan.trim();
    if (!t) {
      return null;
    }
    if (!NUMBER.test(t)) {
      return -1;
    }
    const v = Number(t);
    if (!Number.isFinite(v) || v < 0 || v > MAX_YUAN) {
      return -1;
    }
    return Math.round(v * 100);
  },

  /** 3850 分 → 「38.5」;整数不带小数。 */
  yuan(cents: number | null | undefined): string {
    if (cents == null) {
      return '';
    }
    if (cents % 100 === 0) {
      return String(cents / 100);
    }
    return (cents / 100).toFixed(2).replace(/0+$/, '');
  },

  bodyLabel(kind: TipKind): string {
    return kind === 'Photo' ? '拍摄说明' : '体验分享';
  },

  /** 提交前的检查:返回第一条问题,没有为 null。 */
  problem(rule: TipRule, maxReasons: number, f: TipFormState): string | null {
    const c = tipForms.chars;
    const body = c(f.body);
    const k = rule.kind;
    if (rule.nameRequired && !f.name.trim()) {
      return k === 'Dining' ? '请填写店名' : '请填写地点名称';
    }
    if (c(f.name) > NAME_MAX) {
      return `名称最多 ${NAME_MAX} 个字`;
    }
    if (f.spot == null) {
      return '请先获取位置';
    }
    if (f.cityCode == null) {
      return '请选择城市';
    }
    if (body < rule.bodyMin) {
      return `${tipForms.bodyLabel(k)}至少 ${
        rule.bodyMin
      } 个字(现在 ${body} 个)`;
    }
    if (body > rule.bodyMax) {
      return `${tipForms.bodyLabel(k)}最多 ${rule.bodyMax} 个字`;
    }
    if (f.images.length < rule.imagesMin) {
      return `至少传 ${rule.imagesMin} 张图片`;
    }
    if (f.images.length > rule.imagesMax) {
      return `最多 ${rule.imagesMax} 张图片`;
    }
    if (f.images.some(i => i.mediaId == null)) {
      return '图片还在上传，请稍等';
    }
    if (k === 'Dining') {
      if (f.reasons.length === 0) {
        return '至少选 1 个推荐理由';
      }
      if (f.reasons.length > maxReasons) {
        return `最多选 ${maxReasons} 个推荐理由`;
      }
      if (tipForms.cents(f.price) === -1) {
        return '人均请填数字';
      }
      if (c(f.extra) > EXTRA_MAX) {
        return `推荐菜最多 ${EXTRA_MAX} 个字`;
      }
    }
    if (k === 'Fun') {
      if (f.category == null) {
        return '请选择场所分类';
      }
      if (tipForms.cents(f.price) === -1) {
        return '门票请填数字，免费填 0';
      }
    }
    if (k === 'Photo' && c(f.extra) > EXTRA_MAX) {
      return `最佳拍摄时间最多 ${EXTRA_MAX} 个字`;
    }
    return null;
  },

  submission(
    kind: TipKind,
    f: TipFormState,
    resubmissionOfId: string | null,
  ): TipSubmission {
    const none: TipDetails = {
      reasonCodes: [],
      perPersonCents: null,
      recommendedDishes: null,
      categoryCode: null,
      ticketCents: null,
      bestTime: null,
    };
    const extra = f.extra.trim() || null;
    const details: TipDetails =
      kind === 'Dining'
        ? {
            ...none,
            reasonCodes: f.reasons,
            perPersonCents: tipForms.cents(f.price),
            recommendedDishes: extra,
          }
        : kind === 'Fun'
        ? {
            ...none,
            categoryCode: f.category,
            ticketCents: tipForms.cents(f.price),
          }
        : { ...none, bestTime: extra };
    return {
      kind,
      cityCode: f.cityCode!,
      name: f.name.trim() || null,
      spot: f.spot!,
      body: f.body.trim(),
      imageMediaIds: f.images.flatMap(i => (i.mediaId ? [i.mediaId] : [])),
      details,
      resubmissionOfId,
    };
  },

  /** 重提:把原投稿填回表单(图片沿用原来的 mediaId)。 */
  prefill(t: TipItem): TipFormState {
    return {
      name: t.name ?? '',
      body: t.body,
      spot: t.spot,
      cityCode: t.cityCode,
      images: t.images.map(i => ({
        localUri: i.url ?? '',
        mediaId: i.mediaId,
      })),
      reasons: t.details.reasonCodes,
      price: tipForms.yuan(
        t.kind === 'Fun' ? t.details.ticketCents : t.details.perPersonCents,
      ),
      extra:
        (t.kind === 'Photo'
          ? t.details.bestTime
          : t.details.recommendedDishes) ?? '',
      category: t.details.categoryCode,
    };
  },

  statusLabel(status: string): string {
    switch (status) {
      case 'SUBMITTED':
        return '待审核';
      case 'REVIEWING':
        return '审核中';
      case 'ADOPTED':
        return '已采纳';
      case 'REJECTED':
        return '未通过';
      case 'DUPLICATE':
        return '重复';
      default:
        return '状态更新中';
    }
  },

  /** 详情页顶上一句话。 */
  statusHint(t: TipItem): string {
    switch (t.status) {
      case 'SUBMITTED':
      case 'REVIEWING':
        return '运营正在看，审核结果会发到消息盒子';
      case 'ADOPTED':
        return `已采纳，「${
          t.kind ? tipLabel(t.kind) : '成长线'
        }」成长值已计入会员中心`;
      case 'REJECTED':
        if (t.canResubmit) {
          return '没有通过，可以修改后重新提交一次';
        }
        return t.resubmissionId != null
          ? '没有通过，已经重新提交过'
          : '没有通过，这条不能再重新提交';
      case 'DUPLICATE':
        return '这个地方已经有人推荐过了';
      default:
        return '';
    }
  },

  /** 提交失败的说法(同 TipComposeState.submit)。 */
  submitError(code: string, fallback: string): string {
    switch (code) {
      case 'TIP_NOT_RESUBMITTABLE':
        return '这条投稿不能再重新提交了';
      case 'RATE_LIMITED':
        return '投得太快了，歇一会儿再投';
      default:
        return fallback;
    }
  },
};

/** 投稿页的城市名(同 Compose `cityName`)。 */
export function cityName(code: string | null): string {
  if (code == null) {
    return '未选';
  }
  return code === 'wuhan' ? '武汉' : code;
}
