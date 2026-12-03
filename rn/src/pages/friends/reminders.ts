/**
 * 晃儿提醒:消息盒子(后端推送)和本机晃儿定时提醒的送达记录合成一列,照 Compose `ReminderFeed.merge`(PlanTimeline.kt)。
 * 纯函数,单测直接跑。本机记录由原生桥给(`host.deliveredReminders()`,已按 `ReminderFeed.local` 筛过)。
 */
import type { InboxEntry } from '../../api';
import type { DeliveredReminder } from '../../bridge/host';

export type ReminderRow =
  | {
      kind: 'inbox';
      key: string;
      entry: InboxEntry;
      atMs: number | null;
    }
  | {
      kind: 'local';
      key: string;
      reminder: DeliveredReminder;
      atMs: number;
    };

/** ISO 时刻 → 毫秒;空的、认不出的为 null(同 `ReminderFeed.parse`)。 */
export function parseTime(iso: string | null | undefined): number | null {
  if (iso == null || iso.trim() === '') {
    return null;
  }
  const t = Date.parse(iso);
  return Number.isNaN(t) ? null : t;
}

/**
 * 按时间倒序合并;没时间的消息放最后(保持原顺序)。消息盒子是分页的:还没取完([inboxComplete] 为 false)时,
 * 比已取到的最早一条还早的本机提醒先不放,等往下翻取到那里再出现,免得插在后面又被新取的消息挤到中间。
 */
export function mergeReminders(
  inbox: readonly InboxEntry[],
  locals: readonly DeliveredReminder[],
  inboxComplete: boolean,
): ReminderRow[] {
  const fromInbox: ReminderRow[] = inbox.map(entry => ({
    kind: 'inbox',
    key: `i:${entry.id}`,
    entry,
    atMs: parseTime(entry.occurredAt),
  }));
  const times = fromInbox
    .map(r => r.atMs)
    .filter((t): t is number => t != null);
  const oldest = inboxComplete
    ? null
    : times.length
    ? Math.min(...times)
    : null;
  const seen = new Set<string>();
  const fromLocal: ReminderRow[] = [];
  for (const r of locals) {
    const key = `l:${r.triggerId}:${r.atMs}`;
    if (seen.has(key)) {
      continue;
    }
    seen.add(key);
    if (inboxComplete || (oldest != null && r.atMs >= oldest)) {
      fromLocal.push({ kind: 'local', key, reminder: r, atMs: r.atMs });
    }
  }
  const rows = [...fromInbox, ...fromLocal];
  const timed = rows.filter(r => r.atMs != null);
  const untimed = rows.filter(r => r.atMs == null);
  // Array.prototype.sort 是稳定的:同一时刻保持原来的先后(同 Kotlin sortedByDescending)
  timed.sort((a, b) => (b.atMs ?? 0) - (a.atMs ?? 0));
  return [...timed, ...untimed];
}

/** 本机提醒那一行的时间:毫秒转 ISO,交给 shortTime(同 Compose `Instant.ofEpochMilli(atMs).toString()`)。 */
export function isoOf(ms: number): string {
  return new Date(ms).toISOString();
}
