import React, { useEffect, useState } from 'react';
import {
  Image,
  Modal,
  Pressable,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  View,
  useWindowDimensions,
} from 'react-native';
import { host } from '../../bridge/host';
import { nav } from '../../nav';
import { XhDialog, XhIcon, toast } from '../../ui';
import {
  campaignApi,
  enrollErrorText,
  normalizeName,
  requiresAutoShare,
} from './campaignModel';
import type { CampaignCurrent, School } from './campaignModel';

/**
 * 报名浮层(活动开发文档 4.4),样式照设计稿 Group_18「快来报名」:霓虹框底图 + 姓名 / 电话(+获取验证码) / 验证码 / 学校四行 + 「立即报名」。
 * 底图 enroll_panel.webp 由设计稿 SVG 扩展为四行(1122×1553,坐标按 840×1162 量取),文字和输入框叠在图上。
 * 姓名、电话由报名人自己填(电话明文显示,不用账号绑定的号,统一通过短信验证码核验);学校搜索、路书自动分享开关(活动要求时)、同意勾选,提交前确认学校。成功后交给 [onEnrolled]。
 */
const PANEL = require('../../../assets/campaign/enroll_panel.webp');
const PW = 840;
const PH = 1162;

/** 设计稿里四行输入框的可写区域(分隔线右边到框右沿,840 宽坐标) */
const FIELD_X = 222;
const FIELD_R = 712;
const PHONE_R = 508;
const CODE_BTN_X = 516;
const CODE_BTN_W = 192;
const FIELDS = { name: 422, phone: 534, code: 646, school: 758 };
const FIELD_H = 78;
/** 大陆手机号与短信验证码(4–8 位数字):报名人自己填,后端同样校验 */
const PHONE = /^1[3-9]\d{9}$/;
const CODE = /^\d{4,8}$/;
const RESEND_SEC = 60;

