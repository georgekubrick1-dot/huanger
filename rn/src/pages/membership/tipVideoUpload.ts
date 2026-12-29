/**
 * 干饭雷达投稿视频的分片上传(docs/tips.md 4.2),照小程序 `dining-video-upload.ts`:
 * 建会话(同一 requestKey 重复调用拿到同一条) → 只补没传的片(断点续传) → 每片向后端要签名地址、经桥按句柄读原片 PUT 到 OSS
 * → complete 合并,之后后端 ffprobe 核实时长、转预览,页面轮询到 READY 才能提交。整段视频不进 JS 内存。
 */
import { BizError, bizApi } from '../../api';
import type { TipVideoSession } from '../../api';
import { host } from '../../bridge/host';

/** 一次向后端要几片的签名地址(后端上限 100;地址 30 分钟有效,慢网时少要几片)。 */
const SIGN_BATCH = 20;

export type VideoUploadInput = {
  handle: string;
  requestKey: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  /** 已建过会话(续传)时给。 */
  videoId: string | null;
};

/**
 * 传完返回 complete 之后的会话(一般是 PROCESSING);[alive] 为假时停下(删掉、离开页面)。
 * [progress] 收 0–100;[created] 建好会话后马上报 videoId(以便续传、删除)。失败抛 BizError(message 给用户看)。
 */
export async function uploadTipVideo(
  v: VideoUploadInput,
  alive: () => boolean,
  progress: (pct: number) => void,
  created: (videoId: string) => void,
): Promise<TipVideoSession> {
  const stop = () => {
    if (!alive()) {
      throw new BizError(0, 'CANCELLED', '上传已取消');
    }
  };
  let s = v.videoId
    ? await bizApi.tipVideo(v.videoId)
    : await bizApi.createTipVideo({
        requestKey: v.requestKey,
        fileName: v.fileName,
        mimeType: v.mimeType,
        sizeBytes: v.sizeBytes,
      });
  stop();
  created(s.videoId);
  if (s.state !== 'UPLOADING') {
    if (s.state === 'REMOVED') {
      throw new BizError(0, 'VIDEO_REMOVED', '视频上传已失效，请重新选择');
    }
    return s;
  }
  if (s.partSizeBytes <= 0 || s.totalParts <= 0) {
    throw new BizError(0, 'BAD_RESPONSE', '视频上传会话无效，请重试');
  }
  const done = new Set(s.uploadedParts);
  const report = () =>
    progress(Math.min(99, Math.floor((done.size / s.totalParts) * 100)));
  report();
  const todo: number[] = [];
  for (let n = 1; n <= s.totalParts; n++) {
    if (!done.has(n)) {
      todo.push(n);
    }
  }
  while (todo.length > 0) {
    stop();
    const batch = todo.splice(0, SIGN_BATCH);
    const signed = await bizApi.signTipVideoParts(s.videoId, batch);
    for (const n of batch) {
      stop();
      const part = signed.find(p => p.partNumber === n);
      if (!part) {
        throw new BizError(0, 'BAD_RESPONSE', '视频分片地址无效，请重试');
      }
      let res;
      try {
        res = await host.uploadVideoPart(
          v.handle,
          n,
          s.partSizeBytes,
          part.url,
        );
      } catch {
        throw new BizError(0, 'READ_FAILED', '本机视频已失效，请重新选择');
      }
      if (res.status === -1) {
        throw new BizError(0, 'READ_FAILED', '本机视频读不出来，请重新选择');
      }
      if (res.status === 0) {
        throw new BizError(0, 'NETWORK', '视频传输中断，可点重试续传');
      }
      if (res.status < 200 || res.status > 299) {
        throw new BizError(
          res.status,
          'UPLOAD_FAILED',
          '视频分片上传失败，请重试',
        );
      }
      done.add(n);
      report();
    }
  }
  stop();
  s = await bizApi.completeTipVideo(s.videoId);
  progress(100);
  return s;
}

/** 后端处理状态的说法(小程序 videoView.statusText 的对应版)。 */
export function videoStatusText(
  state: string,
  failReason: string | null,
): string {
  switch (state) {
    case 'LOCAL':
      return '等待上传';
    case 'UPLOADING':
      return '正在上传';
    case 'PROCESSING':
      return '上传完成，正在核实时长';
    case 'READY':
      return '视频已确认';
    case 'REMOVED':
      return '视频已失效，请重新选择';
    default:
      return failReason || '视频上传未完成，可重试';
  }
}

/** 1:05 这样的时长。 */
export function durationText(ms: number | null | undefined): string {
  if (ms == null || ms <= 0) {
    return '';
  }
  const s = Math.round(ms / 1000);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}
