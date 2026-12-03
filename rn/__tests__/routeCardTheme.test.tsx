import React from 'react';
import Renderer, { act } from 'react-test-renderer';
import { Dimensions } from 'react-native';
import { Mask, FeGaussianBlur, Image as SvgImage } from 'react-native-svg';
import type { RouteItem } from '../src/api';
import { DiscoverRouteCard } from '../src/pages/discover/libCards';
import { XhThemeProvider } from '../src/theme';
import { MiniRouteCard } from '../src/ui';
import { allText, pressable, flatStyle } from './helpers';

it.each(
  [375, 411, 480].flatMap(viewport =>
    [null, { min: 8800, max: 8800 }].map(displayPrice => ({
      viewport,
      displayPrice,
    })),
  ),
)(
  '路线卡 $viewport dp / 价格 $displayPrice：明暗纸张比例、蒙版与交互保持一致',
  async ({ viewport, displayPrice }) => {
    const window = Dimensions.get('window');
    const getDimensions = Dimensions.get.bind(Dimensions);
    const dimensions = jest
      .spyOn(Dimensions, 'get')
      .mockImplementation(name =>
        name === 'window'
          ? { ...window, width: viewport }
          : getDimensions(name),
      );
    const route = {
      id: 'theme-route',
      title: '周六下午武汉半日：黄鹤楼→户部巷→江汉路',
      cityName: '武汉',
      coverUrl: 'https://example.test/route-cover.jpg',
      nodes: [{ title: '江汉关' }, { title: '江滩' }],
      tags: [],
      memberCount: 2,
      maxParticipants: 4,
      memberAvatarUrls: [],
      displayPrice,
    } as unknown as RouteItem;
    const open = jest.fn();
    const favorite = { on: false, busy: false, onPress: jest.fn() };
    const texts: string[] = [];
    const shapes: unknown[] = [];
    for (const scheme of ['light', 'dark'] as const) {
      let tree!: Renderer.ReactTestRenderer;
      await act(async () => {
        tree = Renderer.create(
          <XhThemeProvider scheme={scheme}>
            <DiscoverRouteCard
              route={route}
              favorite={favorite}
              onPress={open}
            />
          </XhThemeProvider>,
        );
      });
      try {
        expect(tree.root.findAllByType(MiniRouteCard)).toHaveLength(1);
        const card = pressable(tree.root, 'mini-route-theme-route');
        await act(async () => {
          card.props.onLayout({
            nativeEvent: { layout: { width: (viewport * 686) / 750 } },
          });
        });
        const mask = tree.root
          .findAllByType(Mask)
          .find(node => node.props.id === 'paper-mask-theme-route')!;
        expect(mask.props.maskType).toBe('alpha');
        const maskImage = mask.findByType(SvgImage);
        expect(maskImage.props.width).toBeCloseTo((viewport * 340) / 750);
        expect(
          tree.root.findByType(FeGaussianBlur).props.stdDeviation,
        ).toBeCloseTo((viewport * 8) / 750);
        const cardStyle = flatStyle(card);
        expect(cardStyle.shadowOpacity ?? 0).toBe(0);
        const caption = tree.root.findByProps({
          testID: 'mini-route-theme-route-caption',
        });
        const scale = Dimensions.get('window').width / 375;
        expect(cardStyle.height).toBeCloseTo(163 * scale);
        expect(flatStyle(caption)).toMatchObject({
          right: 169 * scale,
          bottom: 5.5 * scale,
          overflow: 'hidden',
        });
        const title = caption.findByProps({ children: route.title });
        expect(title.props.numberOfLines).toBe(2);
        const paper = tree.root.findByProps({
          testID: 'mini-route-theme-route-paper-art',
        });
        expect(flatStyle(paper)).toMatchObject({
          width: 170 * scale,
          right: -scale,
          top: -scale,
          bottom: -scale,
        });
        expect(flatStyle(paper).borderRadius).toBeUndefined();
        expect(flatStyle(paper).borderTopRightRadius).toBeUndefined();
        expect(paper.props.height).toBeCloseTo(maskImage.props.height);
        expect(paper.props.width).toBeCloseTo(maskImage.props.width);
        const { width, height, left, right, top } = flatStyle(paper);
        // 小程序 darkmode:false：深色系统下路线卡整张照浅色画，纸张、底色、收藏心都不换。
        shapes.push({
          width,
          height,
          left,
          right,
          top,
          cardBg: cardStyle.backgroundColor,
          paperArt: paper.findByType(SvgImage).props.opacity,
          heart: flatStyle(
            tree.root.findByProps({
              testID: 'mini-route-theme-route-favorite',
            }).children[0] as Renderer.ReactTestInstance,
          ),
        });
        texts.push(allText(tree.root));
        expect(allText(tree.root)).toContain('江汉关 · 江滩');
        await act(async () => {
          pressable(tree.root, 'mini-route-theme-route').props.onPress();
        });
        await act(async () => {
          pressable(
            tree.root,
            'mini-route-theme-route-favorite',
          ).props.onPress();
        });
      } finally {
        await act(async () => tree.unmount());
      }
    }
    expect(texts[0]).toBe(texts[1]);
    expect(shapes[0]).toEqual(shapes[1]);
    expect(open).toHaveBeenCalledTimes(2);
    expect(favorite.onPress).toHaveBeenCalledTimes(2);
    dimensions.mockRestore();
  },
);
