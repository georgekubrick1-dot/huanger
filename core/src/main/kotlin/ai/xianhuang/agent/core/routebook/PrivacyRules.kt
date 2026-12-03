package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.action.SettingToggle
import ai.xianhuang.agent.core.privacy.Pii
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Selector

/**
 * 路书脱敏用到的文字检查。宁缺毋滥:拿不准是不是用户数据的字一律当用户数据。
 *
 * 「私有片段」= 本次的槽值 + 原话里命中敏感规则的片段(号码、日期、金额、车次……);界面文字、任务标签里
 * 出现任一私有片段中连续 [MIN_FRAGMENT] 个字,就算夹带了用户数据。
 */
/** 相对日期(今天、周末……):界面文字里当用户数据挡掉。 */
private val RELATIVE_DATE_RE = Regex("今天|明天|后天|大后天|昨天|前天|今晚|明早|下周|上周|本周|周[一二三四五六日天末]|星期[一二三四五六日天]|礼拜[一二三四五六日天]")

object PrivacyRules {
    /** 私有片段按这么长的连续字比对(「北京南站」的「北京」也算)。 */
    const val MIN_FRAGMENT = 2

    /** 界面文字(控件名、锚点)最长多少字:比服务器上限更紧,长句多半是内容不是界面。 */
    const val UI_TEXT_MAX = 16

    /** 服务器之外本机再查的:订单号/长数字、金额、日期时间、车次航班、地址门牌、称呼、链接。 */
    val LOCAL_SENSITIVE: List<Regex> = listOf(
        Regex("\\d{6,}"), // 订单号、长数字
        Regex("[¥￥$€£]\\s*\\d|\\d+(?:\\.\\d+)?\\s*(?:元|块|角|万|美元|刀)"), // 金额
        Regex("\\d{1,4}\\s*[年/.\\-]\\s*\\d{1,2}(?:\\s*[月/.\\-]\\s*\\d{1,2})?|\\d{1,2}\\s*月\\s*\\d{1,2}|\\d{1,2}\\s*[日号](?![码楼])"), // 日期
        Regex("\\d{1,2}\\s*[:：]\\s*\\d{2}|\\d{1,2}\\s*点(?:\\s*\\d{1,2}\\s*分?|半|钟)?"), // 时间
        RELATIVE_DATE_RE, // 相对日期
        Regex("(?<![A-Za-z0-9])[GDCZTKYSLgdcztksyl]\\d{1,4}(?![0-9])"), // 车次
        Regex("(?<![A-Za-z0-9])(?:[A-Z]{2}|[A-Z]\\d|\\d[A-Z])\\d{3,4}(?![0-9])"), // 航班号
        Regex("\\d+\\s*(?:号楼|号院|号|栋|幢|单元|室|弄|层|楼|座)|[路街巷道里村镇]\\s*\\d+|小区|公寓|花园|大厦|新村"), // 地址门牌
        Regex("[\\u4e00-\\u9fa5]{1,3}(?:先生|女士|小姐|老师|师傅|同学|阿姨|叔叔)"), // 称呼
        Regex("https?://|www\\.", RegexOption.IGNORE_CASE), // 链接
    )

    private val SLOT = Regex("\\{(\\d+)\\}")
    private val DIGIT = Regex("[0-9０-９]")

    fun sensitive(text: String): Boolean =
        Pii.SERVER_RULES.any { it.containsMatchIn(text) } || LOCAL_SENSITIVE.any { it.containsMatchIn(text) }

    /**
     * 本次的私有片段:槽值(去空白)和原话里命中敏感规则的每一段。
     */
    fun privateFragments(goal: String, slotValues: List<String>): List<String> {
        val rules = Pii.SERVER_RULES + LOCAL_SENSITIVE
        val hits = rules.flatMap { re -> re.findAll(goal).map { it.value } }
        return (slotValues + hits).map(::squash).filter { it.isNotEmpty() }.distinct()
    }

