import React from 'react';
import { Image, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useXhTheme } from '../theme';
import { tabPageColor } from '../theme/pageBackground';

/*
 * 发现、安排、晃友三个 Tab 共用的整页背景(0.6.18.4):和 AI 对话页同一张暖光窗影
 * (原生 HomeBackground / home_window_light|dark 的副本),同一个打包文件、同一个 require,
 * 切 Tab 时 Fresco 内存缓存直接命中,不另加载、不闪。「我的」页有自己的头图,不用它。
 *
 * 铺法照原生:按屏宽铺、顶对齐,不按高度放大裁切;图下面露出的部分是同色实底。
 */
export const TAB_BACKGROUND_LIGHT = require('../../assets/home/window-light.webp');
export const TAB_BACKGROUND_DARK = require('../../assets/home/window-dark.webp');
/** 原图 750×1624。 */
const RATIO = 1624 / 750;
export { tabPageColor };

export function TabBackdrop({
  testID = 'tab-background',
}: {
  testID?: string;
}) {
  const dark = useXhTheme().isDark;
  const { width } = useWindowDimensions();
  return (
    <View
      pointerEvents="none"
      style={[StyleSheet.absoluteFill, { backgroundColor: tabPageColor(dark) }]}
    >
      <Image
        testID={testID}
        accessible={false}
        fadeDuration={0}
        source={dark ? TAB_BACKGROUND_DARK : TAB_BACKGROUND_LIGHT}
        resizeMode="stretch"
        style={[styles.image, { width, height: Math.round(width * RATIO) }]}
      />
    </View>
  );
}

const styles = StyleSheet.create({
  image: { position: 'absolute', top: 0, left: 0 },
});