export function EnrollSheet({
  open,
  cur,
  onClose,
  onEnrolled,
}: {
  open: boolean;
  cur: CampaignCurrent;
  onClose: () => void;
  onEnrolled: () => void;
}) {
  const { width, height } = useWindowDimensions();
  const [name, setName] = useState('');
  const [phone, setPhone] = useState('');
  const [phoneCode, setPhoneCode] = useState('');
  const [cooldown, setCooldown] = useState(0);
  const [sendingCode, setSendingCode] = useState(false);
  const [q, setQ] = useState('');
  const [school, setSchool] = useState<School | null>(null);
  const [hits, setHits] = useState<School[]>([]);
  /** 这届活动要求打开自动分享时才显示开关、关着不能提交(按活动配置)。 */
  const needAuto = requiresAutoShare(cur.campaign);
  const [autoShare, setAutoShare] = useState(cur.autoShare === true);
  const [agreed, setAgreed] = useState(false);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    if (cooldown <= 0) {
      return;
    }
    const timer = setInterval(() => {
      setCooldown(s => (s <= 1 ? 0 : s - 1));
    }, 1000);
    return () => clearInterval(timer);
  }, [cooldown]);

  useEffect(() => {
    if (school && q === school.name) {
      return;
    }
    const text = q.trim();
    if (text === '') {
      setHits([]);
      return;
    }
    let alive = true;
    const t = setTimeout(() => {
      campaignApi
        .schools(text)
        .then(list => alive && setHits(list))
        .catch(() => alive && setHits([]));
    }, 300);
    return () => {
      alive = false;
      clearTimeout(t);
    };
  }, [q, school]);

  const okName = normalizeName(name);
  const okPhone = PHONE.test(phone);
  const okCode = CODE.test(phoneCode);
  const canSubmit =
    okName != null &&
    okPhone &&
    okCode &&
    school != null &&
    (autoShare || !needAuto) &&
    agreed;

  const pick = (s: School) => {
    setSchool(s);
    setQ(s.name);
    setHits([]);
  };

  const sendCode = async () => {
    if (sendingCode || cooldown > 0) {
      return;
    }
    if (!okPhone) {
      toast(phone === '' ? '请填写手机号' : '请填写正确的 11 位手机号');
      return;
    }
    setSendingCode(true);
    try {
      const r = await campaignApi.sendPhoneCode(cur.campaign.id, phone);
      setCooldown(
        r.resendAfterSec > 0 ? Math.ceil(r.resendAfterSec) : RESEND_SEC,
      );
      toast('验证码已发送');
    } catch (e) {
      toast(enrollErrorText(e));
    } finally {
      setSendingCode(false);
    }
  };

  /** 设计稿按钮外观常亮;同时挂 accessibilityState/disabled 属性并保留点击缺项提示 */
  const tryEnroll = () => {
    if (okName == null) {
      toast(
        name.trim() === ''
          ? '请填写姓名'
          : '姓名要 2–20 个字，只能用中文、英文字母和「·」',
      );
    } else if (!okPhone) {
      toast(phone === '' ? '请填写手机号' : '请填写正确的 11 位手机号');
    } else if (!okCode) {
      toast(phoneCode === '' ? '请填写短信验证码' : '请填写正确的短信验证码');
    } else if (school == null) {
      toast('请从搜索结果里选择学校');
    } else if (needAuto && !autoShare) {
      toast('报名需要先打开「路书自动分享」');
    } else if (!agreed) {
      toast('请先阅读并同意赛事公告和个人信息收集说明');
    } else {
      setConfirm(true);
    }
  };

  const submit = async () => {
    if (!okName || !okPhone || !okCode || !school || (needAuto && !autoShare)) {
      return;
    }
    setBusy(true);
    try {
      await campaignApi.enroll(cur.campaign.id, {
        name: okName,
        phone,
        phoneCode,
        schoolId: school.id,
        ...(needAuto ? { autoShare: true as const } : {}),
      });
      setConfirm(false);
      onEnrolled();
    } catch (e) {
      setConfirm(false);
      toast(enrollErrorText(e));
    } finally {
      setBusy(false);
    }
  };

  const pw = Math.min(width - 8, 460);
  const u = pw / PW;
  const fieldBox = (top: number, right = FIELD_R) => ({
    left: FIELD_X * u,
    width: (right - FIELD_X) * u,
    top: top * u,
    height: FIELD_H * u,
  });
  const fieldText = { fontSize: 30 * u };
  const manual = q.trim();
  const showHits = school == null && manual !== '';
  const codeDisabled = sendingCode || cooldown > 0;
  const codeBtnLabel = sendingCode
    ? '发送中…'
    : cooldown > 0
    ? `${cooldown}s`
    : '获取验证码';

  return (
    <>
      <Modal
        visible={open && !confirm}
        transparent
        animationType="fade"
        statusBarTranslucent
        navigationBarTranslucent
        onRequestClose={onClose}
      >
        <View style={styles.root}>
          <Pressable
            testID="enroll-sheet-backdrop"
            accessibilityLabel="关闭报名参赛"
            accessibilityRole="button"
            onPress={onClose}
            style={[StyleSheet.absoluteFill, styles.scrim]}
          />
          <ScrollView
            style={styles.fill}
            contentContainerStyle={[styles.center, { minHeight: height }]}
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
          >
            <View
              testID="enroll-sheet"
              accessibilityViewIsModal
              accessibilityLabel="报名参赛"
              style={{ width: pw, height: PH * u }}
            >
              <Image
                source={PANEL}
                style={[styles.abs, { width: pw, height: PH * u }]}
                accessibilityIgnoresInvertColors
              />
              <Pressable
                testID="enroll-close"
                accessibilityRole="button"
                accessibilityLabel="关闭"
                onPress={onClose}
                style={[
                  styles.abs,
                  { left: 680 * u, top: 84 * u, width: 92 * u, height: 92 * u },
                ]}
              />

              <TextInput
                testID="enroll-name"
                value={name}
                onChangeText={t => setName(t.slice(0, 30))}
                placeholder="姓名"
                placeholderTextColor={P.placeholder}
                selectionColor={P.lime}
                cursorColor={P.lime}
                style={[
                  styles.abs,
                  styles.field,
                  fieldText,
                  fieldBox(FIELDS.name),
                ]}
              />

              <TextInput
                testID="enroll-phone"
                value={phone}
                onChangeText={t =>
                  setPhone(t.replace(/[^\d]/g, '').slice(0, 11))
                }
                placeholder="电话"
                placeholderTextColor={P.placeholder}
                keyboardType="phone-pad"
                maxLength={11}
                selectionColor={P.lime}
                cursorColor={P.lime}
                style={[
                  styles.abs,
                  styles.field,
                  fieldText,
                  fieldBox(FIELDS.phone, PHONE_R),
                ]}
              />

              <Pressable
                testID="enroll-send-code"
                accessibilityRole="button"
                accessibilityLabel={codeBtnLabel}
                accessibilityState={{ disabled: codeDisabled }}
                disabled={codeDisabled}
                onPress={sendCode}
                style={[
                  styles.abs,
                  styles.center,
                  styles.codeBtn,
                  codeDisabled ? styles.codeBtnDisabled : null,
                  {
                    left: CODE_BTN_X * u,
                    top: (FIELDS.phone + 12) * u,
                    width: CODE_BTN_W * u,
                    height: (FIELD_H - 24) * u,
                    borderRadius: 10 * u,
                  },
                ]}
              >
                <Text
                  numberOfLines={1}
                  adjustsFontSizeToFit
                  style={[
                    styles.codeBtnText,
                    codeDisabled ? styles.codeBtnTextDisabled : null,
                    { fontSize: 23 * u },
                  ]}
                >
                  {codeBtnLabel}
                </Text>
              </Pressable>

              <TextInput
                testID="enroll-phone-code"
                value={phoneCode}
                onChangeText={t =>
                  setPhoneCode(t.replace(/[^\d]/g, '').slice(0, 8))
                }
                placeholder="短信验证码"
                placeholderTextColor={P.placeholder}
                keyboardType="number-pad"
                maxLength={8}
                selectionColor={P.lime}
                cursorColor={P.lime}
                style={[
                  styles.abs,
                  styles.field,
                  fieldText,
                  fieldBox(FIELDS.code),
                ]}
              />

              <TextInput
                testID="enroll-school"
                value={q}
                onChangeText={t => {
                  setQ(t.slice(0, 40));
                  setSchool(null);
                }}
                placeholder="学校（提交后不能修改）"
                placeholderTextColor={P.placeholder}
                selectionColor={P.lime}
                cursorColor={P.lime}
                style={[
                  styles.abs,
                  styles.field,
                  fieldText,
                  fieldBox(FIELDS.school),
                ]}
              />

              <Pressable
                testID="enroll-submit"
                accessibilityRole="button"
                accessibilityLabel="立即报名"
                accessibilityState={{ disabled: !canSubmit }}
                onPress={tryEnroll}
                style={[
                  styles.abs,
                  styles.center,
                  {
                    left: 130 * u,
                    top: 894 * u,
                    width: 580 * u,
                    height: 122 * u,
                  },
                ]}
              >
                <Text style={[styles.btnText, { fontSize: 70 * u }]}>
                  立即报名
                </Text>
              </Pressable>

              {showHits ? (
                <View
                  style={[
                    styles.abs,
                    styles.hits,
                    {
                      left: 112 * u,
                      width: 606 * u,
                      top: (FIELDS.school + FIELD_H + 10) * u,
                      maxHeight: 300 * u,
                    },
                  ]}
                >
                  <ScrollView
                    keyboardShouldPersistTaps="handled"
                    nestedScrollEnabled
                  >
                    {hits.map(s => (
                      <Pressable
                        key={s.id}
                        testID={`enroll-school-${s.id}`}
                        accessibilityRole="button"
                        onPress={() => pick(s)}
                        style={styles.hit}
                      >
                        <Text style={styles.hitText}>{s.name}</Text>
                      </Pressable>
                    ))}
                    {hits.length === 0 ? (
                      <View testID="enroll-school-none" style={styles.hit}>
                        <Text style={[styles.hitText, styles.dim]}>
                          没有找到这所学校，本次比赛只收武汉的高校
                        </Text>
                      </View>
                    ) : null}
                  </ScrollView>
                </View>
              ) : null}
            </View>

            <View style={[styles.below, { width: pw - 60 * u }]}>
              {needAuto ? (
                <Pressable
                  testID="enroll-auto-share"
                  accessibilityRole="switch"
                  accessibilityState={{ checked: autoShare }}
                  onPress={() => setAutoShare(x => !x)}
                  style={styles.autoCard}
                >
                  <View style={styles.grow}>
                    <Text style={styles.autoTitle}>路书自动分享</Text>
                    <Text style={styles.note}>
                      本届参赛需要打开：办成的任务生成路书后自动分享到路书广场。报名后关闭，本届报名和积分作废、本届不能再报名
                    </Text>
                  </View>
                  <View
                    style={[
                      styles.track,
                      {
                        backgroundColor: autoShare ? P.lime : P.trackOff,
                      },
                    ]}
                  >
                    <View
                      style={[styles.thumb, autoShare ? styles.thumbOn : null]}
                    />
                  </View>
                </Pressable>
              ) : null}

              <Pressable
                testID="enroll-agree"
                accessibilityRole="checkbox"
                accessibilityState={{ checked: agreed }}
                onPress={() => setAgreed(x => !x)}
                style={styles.row}
              >
                <View
                  style={[
                    styles.box,
                    agreed
                      ? { borderColor: P.lime, backgroundColor: P.lime }
                      : { borderColor: P.note },
                  ]}
                >
                  {agreed ? (
                    <XhIcon name="check" size={14} color={P.ink} />
                  ) : null}
                </View>
                <Text style={[styles.note, styles.grow]}>
                  我已阅读并同意
                  <Text
                    testID="enroll-rules-link"
                    style={styles.link}
                    onPress={() => {
                      // 浮层盖在页面之上:先收起再打开规则页,填过的内容保留,返回后再点「立即报名」接着填
                      onClose();
                      nav.openRn('XhCampaignRules');
                    }}
                  >
                    赛事公告
                  </Text>
                  和
                  <Text
                    style={styles.link}
                    onPress={() =>
                      cur.campaign.privacyUrl &&
                      host.openExternal(cur.campaign.privacyUrl)
                    }
                  >
                    个人信息收集说明
                  </Text>
                </Text>
              </Pressable>
              <Text style={styles.note}>
                仅限在校大学生参赛，领奖时需出示学生证；一个手机号只能报名一次；榜单会公开显示你的昵称，点赞成绩同时计入学校榜。
              </Text>
            </View>
          </ScrollView>
        </View>
      </Modal>
      <XhDialog
        open={open && confirm}
        onClose={() => setConfirm(false)}
        title="确认学校"
        message={`学校提交后不能修改，确认是 ${school?.name ?? ''} 吗？`}
        confirmLabel="确认报名"
        busy={busy}
        onConfirm={submit}
        testID="enroll-confirm"
      />
    </>
  );
}

