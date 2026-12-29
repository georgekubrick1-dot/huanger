package ai.xianhuang.agent.core.lushu

/**
 * 路线在本机没分享成的稳定原因码(上报给后端统计用,见 docs/dev/lushu-and-skills.md「本机不分享的原因上报」)。
 * 每个码对应一处固定的中文原因(同一句话可能出现在几处,码相同);[wire] 是上报体里的 `reason`,
 * 与后端 lushu-rules.ts 的 `CLIENT_REJECT_REASONS` 逐条对照,**已发布的不改名不复用**,新码加在后面
 * (老服务端不认识的码记成 `other`)。上报只带码和包名,不带原话、路线和个人信息。
 */
enum class ShareRejectCode(val wire: String) {
    // ---- 做草稿(LushuSharer) ----
    /** [LushuSharer.MISMATCH]:这次说的话和记下的做法(模板)对不上。 */
    Mismatch("mismatch"),
    /** [LushuSharer.SETTING_WRONG]:GoalJudge 判拨的系统开关最后和目标相反。 */
    SettingWrong("setting_wrong"),
    /** 「路书里还有这次的参数」:起名后的整份草稿里还有槽值。 */
    ParamLeft("param_left"),

    // ---- 本机预判(0.6.18 及以前的本机脱敏;0.6.19.0 起只剩停用、没有界面操作、认不出 App 会再出现,其余码只为认老记录保留) ----
    /** 「这条做法最近对不上,已停用」 */
    Disabled("disabled"),
    /** [LushuSharer.NO_UI_STEP]:界面上一步实际操作都没有(0.7.3.8 及以前是「界面步数不够 3 步」,码不变)。 */
    NoUiStep("too_short"),
    /** 「步骤太多」 */
    TooManySteps("too_many_steps"),
    /** 「参数太多」 */
    TooManySlots("too_many_slots"),
    /** 「没认出这次的参数」 */
    SlotsUnread("slots_unread"),
    /** 「没认出用了哪个 App」 */
    NoApp("no_app"),
    /** 「App 包名不对」 */
    BadPackage("bad_package"),
    /** 「用到的 App 太多」 */
    TooManyApps("too_many_apps"),
    /** 「有一步认不出是什么动作」 */
    BadTool("bad_tool"),
    /** 「有一步的控件认不出」 */
    BadSelector("bad_selector"),
    /** 「有一步的控件位置不对」 */
    BadBounds("bad_bounds"),
    /** 「有一步的参数对不上」「有一步输入的参数对不上」:控件名或输入里的 {n} 超出槽数。 */
    BadSlotRef("bad_slot_ref"),
    /** 「有一步的参数认不出」 */
    BadArgs("bad_args"),
    /** 「有一步打开了网页链接」 */
    WebLink("web_link"),
    /** 「有一步里有没认出来源的文字」 */
    FreeText("free_text"),
    /** 「有一步的参数太长」 */
    ArgsTooLong("args_too_long"),
    /** 「有一步输入的内容认不出」 */
    BadInput("bad_input"),
    /** 「有一步输入的内容不是这次说的参数」 */
    InputNotSlot("input_not_slot"),
    /** 「路线里还有这次的参数」(脱敏后最后一道) */
    LushuParamLeft("lushu_param_left"),
    /** 「路线里有疑似个人信息」(脱敏后最后一道,服务器同一套正则) */
    LushuSensitive("lushu_sensitive"),
    /** 「路线太大」(脱敏后超过 64KB) */
    LushuTooLarge("lushu_too_large"),

    // ---- 起任务名(0.6.18 及以前,已不再产生;只为认老记录保留) ----
    /** 0.6.18 起名时:任务说法里有个人信息,写不成通用名字。 */
    LabelPersonal("label_personal"),
    /** 0.6.18 起名时:任务名里的 App 和实际用的对不上。 */
    LabelWrongApp("label_wrong_app"),

    // ---- App 流程(LushuUi / LushuShareFlow) ----
    /** 本机路线不在了(rb_playway_missing)。 */
    PlaywayMissing("playway_missing"),
    /** 结束时没记路线、从运行记录也记不成(rb_late_unrecordable)。 */
    LateUnrecordable("late_unrecordable"),
    /** 从运行记录现记的路线一步界面操作都没有(rb_late_too_short;0.7.3.8 及以前是步数不够,码不变)。 */
    LateNoUiStep("late_too_short"),
    /** 做草稿时出了异常。 */
    DraftError("draft_error"),
    /** 自动分享上传失败(网络、5xx)。 */
    UploadFailed("upload_failed"),
    /** 自动分享上传被限流(429)。 */
    UploadLimited("upload_limited"),
    /** 没归类的(只作默认值;上报前都应换成具体的码)。 */
    Other("other"),

    // ---- 0.6.10 追加(只能往末尾加) ----
    /** [LushuSharer.WRONG_TARGET]:GoalJudge 判改错了项、调过了头。 */
    WrongTarget("wrong_target");
}
