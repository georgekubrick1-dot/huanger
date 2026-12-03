import type { TipItem } from '../../api';

/** 只识别明确标注的联调样例,不把正常英文店名或用户英文内容当作测试数据。 */
export function isTestTip(tip: TipItem): boolean {
  return (
    /(?:qa[_\s-]*test[_\s-]*only|test[_\s-]*only|仅供测试|测试专用)[.。\s]*$/i.test(
      tip.body,
    ) || /^Test_spot_[A-Z0-9]+$/i.test(tip.name?.trim() ?? '')
  );
}

export function tipTitle(tip: TipItem): string {
  if (isTestTip(tip)) {
    return '测试投稿';
  }
  return tip.name?.trim() || '我的投稿';
}
