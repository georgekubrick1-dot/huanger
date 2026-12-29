package ai.xianhuang.agent.core.uistate

/**
 * 打字兜底策略与安全守卫(0.7.3.6 TL-1):
 * - 先点框等焦点最多 [FOCUS_WAIT_MAX_MS] (1.5s);
 * - 仍无焦点时走剪贴板粘贴(由底层先存用户剪贴板、粘完还原),但密码框与支付页严禁走剪贴板([clipboardBlockedReason]);
 * - 打字失败(no_focus / not_editable / point_not_typed / input_not_sent)时,在返回里写清下一步该点屏上哪个输入框([failureNextStepHint])。
 */
object TypingFallback {
    /** 点框后等待输入焦点的上限(毫秒):严格不超过 1.5 秒。 */
    const val FOCUS_WAIT_MAX_MS: Long = 1_500L

    private val PAY_CONTEXT = Regex("支付|付款|收银台|确认付|实付|应付|待付|钱包|零钱|余额|银行卡|花呗|云闪付|Pay|pay|[¥￥]\\s*\\d")
    private val PAY_AUTH_OR_CASHIER = Regex(
        "支付密码|请输入(支付)?密码|输入(6|六)位|交易密码|安全键盘|密码键盘|数字键盘|支付密码键盘|" +
            "验证指纹|指纹(支付|验证|识别)|面容|刷脸|人脸(验证|识别|支付)|Face ?ID|Touch ?ID|" +
            "收银台|确认支付|确认付款|立即支付|立即付款|验证并支付|确认并支付",
        RegexOption.IGNORE_CASE,
    )
    private val DIGIT_KEY = Regex("^[0-9]$")

    /** 像输入/搜索/地址栏的文案与资源 ID(覆盖 QQ 浏览器地址栏、各家假搜索框)。 */
    private val INPUT_BAR_WORDS = Regex(
        "搜索|搜一搜|搜你想|大家都在搜|查找|输入网址|搜索或输入|网址|地址栏|请输入|输入内容|说点什么|发消息|评论|留言|回复|" +
            "(?i)\\b(search|url|address|omnibox|type\\s+here|enter\\s+url|input)\\b",
    )
    private val INPUT_BAR_IDS = Regex(
        "(^|[:/_-])(search|url|address|omnibox|keyword|query|input|edit|et_?search|search_?bar|url_?bar|location_?bar)(_?(box|input|edit|bar|et|tv|container|text))?$",
        RegexOption.IGNORE_CASE,
    )
    private val NON_INPUT_ACTION = Regex("^(?:取消|返回|关闭|确定|完成|搜索|清空|删除|提交|发送|分享|更多|首页|我的|发现)$")
    /**
     * 资讯/天气/热榜等纯展示条文案(如 QQ 浏览器「10摄氏度，武汉，晴，全网搜索榜…」),不能因含「搜索」被当成输入框。
     * 0.7.3.7 第十节:去掉「天气、新闻、热榜」这类宽词(连带推荐榜、排行榜),「搜天气」「搜索新闻」这类真输入框不再漏掉;
     * 展示条靠温度、榜单名认。
     */
    private val DISPLAY_BANNER_WORDS = Regex("热搜榜|搜索榜|全网搜索|摄氏度|℃")
    private const val MAX_INPUT_LABEL_LEN = 20

