import { useCallback, useEffect, useRef, useState } from 'react';
import { bizApi, errorText } from '../../api';
import type { FavoriteType } from '../../api';
import { toast } from '../../ui';

export type FavoriteState = { on: boolean; busy: boolean; known: boolean };

/**
 * 详情页顶栏的收藏心,同 Compose `FavoriteToggle`:挂上先查一次状态;点了先改界面,失败改回来并提示原因;
 * 请求在途时不重复点;成功提示「已收藏」「已取消收藏」。
 */
export function useFavorite(
  type: FavoriteType,
  id: string,
): {
  state: FavoriteState;
  toggle: (title?: string | null, cover?: string | null) => void;
} {
  const [state, setState] = useState<FavoriteState>({
    on: false,
    busy: false,
    known: false,
  });
  const ref = useRef(state);
  ref.current = state;
  const alive = useRef(true);
  useEffect(() => {
    alive.current = true;
    bizApi.favoriteStatus(type, id).then(
      on => alive.current && setState(s => ({ ...s, on, known: true })),
      () => {},
    );
    return () => {
      alive.current = false;
    };
  }, [type, id]);
  const toggle = useCallback(
    (title?: string | null, cover?: string | null) => {
      const s = ref.current;
      if (s.busy) {
        return;
      }
      const target = !s.on;
      const next = { ...s, on: target, busy: true };
      ref.current = next;
      setState(next);
      bizApi.setFavorite(type, id, target, title, cover).then(
        () => {
          if (alive.current) {
            setState(x => ({ ...x, on: target, busy: false, known: true }));
          }
          toast(target ? '已收藏' : '已取消收藏');
        },
        e => {
          if (alive.current) {
            setState(x => ({ ...x, on: !target, busy: false, known: true }));
          }
          toast(errorText(e));
        },
      );
    },
    [type, id],
  );
  return { state, toggle };
}
