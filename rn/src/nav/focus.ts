/**
 * 打开对话时定位到哪条消息的「定位串」(纯函数,0.6.17),和 Kotlin `ChatFocus` 同一套写法:
 * 用 `|` 隔开的几个候选,按先后试,第一个在对话里找得到的算数。
 * - `run:<运行编号>`:那一轮(运行编号 = 那一轮的 runKey;记下的事带 runId,计划带 originRun);
 *   固定提醒送达那一轮是 `reminder:<计划编号>:<到点毫秒>`。
 * - `trigger:<计划编号>`:这个计划最近一次送达的提醒,没有就最近一次没跑成/待确认的那一轮。
 * - `text:<原文>`:晃儿说过、含这段原文的那一条(提醒原文常被建它的那条回复原样引用)。
 * - `near:<毫秒>`:离这个时刻最近的晃儿那条(旧条目没记来源那一轮时按创建时间兜底)。
 * 宿主找不到时打开对话、停在末尾,并提示「原消息已不在」。
 */
import type { DeliveredReminder } from '../bridge/host';

export const focusRun = (id: string | null | undefined): string | null =>
  id && id.trim() ? `run:${id.trim()}` : null;

export const focusTrigger = (id: string | null | undefined): string | null =>
  id && id.trim() ? `trigger:${id.trim()}` : null;

/** 拼定位串;空的丢掉、重复的只留一个,一个都没有为 null。 */
export function focusOf(
  ...candidates: Array<string | null | undefined>
): string | null {
  const seen: string[] = [];
  candidates.forEach(c => {
    const t = c?.trim();
    if (t && t.includes(':') && t.slice(t.indexOf(':') + 1).trim() !== '') {
      if (!seen.includes(t)) {
        seen.push(t);
      }
    }
  });
  return seen.length ? seen.join('|') : null;
}

/** 原文定位串:去掉分隔符、压掉空白,取前 40 个字(和 Kotlin `ChatFocus.text` 一致)。 */
export function focusText(t: string | null | undefined): string | null {
  const v = (t ?? '')
    .replace(/\|/g, ' ')
    .replace(/\s+/g, '')
    .trim()
    .slice(0, 40);
  return v.length >= 2 ? `text:${v}` : null;
}

export const focusNear = (ms: number | null | undefined): string | null =>
  ms != null && ms > 0 ? `near:${ms}` : null;

/**
 * 晃儿通知里一条本机提醒(0.7.2.1):先建它的那一轮(`originRun`),再按提醒原文找建它时那条回复,
 * 再退到 0.6.17 前写进对话的送达轮、这个计划最近一次。0.6.17 起提醒不写进对话,只有后两个时永远定位不到。
 */
export function reminderFocus(r: DeliveredReminder): string | null {
  return focusOf(
    focusRun(r.originRun),
    focusText(r.text),
    focusRun(`reminder:${r.triggerId}:${r.atMs}`),
    focusTrigger(r.triggerId),
  );
}
