import React from 'react';
import Svg, { Path } from 'react-native-svg';

/** 「私信」按钮上的两个气泡,和 Compose `HuangerIcons.Chats` 同一套路径(公共图标集里还没有,先放在这页)。 */
export function ChatsIcon({
  color,
  size = 16,
}: {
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
      {[
        'M9.5 5 C5.9 5 3 7.4 3 10.4 c0 1.7 0.9 3.2 2.4 4.2 L5 17 l2.6 -1.4 c0.6 0.2 1.2 0.3 1.9 0.3',
        'M21 14.5 c0 -2.6 -2.5 -4.7 -5.6 -4.7 s-5.6 2.1 -5.6 4.7 s2.5 4.7 5.6 4.7 c0.6 0 1.2 -0.1 1.7 -0.2 L19.5 20 l-0.4 -2 c1.2 -0.9 1.9 -2.1 1.9 -3.5 z',
      ].map(d => (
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
