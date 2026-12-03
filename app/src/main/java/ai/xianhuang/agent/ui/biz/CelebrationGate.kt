package ai.xianhuang.agent.ui.biz

/**
 * 升级庆祝浮层什么时候弹(0727):以前收到就弹，分享路书后的「升级啦」正好盖住刚出来的结果卡
 * (「已发布成路书」那一行看不到)。现在等结果卡展示完再弹：
 * - 对话里还有任务在跑(或正在自动分享)时不弹；
 * - 最近一张结果卡出现、或它下面的分享状态刚变过，先让它停留 [DWELL_MS] 再弹。
 * 排队的升级不丢，条件满足后照常弹(见 [Celebrations])。
 */
object CelebrationGate {
    /** 结果卡出来后至少停留这么久，浮层才盖上来。 */
    const val DWELL_MS = 5_000L

    /**
     * 还要等多久(毫秒)才能弹：0 = 现在就能弹；null = 有任务在跑，等它结束再算。
     * [cardChangedAt] 是最近一张结果卡出现或分享状态变化的时刻(没有为 0)。
     */
    fun waitMs(busy: Boolean, cardChangedAt: Long, now: Long): Long? = when {
        busy -> null
        cardChangedAt <= 0L -> 0L
        else -> (cardChangedAt + DWELL_MS - now).coerceAtLeast(0L)
    }
}
