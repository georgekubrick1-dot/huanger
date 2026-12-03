import React from 'react';
import { Pressable, StyleSheet, Text, View } from 'react-native';
import { SvgXml } from 'react-native-svg';

const orange = '#FD6715';
const cart =
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24" fill="none" stroke="white" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M2 4h3l2.4 11h11.3L21 7H6"/><circle cx="9" cy="19" r="1"/><circle cx="18" cy="19" r="1"/></svg>';

/** Mount outside the menu scroll view. bottomInset includes any overlaid host bar. */
export function ShopCartFab({
  count,
  bottomInset,
  onPress,
}: {
  count: number;
  bottomInset: number;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`本店购物车，已选${count}份`}
      onPress={onPress}
      style={[styles.button, { bottom: bottomInset + 12 }]}
    >
      <SvgXml xml={cart} width={26} height={26} />
      {count > 0 && (
        <View style={styles.badge}>
          <Text style={styles.number}>{count > 99 ? '99+' : count}</Text>
        </View>
      )}
    </Pressable>
  );
}
const styles = StyleSheet.create({
  button: {
    position: 'absolute',
    right: 12,
    width: 48,
    height: 48,
    borderRadius: 24,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: orange,
    zIndex: 2,
  },
  badge: {
    position: 'absolute',
    top: -3,
    right: -3,
    minWidth: 18,
    minHeight: 18,
    paddingHorizontal: 4,
    borderRadius: 10,
    backgroundColor: '#FFFFFF',
    borderWidth: 1,
    borderColor: orange,
    alignItems: 'center',
    justifyContent: 'center',
  },
  number: {
    fontSize: 11,
    lineHeight: 16,
    color: orange,
    fontWeight: '700',
    includeFontPadding: false,
  },
});
