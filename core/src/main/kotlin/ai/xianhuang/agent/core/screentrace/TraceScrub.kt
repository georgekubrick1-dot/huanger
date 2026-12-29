package ai.xianhuang.agent.core.screentrace

import ai.xianhuang.agent.core.replay.RouteAnchors
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 屏图原料的端上去隐私:一份读屏树([ai.xianhuang.agent.core.uistate.ScreenTreeJson] 的格式)进,一份界面骨架出。
 * 输出的格式和农场快照库一样(契约-快照库.md 第 4 节),离线工具两边通用。
 *
 * 原则是先定哪些能留,其余全删,宁可多删:
 * - 结构、控件类型、资源名、状态位、位置原样留;键按白名单留,不认识的键一律丢(时间、会话标识也丢)。
 * - 文字默认删,换成一个 [MASK](只说明这里有字,不留长度)。能留的只有两种:
 *   1. 内置界面词([LEXICON],「搜索」「确定」「我的订单」这一类,加上构造时给的 [extraWords]),整段正好是这个词;
 *   2. 按钮、标签、开关这类控件上的短文字:过 [RouteAnchors.stable](12 个字以内、没有数字和金额符号),不命中任何一种
 *      敏感模式(链接、车牌、带星姓名、问候语、地址),所在控件的资源名不是昵称、地址、电话这一类,不在列表和可滚动区里,
 *      而且这一页不是个人页。
 * - 输入框里的字、列表和可滚动区里的字、带数字的字、个人页上不是内置界面词的字,一律删。
 * - 付款、输密码、验证码这类页([SAFETY])照常记,按个人页处理(只留内置界面词);不记的包见 [TracePackages]([Result.Skipped])。
 *
 * 已知的漏网可能:不在列表里、不在个人页上、整段就是一个名字的按钮(很少见),默认档会留下,因为端上分不出它和「悦享会员」
 * 这类固定按钮字。数据只在本机私有目录;要更严(比如将来要上传)就用 `controlTexts = false`,那一档只留内置界面词。
 *
 * 比农场那边(第 5 节)严的地方:农场靠跨账号的词表判断一段字是不是界面固定用词,端上只有一个账号,同一个地址、昵称会反复出现,
 * 词表不可靠,所以端上不建词表,普通文字(标题、正文)不在内置界面词里就删;带数字的不是换成 0 而是整段删;遮盖符不留长度。
 */