    /** 指人、指对象的说法后面跟着的名字:「给李四发」「看下张三今天」「和王总说」。名字 2–4 个字。 */
    private val PERSON = Regex(
        "(?:给|和|跟|向|问|找|叫|让|@|看下|看看|查下|查查|告诉|提醒|私信|回复)\\s*([\\u4e00-\\u9fa5A-Za-z]{2,4}?)" +
            "(?=发|说|打|点|的|今天|有没有|最近|回|评论|转|一下|视频|语音|电话|微信|消息|朋友圈|\\s|，|,|。|$)")
    /** 发出去的话:「说我到了」「回复收到」「写上生日快乐」;到句末或标点为止。 */
    private val SAID = Regex("(?:说|写|回复|留言|备注|内容是|内容为)\\s*[:：]?\\s*([^，,。!！?？]{2,40})")
    /** 群名、店名:「家族群」「楼下的老王面馆」。 */
    private val GROUP_OR_SHOP = Regex("([\\u4e00-\\u9fa5A-Za-z0-9]{2,10})(?:群|店|馆|餐厅|超市|酒店)")
    /** 引号里的字多半是具体的名字或内容。 */
    private val QUOTED = Regex("[「『“\"《]([^」』”\"》]{2,40})[」』”\"》]")
    /** 出行目标里的具体地点，旧模板可能没有为它建槽。 */
    private val DESTINATION = Regex("(?:打车去|打车到|叫车去|叫车到|导航到|导航去|前往)\\s*([^，,。!！?？\\s{}]{2,40}?)(?=接|送|买|办|看|，|,|。|！|!|？|\\?|\\s|$)")
    /** 代词和泛称:不算专有片段。 */
    private val GENERIC = setOf("他们", "她们", "大家", "对方", "自己", "我们", "你们", "别人", "朋友", "家人", "同事", "老板", "客服")

    /**
     * 原话里的专有片段:人名、昵称、群名、店名、发出去的话、引号里的字。任务标签里出现其中连续 [MIN_FRAGMENT] 个字就算透露了隐私
     * (这些对象在标签里要写成「指定联系人」「指定的群」这类角色)。宁可多认:认错了只会让标签退回更泛的说法。
     */
    fun properFragments(goal: String): List<String> {
        val found = listOf(PERSON, SAID, QUOTED, DESTINATION).flatMap { re -> re.findAll(goal).map { it.groupValues[1] } } +
            GROUP_OR_SHOP.findAll(goal).map { it.groupValues[1] + it.value.last() }
        return found.map(::squash).filter { it.length >= MIN_FRAGMENT && it !in GENERIC }.distinct()
    }

    /** [text] 含某个私有片段里连续 [MIN_FRAGMENT] 个字(片段本身更短时整段比)。 */
    fun leaks(text: String, fragments: List<String>): Boolean {
        val t = squash(text).lowercase()
        if (t.isEmpty()) return false
        return fragments.any { f ->
            val v = f.lowercase()
            if (v.length <= MIN_FRAGMENT) v in t else v.windowed(MIN_FRAGMENT).any { it in t }
        }
    }

    /**
     * 能当界面文字留下:短、没有数字、不命中敏感规则、不夹带私有片段、不是槽占位以外的花括号。
     * 返回去掉首尾空白的文字;不能留返回 null。
     */
    fun uiText(text: String, fragments: List<String>, max: Int = UI_TEXT_MAX): String? {
        val t = text.trim()
        if (t.isEmpty() || t.length > max) return null
        if (DIGIT.containsMatchIn(t) || '{' in t || '}' in t || '\n' in t) return null
        if (sensitive(t) || leaks(t, fragments)) return null
        return t
    }

    /** 固定输入词最长多少字:设置里的搜索词(「关于平板」「设备名称」)一类都很短,长了多半是内容。 */
    const val FIXED_INPUT_MAX = 12
    /** 固定输入词至少这么长:一个字的输入说明不了做法,也容易是从别处抠出来的。 */
    const val FIXED_INPUT_MIN = 2

    /**
     * 路线里能照原样记下的「固定输入词」:原话里没有、也不是槽的输入(在设置里搜「关于平板」)。
     * 和界面文字同一套检查([uiText]:没有数字、不命中敏感规则、不夹带 [fragments] 里的私有片段、没有花括号和换行),
     * 再要求 [FIXED_INPUT_MIN]–[FIXED_INPUT_MAX] 个字。[fragments] 由调用方给:本次私有片段([privateFragments])
     * 加原话里的专有片段([properFragments])。返回去掉首尾空白的词;不能记返回 null。
     * 密码框(端口没说 `secret:false`)和聊天类 App 里的输入不走这里,由调用方先挡掉。
     */
    fun fixedInput(text: String, fragments: List<String>): String? =
        uiText(text, fragments, FIXED_INPUT_MAX)?.takeIf { it.length >= FIXED_INPUT_MIN }

