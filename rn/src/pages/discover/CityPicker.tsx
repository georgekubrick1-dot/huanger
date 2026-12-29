import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import type { City } from '../../api';
import { useBiz } from '../../theme';
import { XhBottomSheet } from '../../ui';

/**
 * 发现页「切换城市」(0.6.18.3):底部弹层 + 一行四个的城市胶囊,城市多了在弹层里上下滑。
 * 以前用操作菜单(XhActionSheet)一城一整行、没有滚动容器,城市一多超出屏幕就滑不动,两个字占满一行也难看。
 * 当前城市用品牌色描边 + 浅底标出(读屏走 selected),不再在名字后面加「✓」。
 */
export function CityPicker({
  open,
  onClose,
  cities,
  current,
  onPick,
  testID = 'discover-city-menu',
}: {
  open: boolean;
  onClose: () => void;
  cities: readonly City[];
  current: string | undefined;
  onPick: (city: City) => void;
  testID?: string;
}) {
  const b = useBiz();
  const c = b.c;
  return (
    <XhBottomSheet
      open={open}
      onClose={onClose}
      title="切换城市"
      testID={testID}
    >
      <View style={styles.grid}>
        {cities.map((city, i) => {
          const on = city.code === current;
          return (
            <View key={city.code} style={styles.cell}>
              <Pressable
                testID={`${testID}-${i}`}
                accessibilityRole="button"
                accessibilityState={{ selected: on }}
                accessibilityLabel={city.name}
                onPress={() => {
                  onClose();
                  onPick(city);
                }}
                style={({ pressed }) => [
                  styles.chip,
                  {
                    borderRadius: b.theme.radius.md,
                    borderColor: on ? c.brand.primary : c.border.subtle,
                    backgroundColor: on
                      ? c.background.accentSoft
                      : pressed
                      ? c.surface.neutral
                      : c.background.page,
                  },
                ]}
              >
                <Text
                  numberOfLines={1}
                  style={[
                    styles.name,
                    on && styles.nameOn,
                    { color: on ? c.text.accent : c.text.primary },
                  ]}
                >
                  {city.name}
                </Text>
              </Pressable>
            </View>
          );
        })}
      </View>
    </XhBottomSheet>
  );
}

const styles = StyleSheet.create({
  grid: { flexDirection: 'row', flexWrap: 'wrap', marginHorizontal: -5 },
  cell: { width: '25%', padding: 5 },
  chip: {
    height: 40,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 6,
  },
  name: { fontSize: 14, lineHeight: 20, fontWeight: '400' },
  nameOn: { fontWeight: '600' },
});
