const path = require('path');
const { getDefaultConfig, mergeConfig } = require('@react-native/metro-config');

/**
 * Metro configuration
 * https://reactnative.dev/docs/metro
 *
 * 设计库 2.0 副本自带 L1～L7 勋章 webp(src/v2/medals,约 3.3 MB)。App 的勋章图一律用自己的
 * L1～L10(app/src/main/assets/membership,MedalImage),业务页不用设计库的 Medal / MedalLarge,
 * 所以打包时把 v2 的 medals.generated 换成空表,这些 webp 不进 APK(副本本身不改,同步脚本照旧)。
 *
 * @type {import('@react-native/metro-config').MetroConfig}
 */
const V2_DIR = path.join(__dirname, 'vendor/xianhuang/design-rn/src/v2');
const MEDALS_STUB = path.join(__dirname, 'src/ui/v2MedalsStub.ts');

const config = {
  resolver: {
    resolveRequest: (context, moduleName, platform) => {
      if (
        moduleName === './medals.generated' &&
        path.dirname(context.originModulePath) === V2_DIR
      ) {
        return { type: 'sourceFile', filePath: MEDALS_STUB };
      }
      return context.resolveRequest(context, moduleName, platform);
    },
  },
};

module.exports = mergeConfig(getDefaultConfig(__dirname), config);