    /**
     * 判固定输入词要比对的片段:本次私有片段 + 原话里的专有片段(人名、群名、店名、引号里的字)。
     * 「看看 / 看下 / 查查 / 查下 X 的」在这里不当人名:「看看平板的型号」里的「平板」是要找的东西,
     * 按人名挡会把「关于平板」这类搜索词全挡掉;给谁发、和谁说、告诉谁这类指人的说法照旧认。
     */
    fun fixedInputFragments(goal: String, slotValues: List<String>): List<String> =
        (privateFragments(goal, slotValues) + properFragments(LOOK_VERBS.replace(goal, "，"))).distinct()

    private val LOOK_VERBS = Regex("看下|看看|查下|查查")

    // Exact public categories from android-settings knowledge, not arbitrary text found in a settings app.
    private val SETTINGS_LABELS = setOf(
        "声音", "声音和振动", "显示", "显示和亮度", "亮度", "字体大小", "显示大小", "显示大小和文字", "深色模式",
        "电池", "电池管理", "电池养护", "电池优化", "充电优化", "省电", "超级省电", "低电量模式", "存储", "存储空间",
        "关于手机", "关于平板", "关于平板电脑", "系统", "系统更新", "通用设置", "设备名称",
        "蓝牙", "WLAN", "Wi-Fi", "飞行模式", "定位", "位置信息", "位置服务", "勿扰", "免打扰", "专注模式",
        "应用权限", "权限管理", "应用管理", "默认应用", "浏览器应用", "隐私", "隐私保护", "安全", "开发者选项",
        "广告", "广告追踪", "广告服务", "个性化广告", "个性化推荐", "广告标识符", "悬浮窗", "桌面悬浮",
    )
    private val SETTING_ROLES = setOf("button", "textview", "linearlayout", "relativelayout", "framelayout")
    private val INPUT_ROLES = setOf("edittext", "autocompletetextview", "searchview", "textbox", "edit")
    private val SETTINGS_SEARCH_NAMES = setOf("搜索设置", "搜索设置项", "搜索手机设置", "Search settings")
    private val PRIVATE_SETTING_FIELD = Regex("ssid|access.?point|wifi.?name|device.?name|account|user.?name|password|passwd|credential|bluetooth.?name", RegexOption.IGNORE_CASE)
    private val PRIVATE_SETTING_PAGE = setOf("网络详情", "网络详细信息", "忘记网络", "连接到网络", "已保存的网络", "蓝牙设备详情", "账号信息")

    private fun settingsScreen(packages: List<String?>): Boolean =
        packages.firstOrNull() == "com.android.settings" && packages.all { it == null || it == "com.android.settings" }

    /** Public category taps need an observed matching destination title; navigation needs an actual button role. */
    fun publicSettingTarget(before: Anchors, after: Anchors, target: Selector): Boolean {
        if (!settingsScreen(listOf(before.packageName, after.packageName)) || !target.uniqueAtRecord ||
            PRIVATE_SETTING_FIELD.containsMatchIn(target.resourceId.orEmpty()) || after.texts.any { it in PRIVATE_SETTING_PAGE }) return false
        val role = target.role.substringAfterLast('.').lowercase()
        return (role in setOf("button", "imagebutton") && target.name in setOf("返回", "取消", "关闭")) ||
            (role in SETTING_ROLES && target.name in SETTINGS_LABELS && target.name in after.texts)
    }

    /** Only the system settings search box may keep a known setting word even when it occurs in the goal. */
    fun publicSettingSearch(packages: List<String?>, target: Selector?, text: String): Boolean =
        settingsScreen(packages) && target?.uniqueAtRecord == true && text in SETTINGS_LABELS &&
            target.role.substringAfterLast('.').lowercase() in INPUT_ROLES && target.name in SETTINGS_SEARCH_NAMES &&
            !PRIVATE_SETTING_FIELD.containsMatchIn(target.resourceId.orEmpty())

