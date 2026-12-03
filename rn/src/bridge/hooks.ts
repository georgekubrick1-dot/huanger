import { useEffect, useState } from 'react';
import { host } from './host';
import type { ColorScheme, Points, Session } from './host';

/** 宿主的深浅色(跟随晃儿设置里的外观,设置一改当场推过来)。 */
export function useHostColorScheme(): ColorScheme {
  const [scheme, setScheme] = useState<ColorScheme>(() => host.colorScheme());
  useEffect(() => {
    const sub = host.onColorScheme(setScheme);
    return () => sub.remove();
  }, []);
  return scheme;
}

export function useSession(): Session {
  const [session, setSession] = useState<Session>(() => host.session());
  useEffect(() => {
    const sub = host.onSession(setSession);
    return () => sub.remove();
  }, []);
  return session;
}

/** 点数与会员:先给缓存的,再从后端刷一次;之后跟着宿主的推送变。 */
export function usePoints(): Points | null {
  const [points, setPoints] = useState<Points | null>(null);
  useEffect(() => {
    let alive = true;
    host
      .points(false)
      .then(p => alive && p && setPoints(p))
      .then(() => host.points(true))
      .then(p => alive && setPoints(p ?? null))
      .catch(() => {});
    const sub = host.onPoints(p => alive && setPoints(p));
    return () => {
      alive = false;
      sub.remove();
    };
  }, []);
  return points;
}
