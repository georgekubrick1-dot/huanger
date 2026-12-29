import React, { useMemo } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import { SvgXml } from 'react-native-svg';
import { NavigationButton } from '../../vendor/xianhuang/design-rn/src';
import { artwork } from '../../vendor/xianhuang/design-rn/src/generated/assets';
import { alpha, useBiz } from '../theme';
import { nav } from '../nav';

export type BackAppearance = 'surface' | 'overlay' | 'map';

type Props = {
  /** 不给时用 nav.back。 */
  onPress?: () => void;
  /**
   * surface:白色圆底 + 深色箭头(普通页面);overlay:无底白箭头(压在封面、照片上)。
   * map:压在地图上,深浅色都是设计库白色圆底(路线详情设计稿深色态也是白底)。
   * 同设计库 NavigationButton 的 appearance。
   */
  appearance?: BackAppearance;
  testID?: string;
};

/**
 * 全 RN 业务页唯一的返回键。设计库 `NavigationButton`(icon=back)原样:44 点击区、28 圆、16 箭头。
 * 设计库只有浅色(颜色写死),深色下 surface 换成同几何的替身:底 surface.default、箭头 text.primary;
 * overlay 压在照片上,深浅色都是白箭头,直接用设计库。
 */
export function XhBackButton({
  onPress,
  appearance = 'surface',
  testID = 'back-button',
}: Props) {
  const b = useBiz();
  const press = onPress ?? nav.back;
  if (appearance !== 'surface' || !b.isDark) {
    return (
      <View testID={testID}>
        <NavigationButton
          label="返回"
          icon="back"
          appearance={appearance === 'overlay' ? 'overlay' : 'surface'}
          onPress={press}
        />
      </View>
    );
  }
  return <DarkSurfaceBack onPress={press} testID={testID} />;
}

const SURFACE_INK = '#232323';

function DarkSurfaceBack({
  onPress,
  testID,
}: {
  onPress: () => void;
  testID: string;
}) {
  const b = useBiz();
  const item = artwork['nav-back-surface'];
  const xml = useMemo(
    () =>
      item.kind === 'svg'
        ? item.xml.split(SURFACE_INK).join(b.c.text.primary)
        : '',
    [item, b.c.text.primary],
  );
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityLabel="返回"
      onPress={onPress}
      android_ripple={{
        color: alpha(b.c.text.primary, 0.12),
        borderless: true,
        radius: 22,
      }}
      style={styles.touch}
    >
      <View style={[styles.pill, { backgroundColor: b.c.surface.default }]}>
        <SvgXml xml={xml} width={16} height={16} />
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  touch: {
    width: 44,
    height: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  pill: {
    width: 28,
    height: 28,
    borderRadius: 14,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
});
