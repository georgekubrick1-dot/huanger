/**
 * 选图与上传(头像、投稿图片),照 Compose 的 `rememberImagePicker` + `BizPages.uploadAvatar / uploadTipImage`。
 * 选图、压 JPEG、直传都在原生侧(`RnMember.kt`),这里只拿到 App 缓存里的 `file://` 地址和上传后的 mediaId。
 */
import { host } from '../../bridge/host';
import type { UploadPurpose } from '../../bridge/host';
import { BizError, asBizError, badResponse, errorOf } from '../../api/errors';

/** 选一张图;取消为 null。读不出时抛错(message「读不出这张图片」,直接 toast)。 */
export async function pickPicture(): Promise<string | null> {
  try {
    return await host.pickImage();
  } catch (e) {
    throw new BizError(0, 'READ_FAILED', asBizError(e).message);
  }
}

/** 拍一张;取消为 null。没有相机、读不出时抛错(message 直接 toast)。 */
export async function takePicture(): Promise<string | null> {
  try {
    return await host.takePhoto();
  } catch (e) {
    throw new BizError(0, 'READ_FAILED', asBizError(e).message);
  }
}

/** 把选好的图传到后端,返回 mediaId;失败抛 BizError(文案经 errorText,和 Compose 一样)。 */
export async function uploadPicked(
  uri: string,
  purpose: UploadPurpose,
): Promise<string> {
  let res;
  try {
    res = await host.uploadImage(uri, purpose);
  } catch (e) {
    throw new BizError(0, 'BAD_REQUEST', asBizError(e).message);
  }
  if (res.status < 200 || res.status > 299) {
    throw errorOf(res.status, res.body);
  }
  let id: unknown;
  try {
    id = (JSON.parse(res.body) as { mediaId?: unknown }).mediaId;
  } catch {
    id = null;
  }
  if (typeof id !== 'string' || id === '') {
    throw badResponse();
  }
  return id;
}