/** 设计稿用色:深紫底、荧光黄绿、白字 */
const P = {
  text: '#ffffff',
  placeholder: 'rgba(255,255,255,0.72)',
  lime: '#D0F60B',
  ink: '#0B0420',
  note: 'rgba(255,255,255,0.78)',
  hitsBg: '#1B0A4A',
  hitsBorder: '#8B4DFF',
  codeBtnBg: 'rgba(208,246,11,0.16)',
  codeBtnBorder: '#D0F60B',
  codeBtnOffBg: 'rgba(255,255,255,0.10)',
  codeBtnOffBorder: 'rgba(255,255,255,0.28)',
  autoBg: 'rgba(27,10,74,0.86)',
  trackOff: 'rgba(255,255,255,0.24)',
};

const styles = StyleSheet.create({
  root: { flex: 1 },
  scrim: { backgroundColor: 'rgba(6,2,20,0.72)' },
  fill: { flex: 1 },
  abs: { position: 'absolute' },
  center: { alignItems: 'center', justifyContent: 'center' },
  grow: { flex: 1 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  field: {
    color: P.text,
    fontWeight: '700',
    padding: 0,
    margin: 0,
    includeFontPadding: false,
  },
  codeBtn: {
    backgroundColor: P.codeBtnBg,
    borderWidth: 1.5,
    borderColor: P.codeBtnBorder,
    paddingHorizontal: 6,
  },
  codeBtnDisabled: {
    backgroundColor: P.codeBtnOffBg,
    borderColor: P.codeBtnOffBorder,
  },
  codeBtnText: {
    color: P.lime,
    fontWeight: '800',
    includeFontPadding: false,
  },
  codeBtnTextDisabled: {
    color: P.note,
  },
  btnText: {
    color: '#000000',
    fontWeight: '900',
    letterSpacing: 4,
    includeFontPadding: false,
  },
  hits: {
    backgroundColor: P.hitsBg,
    borderColor: P.hitsBorder,
    borderWidth: 1.5,
    borderRadius: 10,
    overflow: 'hidden',
    elevation: 6,
  },
  hit: { paddingHorizontal: 14, paddingVertical: 12 },
  hitText: { color: P.text, fontSize: 15 },
  dim: { color: P.note },
  below: { gap: 10, marginTop: 6, marginBottom: 28 },
  autoCard: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
    backgroundColor: P.autoBg,
    borderColor: P.hitsBorder,
    borderWidth: 1,
    borderRadius: 12,
    paddingHorizontal: 12,
    paddingVertical: 10,
  },
  autoTitle: {
    color: P.text,
    fontSize: 14,
    fontWeight: '700',
    marginBottom: 2,
  },
  track: { width: 40, height: 24, borderRadius: 12, padding: 2 },
  thumb: { width: 20, height: 20, borderRadius: 10, backgroundColor: P.ink },
  thumbOn: { transform: [{ translateX: 16 }] },
  note: { color: P.note, fontSize: 12, lineHeight: 18 },
  link: { color: P.lime },
  box: {
    width: 18,
    height: 18,
    borderRadius: 4,
    borderWidth: 1.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
});