    /**
     * 剪贴板粘贴是否禁止:密码框、屏幕含密码框、支付/收银台/安全验证页一律禁止走剪贴板(返回原因码),其余返回 null。
     */
    fun clipboardBlockedReason(
        isPasswordField: Boolean = false,
        screen: ScreenSnapshot? = null,
        texts: List<String> = emptyList(),
        isProtected: Boolean = false,
        packageName: String? = null,
    ): String? {
        if (isPasswordField || screen?.elements?.any { it.secret } == true) return "password_field"
        val allTexts = buildList {
            if (screen != null) {
                for (e in screen.elements) {
                    if (e.name.isNotBlank()) add(e.name)
                    e.placeholder?.takeIf { it.isNotBlank() }?.let(::add)
                }
                for (w in screen.windows) {
                    w.title?.takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            addAll(texts)
        }
        val folded = allTexts.joinToString("\n").let(Hant::fold)
        val pkg = packageName ?: screen?.packageName
        val inPayApp = ai.xianhuang.agent.core.action.PayApps.keypad(pkg)
        val payContext = PAY_CONTEXT.containsMatchIn(folded)
        if ((isProtected || screen?.protected == true) && (payContext || inPayApp)) return "payment_page"
        if (ScreenDiagnosis.paymentText(allTexts) != null) return "payment_page"
        val hasNumericKeypad = screen != null && screen.elements.count { it.clickable && DIGIT_KEY.matches(Hant.fold(it.name).trim()) } >= 6
        if ((payContext || inPayApp) && (PAY_AUTH_OR_CASHIER.containsMatchIn(folded) || hasNumericKeypad)) return "payment_page"
        return null
    }

    /** 像假搜索框、浏览器地址栏或聊天输入入口(即使外层节点不是 EditText);排除含热搜榜/天气等长展示条。 */
    fun looksLikeInputBar(name: String?, placeholder: String?, resourceId: String?, role: String? = null): Boolean {
        val raw = listOfNotNull(placeholder, name).joinToString(" ").trim()
        val folded = Hant.fold(raw)
        val trimmed = folded.replace(Regex("\\s+"), "")
        if (trimmed.isNotEmpty() && NON_INPUT_ACTION.matches(trimmed)) return false
        if (!placeholder.isNullOrBlank()) return true
        val id = resourceId?.substringAfterLast('/')
        if (!id.isNullOrBlank() && INPUT_BAR_IDS.containsMatchIn(id)) return true
        if (role?.contains("EditText", ignoreCase = true) == true) return true
        if (folded.isNotBlank() && folded.length <= MAX_INPUT_LABEL_LEN &&
            !DISPLAY_BANNER_WORDS.containsMatchIn(folded) &&
            INPUT_BAR_WORDS.containsMatchIn(folded)
        ) return true
        return false
    }

    /** 把元素的像素中心坐标换成与 ScreenText / phone_tap 一致的 0–999 归一化坐标。 */
    fun normalizedCenter(e: UiElement, screen: ScreenSnapshot): Pair<Int, Int> =
        normalize(e.centerX, screen.width) to normalize(e.centerY, screen.height)

    /** 打字失败时从当前屏里挑出最值得下一步去点的输入框/搜索栏候选(跳过密码框)。 */
    fun suggestNextBox(screen: ScreenSnapshot?, failedRef: String? = null): UiElement? {
        val els = screen?.elements?.filter { !it.secret && it.bounds.size == 4 } ?: return null
        if (els.isEmpty()) return null
        val editable = els.filter { it.editable }
        if (editable.isNotEmpty()) {
            val others = editable.filter { it.ref != failedRef }
            val pool = others.ifEmpty { editable }
            return pool.sortedWith(
                compareByDescending<UiElement> { it.focused }
                    .thenByDescending { it.searchField || looksLikeInputBar(it.name, it.placeholder, it.resourceId, it.role) }
                    .thenBy { it.centerY },
            ).first()
        }
        val entry = els.filter {
            it.clickable && it.ref != failedRef &&
                (it.searchField || looksLikeInputBar(it.name, it.placeholder, it.resourceId, it.role))
        }
        return entry.minByOrNull { it.centerY }
    }

    private val NEXT_STEP_REASONS = setOf("no_focus", "not_editable", "point_not_typed", "input_not_sent")

    /**
     * 打字失败时的下一步指引:写清下一步该点哪个控件(ref、文案、0–999 坐标);屏上没看到输入框时明确让模型先读屏找入口。
     */
    fun failureNextStepHint(reason: String, screen: ScreenSnapshot?, failedRef: String? = null): String? {
        if (reason !in NEXT_STEP_REASONS) return null
        val cand = suggestNextBox(screen, failedRef)
        return if (cand != null && screen != null) {
            val label = cand.name.trim().ifEmpty { cand.placeholder?.trim().orEmpty() }.take(24)
            val named = if (label.isNotEmpty()) "「$label」" else ""
            val (nx, ny) = normalizedCenter(cand, screen)
            "Next step: tap ${cand.ref}$named at ($nx, $ny) to focus the input box, then call type_text again."
        } else if (screen != null) {
            "Next step: no visible input box was found on this screen; call phone_observe and tap the search or input bar first before calling type_text."
        } else {
            null
        }
    }
}
