import { configureTypography } from '../vendor/xianhuang/design-rn/src';
import { configureV2Fonts } from '../vendor/xianhuang/design-rn/src/v2';

/**
 * 打包的装饰字体:霞鹜文楷 LXGW WenKai TC Bold 子集(app/src/main/assets/fonts/LXGWWenKaiTC_bold.ttf,
 * 由 tools/fonts/subset-lxgw.py 生成,见 docs/dev/rn.md#字体)。RN 按「家族名 + _bold」在 assets/fonts/ 里找,
 * 所以用的地方要配 fontWeight '700'。设计库的 Tag 经 configureTypography 用它;等级徽章直接引用。
 * import 这个模块即完成配置(RnRoot 和用到它的页面都会 import,重复配置无害)。
 */
export const DECORATIVE_FONT = 'LXGWWenKaiTC';

/**
 * 设计库 2.0 的字体:本版不打包思源黑体(控制 APK 体积,ADR 0058),正文用系统字体,
 * 字重照常经 fontWeight 传给系统字体;只有手写体(Tag 等)用已打包的霞鹜文楷。
 */
export const V2_FONTS = { handwritten: DECORATIVE_FONT } as const;

configureTypography({ tagFontFamily: DECORATIVE_FONT });
configureV2Fonts(V2_FONTS);
