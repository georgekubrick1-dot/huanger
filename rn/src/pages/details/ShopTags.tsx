import React, { useId, useState } from 'react';
import { StyleSheet, Text, View, useWindowDimensions } from 'react-native';
import { SvgXml } from 'react-native-svg';
import { Tag } from '../../../vendor/xianhuang/design-rn/src';
import { artwork } from '../../../vendor/xianhuang/design-rn/src/generated/assets';
import { getDecorativeFontFamily } from '../../../vendor/xianhuang/design-rn/src/fonts';
import { scopeSvgIds } from '../../../vendor/xianhuang/design-rn/src/svg';
import { useBiz } from '../../theme';
const layers = [
  'tag-paper',
  'tag-tint',
  'tag-outline',
  'tag-outline-second',
] as const;
export function ShopTags({ tags }: { tags: string[] }) {
  const { width, fontScale } = useWindowDimensions();
  const height = Math.ceil(Math.max(18, 14 * fontScale + 4)),
    maxHeight = 2 * height + 6;
  return (
    <View
      key={`${width}-${fontScale}-${JSON.stringify(tags)}`}
      testID="shop-tags"
      style={[s.rows, { maxHeight }]}
    >
      {tags.map(label => (
        <ShopTag key={label} label={label} height={height} limit={maxHeight} />
      ))}
    </View>
  );
}
function ShopTag({
  label,
  height,
  limit,
}: {
  label: string;
  height: number;
  limit: number;
}) {
  const [visible, setVisible] = useState(false),
    { isDark } = useBiz(),
    scope = useId().replace(/\W/g, '');
  return (
    <View
      testID={`shop-tag-${label}`}
      style={[s.item, { height }]}
      onLayout={e => {
        const l = e.nativeEvent.layout;
        setVisible(l.y + l.height <= limit);
      }}
      accessibilityElementsHidden={!visible}
      importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
    >
      {isDark ? (
        <View style={[s.paper, { height }]}>
          {layers.map((name, i) => {
            const a = artwork[name];
            if (a.kind !== 'svg') return null;
            const xml =
              i === 0
                ? a.xml.replace(/#FAF6F0/gi, '#232323')
                : i === 1
                ? a.xml.replace(/fill="#[a-f\d]+"/gi, 'fill="#4B3329"')
                : a.xml;
            return (
              <View
                key={name}
                pointerEvents="none"
                style={StyleSheet.absoluteFill}
              >
                <SvgXml
                  xml={scopeSvgIds(xml, `${scope}-${i}`)}
                  width="100%"
                  height="100%"
                  preserveAspectRatio="none"
                />
              </View>
            );
          })}
          <Text
            numberOfLines={1}
            style={[
              s.text,
              { fontFamily: getDecorativeFontFamily() ?? undefined },
            ]}
          >
            {label}
          </Text>
        </View>
      ) : (
        <Tag label={label} />
      )}
    </View>
  );
}
const s = StyleSheet.create({
  rows: { flexDirection: 'row', flexWrap: 'wrap', gap: 6, overflow: 'hidden' },
  item: { maxWidth: '100%' },
  paper: { paddingHorizontal: 6, justifyContent: 'center' },
  text: {
    fontSize: 10,
    lineHeight: 14,
    fontWeight: '700',
    includeFontPadding: false,
    color: '#C0C0C0',
  },
});
