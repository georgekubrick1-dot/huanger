package ai.xianhuang.agent.core.ride

import ai.xianhuang.agent.core.biz.BizCardItem

/**
 * 打车结果卡(Figma「打车结果卡 RideResultCard」)的数据:司机接单后,晃儿从打车 App 接单页读到什么就填什么。
 * 不认哪个打车 App:平台名是 Agent 传进来的原文(滴滴出行、高德打车、美团打车……),卡片照原样显示。
 * 每个字段都可以为空,不同 App 接单页给的信息不一样;缺哪个就不显示哪个,尾号缺了用兜底文字([phoneLine])。
 * 价格按 App 原文显示(「约10.7元」「一口价 23元」),不换算。
 */
data class RideResult(
    /** 状态,如「司机已接单」;空时显示 [DEFAULT_STATUS]。 */
    val status: String? = null,
    /** 平台,如「滴滴出行」「高德打车」,原样显示。 */
    val platform: String? = null,
    /** 几分钟到,原文,如「4分钟」「约3分钟到达」。 */
    val eta: String? = null,
    /** 司机离上车点多远,原文,如「1.2公里」「800米」。 */
    val distance: String? = null,
    /** 车牌,如「鄂A·F7Q29」。 */
    val plate: String? = null,
    val pickup: String? = null,
    val dropoff: String? = null,
    /** 价格原文,如「预估约10.7元」「一口价 23元」。 */
    val price: String? = null,
    /** 乘客手机尾号(4 位数字);读不到为空。 */
    val phoneTail: String? = null,
    /** 车型原文,如「快车」「经济型」(0.7.1:MCP 叫车挂单卡用)。 */
    val carType: String? = null,
    /** 订单号原文(0.7.1:MCP 叫车挂单卡用)。 */
    val orderId: String? = null,
    /**
     * 还在等司机接单(0.7.1 待修清单第 9 节):下单类 MCP 工具已挂单、司机还没接。卡上放「刷新状态」「取消叫车」两个按钮,
     * 尾号行不显示(还没有司机)。
     */
    val pending: Boolean = false,
) {
    /** 状态行。 */
    val statusLine: String get() = status ?: DEFAULT_STATUS

    /** 状态下面那一行:「平台 · 距您 X」;两样都没有为 null(不显示这一行)。 */
    val subLine: String? get() = listOfNotNull(platform, carType, distance?.let { if (it.startsWith("距")) it else "距您 $it" })
        .joinToString(" · ").ifEmpty { null }

    /** 右上角胶囊:「4分钟到」;没有为 null(不显示胶囊)。 */
    val etaTag: String? get() = eta?.let { e -> if (e.endsWith("到") || e.endsWith("到达")) e else "${e}到" }

    /** 价格行拆成标签和金额:原文里已带「预估」「一口价」等字样就整句当金额,否则前面补「预估」;没有价格为 null。 */
    val priceLabel: String? get() = price?.let { p -> if (PRICE_WORDS.any { p.startsWith(it) }) null else "预估" }

    /** 尾号行:读到就「乘车人手机尾号XXXX」,读不到也不隐藏,写兜底文字。 */
    val phoneLine: String get() = phoneTail?.let { "$PHONE_PREFIX$it" } ?: PHONE_FALLBACK

    /** 卡片上显示的车牌:按设计稿统一成「鄂A·F7Q29」(省份简称 + 字母 + · + 号码)。只改显示,[plate] 原文不动。 */
    val plateLine: String? get() = plate?.let(::displayPlate)

    /** 上车、下车两行要不要画(都没有就不画这一块)。 */
    val hasStops: Boolean get() = pickup != null || dropoff != null

    /** 存进对话卡片批次的样子:都放在 [BizCardItem.extra] 里,界面再读回来([of])。[mapPath] 是裁好的地图图片文件。 */
    fun toCard(id: String, mapPath: String?): BizCardItem = BizCardItem(
        entityType = TYPE, entityId = id, title = statusLine, subtitle = subLine,
        extra = buildMap {
            status?.let { put(K_STATUS, it) }; platform?.let { put(K_PLATFORM, it) }; eta?.let { put(K_ETA, it) }
            distance?.let { put(K_DISTANCE, it) }; plate?.let { put(K_PLATE, it) }; pickup?.let { put(K_PICKUP, it) }
            dropoff?.let { put(K_DROPOFF, it) }; price?.let { put(K_PRICE, it) }; phoneTail?.let { put(K_PHONE, it) }
            mapPath?.let { put(K_MAP, it) }
            carType?.let { put(K_CAR, it) }; orderId?.let { put(K_ORDER, it) }
            if (pending) put(K_PENDING, "1")
        },
    )

    companion object {
        /** 对话卡片批次里打车结果卡的类型。 */
        const val TYPE = "ride_result"
        /** 出卡的工具。 */
        const val TOOL = "ride_result_card"
        const val DEFAULT_STATUS = "司机已接单"
        const val PHONE_PREFIX = "乘车人手机尾号"
        const val PHONE_FALLBACK = "上车后请报您的手机尾号"
        const val K_MAP = "mapPath"
        /** 挂单等接单时的默认状态。 */
        const val PENDING_STATUS = "等待司机接单"
        private const val K_CAR = "carType"; private const val K_ORDER = "orderId"; private const val K_PENDING = "pending"
        private const val K_STATUS = "status"; private const val K_PLATFORM = "platform"; private const val K_ETA = "eta"
        private const val K_DISTANCE = "distance"; private const val K_PLATE = "plate"; private const val K_PICKUP = "pickup"
        private const val K_DROPOFF = "dropoff"; private const val K_PRICE = "price"; private const val K_PHONE = "phoneTail"
        private val PRICE_WORDS = listOf("预估", "一口价", "预计", "实付", "车费", "价格")
        private val TAIL = Regex("""\d{4}""")

        /**
         * 工具参数 → 卡片数据:每个字段去掉首尾空白,空串当没有;字段太长截断(卡片放不下)。
         * 尾号只认 4 位数字(读到「尾号8109」「8109」都行),认不出当没读到。
         */
        /** 中国大陆车牌:省份简称、发牌机关字母、(可有的分隔:· • . 空格)、5 位普通或 6 位新能源号码(可打码 *),或 4~5 位加挂/学/警等尾字。 */
        private val PLATE = Regex(
            """^([京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼])\s*([A-Za-z])\s*[·•.．・]?\s*([A-Za-z0-9*＊]{5,6}|[A-Za-z0-9*＊]{4,5}[挂学警港澳领试超])$""",
        )

        /**
         * 车牌显示格式:所有打车 App 通用。原文已带「·」「•」「.」或空格的统一成一个「·」;打码的(鄂A**Q29)照样在字母后加点;
         * 认不出的(外国车牌、只有尾号、空的)原样返回。
         */
        fun displayPlate(raw: String): String {
            val m = PLATE.matchEntire(raw.trim()) ?: return raw
            val (province, letter, rest) = m.destructured
            return "$province${letter.uppercase()}·${rest.uppercase()}"
        }

        fun parse(get: (String) -> String?): RideResult {
            fun f(k: String, max: Int = 40) = get(k)?.trim()?.takeIf(String::isNotEmpty)?.take(max)
            return RideResult(
                status = f(K_STATUS, 16), platform = f(K_PLATFORM, 16), eta = f(K_ETA, 16), distance = f(K_DISTANCE, 16),
                plate = f(K_PLATE, 16), pickup = f(K_PICKUP), dropoff = f(K_DROPOFF), price = f(K_PRICE, 24),
                phoneTail = f(K_PHONE)?.let { TAIL.findAll(it).lastOrNull()?.value },
                carType = f(K_CAR, 16), orderId = f(K_ORDER, 40), pending = get(K_PENDING) == "1",
            )
        }

        /** 对话卡片批次里的一张 → 卡片数据;不是打车结果卡为 null。 */
        fun of(type: String, extra: Map<String, String>): RideResult? =
            if (type != TYPE) null else parse(extra::get)

        /** 参数名(工具定义和说明用同一套)。 */
        val FIELDS = listOf(K_STATUS, K_PLATFORM, K_ETA, K_DISTANCE, K_PLATE, K_PICKUP, K_DROPOFF, K_PRICE, K_PHONE)
    }
}

/**
 * 要裁的地图范围:左、上、右、下,和 phone_tap、读屏元素同一套 0–999 网格(模型看到的位置都是这套,不是屏幕像素),
 * 正好是 [ai.xianhuang.agent.core.vision.ImageOps.crop] 要的框。
 */
object RideMapBox {
    /** 地图至少这么大(截图像素)才裁;太小的框多半是读错了,不出地图。 */
    const val MIN_SIDE = 80

    /** 框合法时返回夹到 0..999 的框;格式不对、夹完反了或换成像素后太小的为 null(不显示地图)。 */
    fun normalized(box: List<Int>?, width: Int, height: Int): IntArray? {
        if (box == null || box.size != 4 || width <= 1 || height <= 1) return null
        val c = box.map { it.coerceIn(0, 999) }
        val (l, t, r, b) = c
        if ((r - l) * width / 1000 < MIN_SIDE || (b - t) * height / 1000 < MIN_SIDE) return null
        return intArrayOf(l, t, r, b)
    }
}
