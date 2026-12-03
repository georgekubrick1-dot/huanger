/**
 * 打包时替换设计库 2.0 副本的 `src/v2/medals.generated`(见 rn/metro.config.js):空表,
 * 设计库自带的 L1～L7 勋章 webp 不进 APK。App 的勋章图用 MedalImage(本版 L1～L10)。
 */
export const medalImages: Record<string, number> = {};
