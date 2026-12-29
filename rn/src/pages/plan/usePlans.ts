import { useCallback, useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';
import { hostPlans } from '../../bridge/host';
import { EMPTY_PLANS, parsePlans } from './types';
import type { PlansSnapshot } from './types';

const OP_FAILED = '操作失败';
/** 改时间时填的不是以后的有效时间(RnPlans.BAD_TIME)。 */
export const BAD_TIME = 'bad_time';

/** 桥 reject 的消息就是给用户看的那句(Kotlin 已经换成「这条任务仍在执行」「请输入未来的有效时间」……)。 */
export function planError(e: unknown): string {
  const m = (e as { message?: unknown } | null)?.message;
  return typeof m === 'string' && m.trim() ? m : OP_FAILED;
}

export type PlansController = {
  plans: PlansSnapshot;
  /** 读到过一次(之前空着,不显示「还没有安排」)。 */
  loaded: boolean;
  /** 上一次改动的失败(列表顶上一行危险色字,同 Compose `ScheduleController.error`);成功一次就清掉。 */
  error: string | null;
  setError: (e: string | null) => void;
  reload: () => void;
  /** 跑一次改动(桥返回改完后的整份);成功返回 true。 */
  act: (op: () => Promise<string>) => Promise<boolean>;
};

/**
 * 安排的读与改(时间线和「重复的」共用),同 Compose 的 `ScheduleController`:挂上读一次;
 * 回到前台时重读(刚去系统设置开了准时闹钟,提示就该消失;对话里改过的计划也一起刷新);
 * 晃儿在对话里记下、改了一件事时宿主推 onPlansChange,也重读。
 */
export function usePlans(): PlansController {
  const [plans, setPlans] = useState<PlansSnapshot>(EMPTY_PLANS);
  const [loaded, setLoaded] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const alive = useRef(true);

  const reload = useCallback(() => {
    hostPlans.get().then(
      json => {
        if (alive.current) {
          setPlans(parsePlans(json));
          setLoaded(true);
        }
      },
      e => alive.current && setError(planError(e)),
    );
  }, []);

  useEffect(() => {
    alive.current = true;
    reload();
    const app = AppState.addEventListener('change', s => {
      if (s === 'active') {
        reload();
      }
    });
    const sub = hostPlans.onChange(reload);
    return () => {
      alive.current = false;
      app.remove();
      sub.remove();
    };
  }, [reload]);

  const act = useCallback(async (op: () => Promise<string>) => {
    try {
      const json = await op();
      if (alive.current) {
        setPlans(parsePlans(json));
        setLoaded(true);
        setError(null);
      }
      return true;
    } catch (e) {
      if (alive.current) {
        setError(planError(e));
      }
      return false;
    }
  }, []);

  return { plans, loaded, error, setError, reload, act };
}