class TraceScrub(
    /** 额外当成界面固定用词的字(比如农场词表里跨账号核实过的);整段相等才算。 */
    extraWords: Set<String> = emptySet(),
    /** 按钮、标签、开关上的短文字要不要留。关掉后只留内置界面词(最严)。 */
    private val controlTexts: Boolean = true,
) {
    private val words: Set<String> = LEXICON + extraWords.map { it.trim() }.filter { RouteAnchors.stable(it) && patternHit(it) == null }

    sealed interface Result {
        /** [tree] 是去隐私后的骨架;[personalPage] 这一页按个人页处理过;[kept] / [masked] 是留下和删掉的文字段数。 */
        class Kept(val tree: JsonObject, val personalPage: Boolean, val kept: Int, val masked: Int) : Result
        /** 整页不记;[reason] 是 no-package、package。 */
        class Skipped(val reason: String) : Result
    }

    fun scrub(tree: JsonObject): Result {
        val pkg = tree.s("package")
        if (pkg.isNullOrBlank()) return Result.Skipped("no-package")
        if (TracePackages.excluded(pkg)) return Result.Skipped("package")
        val windows = tree.arr("windows").mapNotNull { it as? JsonObject }
        val own = windows.filter { w -> ownWindow(w, pkg) }
        val all = ArrayList<String>()
        own.forEach { w -> w.s("title")?.let(all::add); w.arr("nodes").forEach { collect(it as? JsonObject, all) } }
        val elements = tree.arr("elements").mapNotNull { it as? JsonObject }
        elements.forEach { e -> e.s("name")?.let(all::add) }
        // 付款、输密码、验证码这类页也记(用户 2026-11-22 定:去支付的动作和支付页要收),一律按个人页处理:只留内置界面词
        val personal = all.any { t -> SAFETY.any { it in t } || PERSONAL.any { it in t } } || own.any { w -> w.arr("nodes").any { meTab(it as? JsonObject) } }

        val c = Counter(personal)
        // 别的包的窗口(输入法、系统弹层)整个不要;落在它们范围里的可操作元素也不要(输入法候选词就是用户正在打的字)
        val foreign = windows.filterNot { w -> ownWindow(w, pkg) }.flatMap { w -> w.arr("nodes").mapNotNull { (it as? JsonObject)?.bounds() } }
        // 列表和可滚动区的范围:树里的和可操作元素里的都算(元素表是平的,只能按位置判断在不在列表里)
        val lists = ArrayList<List<Int>>()
        own.forEach { w -> w.arr("nodes").forEach { listBoxes(it as? JsonObject, lists) } }
        elements.filter { it.b("scrollable") || listRole(it.s("role")) }.mapNotNullTo(lists) { it.bounds() }
        val out = buildJsonObject {
            put("package", JsonPrimitive(pkg))
            tree.int("width")?.let { put("width", JsonPrimitive(it)) }
            tree.int("height")?.let { put("height", JsonPrimitive(it)) }
            tree.s("unreadableApp")?.takeIf { !TracePackages.excluded(it) }?.let { put("unreadableApp", JsonPrimitive(it)) }
            put("elements", buildJsonArray {
                for (e in elements) {
                    val b = e.bounds()
                    if (b != null && foreign.any { centerIn(b, it) }) continue
                    add(buildJsonObject {
                        for (k in ELEMENT_KEEP) e[k]?.let { if (identOk(k, it)) put(k, it) }
                        val inList = b == null || lists.any { inside(b, it) }
                        put("name", JsonPrimitive(c.text(e.s("name").orEmpty(), safeRole(e.s("role")), sensitiveId(e.s("id")) || e.b("editable"), inList, control = true)))
                    })
                }
            })
            put("windows", buildJsonArray {
                for (w in own) add(buildJsonObject {
                    for (k in WINDOW_KEEP) w[k]?.let { put(k, it) }
                    w.s("title")?.let { put("title", JsonPrimitive(c.text(it, null, drop = false, inList = false, control = false))) }
                    put("nodes", JsonArray(w.arr("nodes").mapNotNull { (it as? JsonObject)?.let { n -> node(n, false, c) } }))
                })
            })
        }
        return Result.Kept(out, personal, c.kept, c.masked)
    }

    private inner class Counter(val personal: Boolean) {
        var kept = 0
        var masked = 0

        /** [drop]:无条件删(输入框、敏感资源名);[control]:这段字挂在控件上(可按控件类型放行),否则只认内置界面词。 */
        fun text(s: String, role: String?, drop: Boolean, inList: Boolean, control: Boolean): String {
            val t = s.trim()
            if (t.isEmpty()) return ""
            val ok = !drop && RouteAnchors.stable(t) && '\n' !in t && patternHit(t) == null && when {
                t in words -> !inList
                personal || inList || !control -> false
                // 固定的按钮字不带空白;带空白的多半是拼出来的(「联系 某某」)
                else -> controlTexts && controlRole(role) && t.none(Char::isWhitespace)
            }
            return if (ok) { kept++; t } else { masked++; MASK }
        }
    }

    private fun node(n: JsonObject, inList: Boolean, c: Counter): JsonObject = buildJsonObject {
        for (k in NODE_KEEP) n[k]?.let { if (identOk(k, it)) put(k, it) }
        val role = n.s("role")
        val drop = sensitiveId(n.s("id")) || n.b("editable")
        for (k in TEXT_KEYS) n.s(k)?.let { v ->
            // 输入框的占位提示常是按人推荐的搜索词:只认内置界面词
            // 写法不像标识符的 role 已经不留,也不凭它把字当成控件上的字留下
            put(k, JsonPrimitive(c.text(v, safeRole(role), drop && k != "hint" || sensitiveId(n.s("id")), inList, control = k != "hint")))
        }
        val kids = n.arr("children")
        if (kids.isNotEmpty()) {
            val deeper = inList || n.b("scrollable") || listRole(role)
            put("children", JsonArray(kids.mapNotNull { (it as? JsonObject)?.let { k -> node(k, deeper, c) } }))
        }
    }

    companion object {
        const val MASK = "▇"
        private val TEXT_KEYS = listOf("text", "desc", "hint")
        private val NODE_KEEP = listOf("role", "bounds", "id", "ref", "clickable", "selected", "checked", "enabled", "editable", "scrollable", "focused")
        private val ELEMENT_KEEP = listOf("ref", "role", "bounds", "clickable", "scrollable", "id", "editable")
        private val WINDOW_KEEP = listOf("id", "type", "layer", "package", "active", "focused")

        /** 页面上出现这些字(付款、输密码、验证码、证件)就按个人页处理:只留内置界面词。 */
        val SAFETY: List<String> = listOf(
            "支付密码", "输入密码", "登录密码", "交易密码", "密码登录", "确认付款", "立即付款", "确认支付", "立即支付", "去支付", "收银台", "提交订单",
            "验证码", "银行卡号", "身份证号", "指纹支付", "刷脸支付", "免密支付", "转账", "发红包", "付款码", "收款码", "安全验证", "实名认证",
        )

        /** 页面上出现这些字就按个人页处理:只留内置界面词。和农场的清单一致。 */
        val PERSONAL: List<String> = listOf(
            "收货地址", "地址管理", "我的地址", "我的订单", "全部订单", "订单详情", "物流详情", "查看物流", "个人资料", "编辑资料", "个人信息",
            "账号与安全", "账号安全", "乘车人", "乘机人", "常用旅客", "常用联系人", "发票", "我的钱包", "余额", "银行卡",
            "我的行程", "行程详情", "历史行程", "待付款", "待收货", "待发货", "个人主页", "我的主页", "通讯录", "手机号",
            "退出登录", "切换账号", "收件人", "联系人", "紧急联系人", "身份证", "处方", "病历", "就诊人",
            "待评价", "退款/售后", "我的收藏", "我的关注", "浏览记录", "足迹", "粉丝", "获赞", "编辑主页", "个人中心", "红包卡券", "我的评价",
        )
        private val ME_TABS = setOf("我的", "我", "个人中心", "我的淘宝", "账号", "未登录")

        /** 内置界面词:任何页上整段相等就留。都是通用的界面用词,不带任何人的信息。 */
        val LEXICON: Set<String> = (PERSONAL + ("我的 首页 搜索 确定 取消 返回 关闭 订单 消息 设置 更多 全部 推荐 附近 分类 筛选 排序 综合 销量 价格 距离 评价 好评 " +
            "外卖 美食 酒店 机票 火车票 打车 地图 路线 导航 驾车 公交 步行 骑行 出发 到达 起点 终点 我的位置 输入终点 输入起点 去这里 到这去 " +
            "购物车 加入购物车 立即购买 去结算 领券 优惠 店铺 商品 详情 规格 客服 收藏 分享 关注 点赞 评论 " +
            "登录 注册 同意 不同意 拒绝 允许 仅在使用中允许 使用时允许 仅此一次 禁止 始终允许 跳过 知道了 我知道了 以后再说 暂不 暂不开启 立即开启 去开启 " +
            "下一步 上一步 完成 保存 编辑 删除 刷新 重试 加载中 查看全部 查看更多 展开 收起 天气 今天 明天 后天 昨天 周一 周二 周三 周四 周五 周六 周日 " +
            "热搜 热门 榜单 发现 视频 直播 同城 团购 经期 排卵期 易孕期 安全期 记录 日历 健康 睡眠 步数 心率 运动 日程 审批 文档 最近 工作台 " +
            "单程 往返 出发地 目的地 查询 余票 有票 无票 候补 高铁 动车 直达 经济舱 商务座 一等座 二等座 入住 离店").split(' ')).toSet()

        private val PLATE = Regex("[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼][A-Z][A-Z0-9·]{4,7}")
        private val LINK = Regex("@|https?:|www\\.|\\.(com|cn|net)\\b", RegexOption.IGNORE_CASE)
        private val STAR_NAME = Regex("[\\u4e00-\\u9fa5A-Za-z]\\*{1,4}[\\u4e00-\\u9fa5A-Za-z]?|\\*{1,4}[\\u4e00-\\u9fa5]")
        private val GREET = Regex("^\\s*(hi|hello|你好|您好|欢迎|早上好|上午好|中午好|下午好|晚上好|早安|晚安)\\s*[，,！!、 ]", RegexOption.IGNORE_CASE)
        private val ADDRESS = Regex(
            "[\\u4e00-\\u9fa5]{2,}(路|街|大道|巷|弄|胡同)|(号楼|号院|栋|幢|单元|室)" +
                "|(小区|花园|公寓|家园|新村|苑|大厦|写字楼|公馆|府|广场|中心|城|里|村|园|寓|居|庭|湾|郡|宿舍|学院|大学|医院)$" +
                "|(省|自治区).{1,8}(市|州)|市.{1,8}(区|县)|(送至|配送至|收货|当前位置|定位[:：]|我在|回家|去单位|去公司|公司[:：·]|家[:：·]|常去|上次去|最近去过)",
        )
        private val SENSITIVE_ID = Regex(
            "(nick|user|uname|account|avatar|addr|address|location|poi|phone|mobile|tel|receiver|consignee|contact|passenger" +
                "|realname|idcard|order_?(no|id|sn|num)|name|signature|bio|remark|memo|password|passwd|pwd|captcha|sms|otp|verify)",
            RegexOption.IGNORE_CASE,
        )
        private val CONTROL = Regex("button|tab|checkbox|switch|radio|toggle|chip|menuitem|checkedtext", RegexOption.IGNORE_CASE)
        private val LIST = Regex("list|grid|recycler|scroll|pager|web", RegexOption.IGNORE_CASE)

        private val STRICT by lazy { TraceScrub(controlTexts = false) }

        /**
         * 把一份已经落盘的骨架正文再按最严的一档过一遍(只留内置界面词),返回新的正文;不是骨架、不该记的包为 null。
         * 数据离开本机之前用:落盘时用的是哪一档都一样,出来的字只有空串、遮盖符和内置界面词。已经是最严一档的正文过完一字不差。
         */
        fun strictBody(body: String): String? = runCatching {
            val tree = kotlinx.serialization.json.Json.parseToJsonElement(body) as? JsonObject ?: return null
            (STRICT.scrub(tree) as? Result.Kept)?.tree?.toString()
        }.getOrNull()

        /** 命中任何一种就整段删;返回原因。 */
        fun patternHit(s: String): String? = when {
            LINK.containsMatchIn(s) -> "link"
            PLATE.containsMatchIn(s) -> "plate"
            STAR_NAME.containsMatchIn(s) -> "starname"
            GREET.containsMatchIn(s) -> "greet"
            ADDRESS.containsMatchIn(s) -> "addr"
            else -> null
        }

        /**
         * 不是文字的那三个字符串(`id` 资源名、`role`、`ref`)也可能带出内容:网页容器里的节点,资源名是页面自己起的 DOM id。
         * 0.7.2.2 Redmi Note 13R 支付宝(11-22,服务端当天按 text 拒了 10 份):账单页的 `id` 是 `2026112122001447281451577879`
         * (28 位,像交易号)和 `11月`,卡包页是 `card-81000202506131107582447`,另有 `arSDKContainer1795304016092`。
         * 和服务端 trace-check 的 RESOURCE_ID / ROLE / REF、LONG_DIGITS 是同一套写法(契约在 API 仓库
         * apps/api/src/modules/huanger/screen-trace/trace-check.ts):只能是 ASCII 标识符的写法,且不带 7 位以上连着的数字。
         * 不合的只去掉这一个字段,骨架其余部分照留。
         */
        private val RESOURCE_ID = Regex("[A-Za-z0-9_.:/$@+-]{0,200}")
        private val ROLE = Regex("[A-Za-z0-9_.$ -]{0,120}")
        private val REF = Regex("@?[A-Za-z0-9_.:#-]{1,40}")
        private val LONG_DIGITS = Regex("\\d{7,}")
        private fun ident(v: String, shape: Regex): Boolean = shape.matches(v) && !LONG_DIGITS.containsMatchIn(v)

        fun safeResourceId(id: String?): String? = id?.takeIf { ident(it, RESOURCE_ID) }
        fun safeRole(role: String?): String? = role?.takeIf { ident(it, ROLE) }
        fun safeRef(ref: String?): String? = ref?.takeIf { ident(it, REF) }

        /**
         * 动作日志 `args` 里的三个字符串(`ref`、`direction`、`key`)是模型填的,模型把屏上的字填进去就会原样带出。
         * 和服务端 trace-check 对边的 args 同一套写法:`ref` 走 REF;`direction`、`key` 是一个词(WORD,字母数字下划线 1–24 个),
         * 都不带 7 位以上连着的数字。这三个键不是字符串、或写法不合的不留;别的键(坐标、开关)不归这里管。
         */
        private val WORD = Regex("[A-Za-z0-9_]{1,24}")
        fun argOk(key: String, v: JsonElement): Boolean {
            val shape = when (key) { "ref" -> REF; "direction", "key" -> WORD; else -> return true }
            if (v is kotlinx.serialization.json.JsonNull) return true
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return false
            return ident(s, shape)
        }

        /** 一份 `args`:不合写法的那几个键去掉,其余原样、顺序不变。不是对象的原样返回(服务端自己会丢)。 */
        fun safeArgs(args: JsonElement): JsonElement =
            if (args is JsonObject) JsonObject(args.filter { (k, v) -> argOk(k, v) }) else args

        /** 骨架里要原样留下的键 [k] 的值 [v] 留不留:`id`、`role`、`ref` 按上面的写法核(不是字符串的也不留),别的键照旧。 */
        private fun identOk(k: String, v: JsonElement): Boolean {
            val shape = when (k) { "id" -> RESOURCE_ID; "role" -> ROLE; "ref" -> REF; else -> return true }
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return false
            return ident(s, shape)
        }

        fun sensitiveId(id: String?): Boolean = id?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }?.let(SENSITIVE_ID::containsMatchIn) == true
        internal fun controlRole(role: String?): Boolean = role != null && CONTROL.containsMatchIn(role)
        internal fun listRole(role: String?): Boolean = role != null && LIST.containsMatchIn(role)

        private fun ownWindow(w: JsonObject, pkg: String): Boolean {
            val wp = w.s("package")
            return (wp == null || wp == pkg) && w.s("type").let { it == null || it == "application" }
        }

        private fun collect(n: JsonObject?, into: MutableList<String>) {
            n ?: return
            for (k in TEXT_KEYS) n.s(k)?.let(into::add)
            n.arr("children").forEach { collect(it as? JsonObject, into) }
        }

        private fun listBoxes(n: JsonObject?, into: MutableList<List<Int>>) {
            n ?: return
            if (n.b("scrollable") || listRole(n.s("role"))) n.bounds()?.let(into::add)
            n.arr("children").forEach { listBoxes(it as? JsonObject, into) }
        }

        /** 底栏选中的是「我的」。 */
        private fun meTab(n: JsonObject?): Boolean {
            n ?: return false
            if (n.b("selected")) { val t = ArrayList<String>(); collect(n, t); if (t.any { it.trim() in ME_TABS }) return true }
            return n.arr("children").any { meTab(it as? JsonObject) }
        }

        private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        private fun JsonObject.b(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull == true
        private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.arr(k: String): List<JsonElement> = (this[k] as? JsonArray).orEmpty()
        private fun JsonObject.bounds(): List<Int>? = (this["bounds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }?.takeIf { it.size == 4 }
        private fun inside(b: List<Int>, c: List<Int>) = b[0] >= c[0] && b[1] >= c[1] && b[2] <= c[2] && b[3] <= c[3]
        private fun centerIn(b: List<Int>, c: List<Int>) = (b[0] + b[2]) / 2 in c[0]..c[2] && (b[1] + b[3]) / 2 in c[1]..c[3]
    }
}