    /**
     * Shared recording/upload boundary: settings inputs need the public word AND the actual system search field.
     * 电商类 App([commerceApp])搜索框里原话没有的词:给了 [goal] 时,和原话一个连续两字都对不上的,是上一个任务留下的搜索词
     * 或 App 自己的搜索历史(XH2-011),不当固定词(分享时 RouteSharer 改记成参数 `{n}`,不带原词)。
     * 录制端不给 [goal]:本机路线照这次实际输入的字记,分享时再按这里挡。
     */
    fun fixedInput(text: String, fragments: List<String>, packages: List<String?>, target: Selector?, goal: String? = null): String? {
        if (!fixedInputAllowed(packages, target?.role, target?.name, target?.resourceId)) return null
        if (packages.filterNotNull().any(SettingToggle::isSettings) && !publicSettingSearch(packages, target, text)) return null
        if (goal != null && packages.any(::commerceApp) && !leaks(text, listOf(squash(goal)))) return null
        return fixedInput(text, fragments)
    }

    /**
     * 电商类 App(拼多多、淘宝、天猫、京东、美团、闲鱼……):按包名前缀认。这类 App 里控件名、页面文字多半是商品名、店名、
     * 搜索历史和推荐词(可能是上一个任务搜的),路线和路书里只留 [COMMERCE_UI_TEXTS] 这类界面固定文字(XH2-011)。
     */
    val COMMERCE_APPS: List<String> = listOf(
        "com.xunmeng.pinduoduo", "com.taobao.taobao", "com.taobao.litetao", "com.tmall.wireless", "com.taobao.idlefish",
        "com.jingdong.app.mall", "com.jd.jdlite", "com.sankuai.meituan", "com.dianping.v1", "me.ele", "com.achievo.vipshop",
        "com.suning.mobile.ebuy", "com.dangdang.buy2", "com.wudaokou.hippo", "com.yaya.zone", "com.smzdm.client.android",
    )

    /**
     * 电商搜索词里的数字(「iPhone Duo 512G」的 512):每一段数字都出自用户原话时,去掉这些数字再按固定输入词核
     * (数字本来就在上传的原话里,不多泄露什么);有原话里没有的数字为 null(手机号、订单号照旧挡)。
     */
    fun goalDigits(text: String, goal: String): String? {
        val runs = Regex("\\d+").findAll(text).map { it.value }.toList()
        if (runs.isEmpty() || runs.any { it !in goal }) return null
        return Regex("\\d+").replace(text, "").replace(Regex("\\s+"), " ").trim()
    }

    fun commerceApp(pkg: String?): Boolean = pkg != null && COMMERCE_APPS.any { pkg == it || pkg.startsWith("$it.") }

    /** 电商类 App 里能留下的界面固定文字;商品名、店名、搜索历史词、推荐词一律去掉。 */
    val COMMERCE_UI_TEXTS: Set<String> = setOf(
        "首页", "搜索", "搜索框", "取消", "确定", "完成", "返回", "更多", "关闭", "清空", "删除", "重置", "下一步",
        "历史搜索", "搜索历史", "最近搜索", "猜你想搜", "搜索发现", "热门搜索",
        "综合", "综合排序", "销量", "价格", "筛选", "品牌", "店铺", "商品", "评价", "详情", "推荐", "全部", "分类", "参数", "规格", "选择规格",
        "购物车", "我的", "个人中心", "消息", "客服", "收藏", "分享", "订单", "我的订单",
        "拼单", "发起拼单", "去拼单", "单独购买", "立即购买", "加入购物车", "领券", "优惠券", "百亿补贴", "秒杀", "限时秒杀", "包邮",
        "查看全部", "展开", "收起", "好评", "有图", "追评", "找相似", "看相似", "进店", "全部商品",
        "外卖", "美食", "团购", "附近", "超市",
    )

    /** 电商类 App 里看到搜索结果列表的标志(排序、筛选一栏)。 */
    val COMMERCE_RESULT_CUES: Set<String> = setOf("综合", "销量", "价格", "筛选")
    /** 电商类 App 搜索页上搜索历史、推荐词一栏的标志。 */
    val COMMERCE_HISTORY_CUES: Set<String> = setOf("历史搜索", "搜索历史", "最近搜索", "猜你想搜", "搜索发现", "热门搜索")

    /** 电商类 App 里能按名字留下的控件:[COMMERCE_UI_TEXTS] 里的,和搜索框自己的提示(「搜索商家或商品」)。 */
    fun commerceUiName(name: String, role: String?): Boolean {
        val n = name.trim()
        if (n in COMMERCE_UI_TEXTS) return true
        val r = role?.substringAfterLast('.')?.lowercase()
        return (r in INPUT_ROLES || r == "searchbox") && n.startsWith("搜索") && n.length <= UI_TEXT_MAX
    }

