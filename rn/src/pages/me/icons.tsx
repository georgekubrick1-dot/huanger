import React from 'react';
import Svg, { Path } from 'react-native-svg';

/*
 * 「我的」、情报站用到、公共图标里还没有的两个,路径照 Compose `HuangerIcons.Spark` / `PhotoCamera`
 * (24×24 视框、1.7 描边、圆头圆角),只在本页组用,不进公共组件。
 */
const PATHS = {
  spark: [
    'M12 3 l1.9 5.6 L19.5 10.5 L13.9 12.4 L12 18 l-1.9 -5.6 L4.5 10.5 l5.6 -1.9 z',
    'M19 17 l0.7 2 l2 0.7 l-2 0.7 L19 22.4 l-0.7 -2 l-2 -0.7 l2 -0.7 z',
  ],
  photoCamera: [
    'M4 8 h3 l2 -2.5 h6 l2 2.5 h3 v11 H4 z',
    'M8.4 13 a3.6 3.6 0 1 0 7.2 0 a3.6 3.6 0 1 0 -7.2 0',
  ],
} as const;

export type MeIconName = keyof typeof PATHS;

export function MeIcon({
  name,
  color,
  size = 20,
}: {
  name: MeIconName;
  color: string;
  size?: number;
}) {
  return (
    <Svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
    >
      {PATHS[name].map(d => (
        <Path
          key={d}
          d={d}
          fill="none"
          stroke={color}
          strokeWidth={1.7}
          strokeLinecap="round"
          strokeLinejoin="round"
        />
      ))}
    </Svg>
  );
}
