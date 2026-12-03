/**
 * 全站等级的唯一写法「L3」(0.6.18 起;不再写 Lv.3 / LV3 / LV.3)。所有拼等级的地方都调它,同 Kotlin `LevelLabel.of`。
 * 放在不依赖别的模块的叶子文件里,api、biz、ui 都能引用而不成环。
 */
export function levelLabel(level: number): string {
  return `L${Math.max(0, Math.trunc(level))}`;
}

/** 把后端或旧数据里的「LV3」「Lv.3」「Lv 3」规范成「L3」;别的文字(如「顶级·2」)原样返回。同 Kotlin `LevelLabel.normalize`。 */
export function normalizeLevelText(s: string): string {
  return s.replace(/\bL[Vv]\.?\s?(\d+)/g, (_, n: string) =>
    levelLabel(Number(n)),
  );
}