    /**
     * 在这些 App 里输入的字几乎都是内容或对象(聊天、短信、邮件、联系人、电话)或去处(地图、打车),
     * 原话里没有却输入了,多半是从记忆、通讯录里拿来的个人信息:这类 App 里不记固定输入词。按包名前缀认。
     */
    val NO_FIXED_INPUT_APPS: List<String> = RouteDraft.CHAT_APPS + listOf(
        "com.android.contacts", "com.android.dialer", "com.google.android.dialer", "com.samsung.android.dialer", "com.huawei.contacts",
        "com.android.incallui", "com.android.mms", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.android.email", "com.google.android.gm", "com.tencent.androidqqmail", "com.netease.mail", "com.netease.mobimail",
        "com.autonavi.minimap", "com.baidu.BaiduMap", "com.tencent.map", "com.google.android.apps.maps",
        "com.sdu.didi.psnger", "com.huaxiaozhu.rider", "com.didapinche.booking", "cn.caocaokeji.user", "com.t3go.passenger",
        "com.sina.weibo", "com.xingin.xhs", "com.zhihu.android", "com.ss.android.ugc.aweme", "com.smile.gifmaker",
    )

    /**
     * 这一步能不能记固定输入词:前后的包名至少认得一个、都不在 [NO_FIXED_INPUT_APPS] 里,而且输入在搜索框里
     * (角色、名字或资源 ID 里有 search / 搜索 / 查找)。系统设置也必须有搜索框证据,不能把设备名称、SSID、账号字段当固定词。
     * 收件人、姓名、地址、备注这类表单框里原话没有的字多半是从记忆、通讯录里拿来的个人信息,不记。
     */
    fun fixedInputAllowed(packages: List<String?>, role: String?, name: String?, resourceId: String?): Boolean {
        val known = packages.filterNotNull()
        if (known.isEmpty() || known.any { p -> NO_FIXED_INPUT_APPS.any { p == it || p.startsWith("$it.") } }) return false
        val search = listOfNotNull(role, name, resourceId).any { SEARCH_FIELD.containsMatchIn(it) }
        return search && (!known.any(SettingToggle::isSettings) ||
            (role?.substringAfterLast('.')?.lowercase() in INPUT_ROLES &&
                !PRIVATE_SETTING_FIELD.containsMatchIn(resourceId.orEmpty())))
    }

    private val SEARCH_FIELD = Regex("search|搜索|查找", RegexOption.IGNORE_CASE)

    /** 文字里的槽号。 */
    fun slotNumbers(text: String): List<Int> = SLOT.findAll(text).map { it.groupValues[1].toInt() }.toList()

    /** 去掉槽占位后的文字。 */
    fun withoutSlots(text: String): String = SLOT.replace(text, "")

    private fun squash(s: String) = s.filterNot { it.isWhitespace() }

    /**
     * 按模板从原话里取出槽值(按 {1}、{2} 的编号排)。模板的固定文字要和原话逐字对上(空白不算),
     * 每个槽都要取到非空的字;对不上返回 null。
     */
    fun slotValues(template: String, goal: String, slots: Int): List<String>? {
        val nums = slotNumbers(template)
        if (nums.size != slots || nums.toSet() != (1..slots).toSet()) return null
        if (slots == 0) return if (squash(template) == squash(goal)) emptyList() else null
        val pattern = StringBuilder("^")
        var last = 0
        for (m in SLOT.findAll(template)) {
            pattern.append(fixed(template.substring(last, m.range.first)))
            pattern.append("(.+?)")
            last = m.range.last + 1
        }
        pattern.append(fixed(template.substring(last))).append("$")
        val m = Regex(pattern.toString(), RegexOption.DOT_MATCHES_ALL).find(goal.trim()) ?: return null
        val byNum = nums.withIndex().associate { (i, n) -> n to m.groupValues[i + 1].trim() }
        val values = (1..slots).map { byNum.getValue(it) }
        return values.takeIf { v -> v.all { it.isNotEmpty() } }
    }

    /** 固定文字逐字比,空白可多可少。 */
    private fun fixed(s: String): String =
        s.filterNot { it.isWhitespace() }.map { Regex.escape(it.toString()) + "\\s*" }.joinToString("", prefix = "\\s*")
}
