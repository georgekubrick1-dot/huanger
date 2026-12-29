import React from 'react';
import { Image, Pressable, StyleSheet, Text, View } from 'react-native';
import { SvgXml } from 'react-native-svg';
import levelPaper from '../../../assets/discover/level-paper.json';
import { normalizeLevelText } from '../../biz/levelLabel';
import { Avatar } from '../../ui/media';
import { XhIcon } from '../../ui/icons';
import { useDiscoverAppearance } from './appearance';
import type { BuddyFollow } from './libCards';

/** Figma 09/10（11/16 导出稿）：72pt 紧凑行；资料与关注各自独立触控，不叠盖头像或昵称。 */
export function CompactBuddyCard({
  id,
  name,
  avatarUrl,
  tags,
  bio,
  onPress,
  follow,
  testID,
  scale = 1,
}: {
  id: string;
  name: string;
  avatarUrl: string | null;
  tags: string[];
  bio?: string | null;
  onPress: () => void;
  follow?: BuddyFollow;
  testID?: string;
  scale?: number;
}) {
  const styles = buddyStyles(scale);
  const m = useDiscoverAppearance();
  return (
    <View
      testID={testID ? `${testID}-card` : undefined}
      style={[styles.card, { backgroundColor: m.color.surface }]}
    >
      <Pressable
        testID={testID}
        accessibilityRole="button"
        accessibilityLabel={`查看${name}的主页`}
        onPress={onPress}
        style={styles.profile}
      >
        <Avatar size={44 * scale} seed={id} name={name} url={avatarUrl} />
        <View style={styles.copy}>
          <View style={styles.nameRow}>
            <Text
              numberOfLines={1}
              style={[styles.name, { color: m.color.text }]}
            >
              {name || '晃友'}
            </Text>
            {tags[0] ? (
              <View
                testID={testID ? `${testID}-level` : undefined}
                style={styles.level}
              >
                <View style={styles.paper} pointerEvents="none">
                  <SvgXml
                    xml={levelPaper[m.isDark ? 'dark' : 'light']}
                    width={PAPER_W * scale}
                    height={PAPER_H * scale}
                  />
                </View>
                <Image
                  fadeDuration={0}
                  source={require('../../../assets/discover/level-emblem.png')}
                  style={styles.emblem}
                  accessible={false}
                />
                <Text
                  style={[
                    styles.levelText,
                    m.isDark ? styles.levelDark : styles.levelLight,
                    { color: m.isDark ? m.color.text : m.color.secondary },
                  ]}
                >
                  {normalizeLevelText(tags[0])}
                </Text>
              </View>
            ) : null}
          </View>
          <Text
            numberOfLines={1}
            style={[styles.bio, { color: m.color.secondary }]}
          >
            {bio?.trim() ? bio : '他还没有编写个性签名'}
          </Text>
        </View>
      </Pressable>
      {follow ? (
        <Pressable
          testID={testID ? `${testID}-follow` : undefined}
          accessibilityRole="button"
          accessibilityLabel={follow.label}
          accessibilityState={{ selected: follow.on, busy: follow.busy }}
          disabled={follow.busy}
          onPress={follow.onPress}
          style={[styles.follow, follow.busy && styles.busy]}
        >
          {!follow.on ? (
            <XhIcon
              name="plus"
              size={12 * scale}
              color={m.color.brand}
              testID={testID ? `${testID}-follow-plus` : undefined}
            />
          ) : null}
          <Text
            numberOfLines={1}
            style={[
              styles.followText,
              { color: follow.on ? m.color.secondary : m.color.brand },
            ]}
          >
            {follow.label}
          </Text>
        </Pressable>
      ) : null}
    </View>
  );
}
export function buddyStyles(scale: number) {
  const dimensions = new Set([
    'minHeight',
    'minWidth',
    'width',
    'height',
    'padding',
    'borderRadius',
    'gap',
    'fontSize',
    'lineHeight',
    'left',
    'top',
  ]);
  return Object.fromEntries(
    Object.entries(baseStyles).map(([key, style]) => [
      key,
      Object.fromEntries(
        Object.entries(style).map(([prop, value]) => [
          prop,
          dimensions.has(prop) && typeof value === 'number'
            ? value * scale
            : value,
        ]),
      ),
    ]),
  ) as typeof baseStyles;
}
/** 等级徽章按 11/16 导出稿放大 1.15 倍（旧 44×22 → 50.6×25.3），纸张胶囊、徽标、L 字同比。 */
const BADGE = 1.15;
const PAPER_W = 33 * BADGE;
const PAPER_H = 18.3273 * BADGE;
const baseStyles = StyleSheet.create({
  card: {
    minHeight: 72,
    padding: 12,
    borderRadius: 12,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  profile: {
    flex: 1,
    minWidth: 0,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  copy: { flex: 1, minWidth: 0, minHeight: 48, gap: 4 },
  nameRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
    minHeight: 26,
  },
  name: {
    flexShrink: 1,
    fontSize: 14,
    lineHeight: 20,
    fontWeight: '600',
    includeFontPadding: false,
  },
  bio: {
    fontSize: 12,
    lineHeight: 18,
    minHeight: 18,
    includeFontPadding: false,
  },
  level: { width: 44 * BADGE, height: 22 * BADGE, flexShrink: 0 },
  paper: {
    position: 'absolute',
    left: 11 * BADGE,
    top: 2 * BADGE,
    width: PAPER_W,
    height: PAPER_H,
  },
  emblem: {
    position: 'absolute',
    width: 22 * BADGE,
    height: 22 * BADGE,
    left: 0,
    top: 0,
  },
  levelDark: { fontWeight: '500' },
  levelLight: { fontFamily: 'LXGWWenKaiTC', fontWeight: '700' },
  levelText: {
    position: 'absolute',
    left: 26 * BADGE,
    top: 3.7 * BADGE,
    fontSize: 10 * BADGE,
    lineHeight: 14 * BADGE,
    includeFontPadding: false,
  },
  follow: {
    flexDirection: 'row',
    gap: 2,
    minWidth: 64,
    minHeight: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  followText: { fontSize: 12, lineHeight: 18 },
  busy: { opacity: 0.5 },
});
