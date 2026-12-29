package ai.xianhuang.agent.ui.biz

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * 会员中心与情报站的页面状态(同 BizStates.kt 的写法,单测用 FakePages 跑)。
 */

// ---------- 会员中心 ----------

/** 会员中心:总等级、成长线、认证、佩戴;下面是贡献记录(可按线筛)。 */
class MembershipState(private val pages: BizPages, scope: CoroutineScope, initialTrack: String? = null) : Noticing(scope) {
    private val _info = MutableStateFlow<Loadable<MembershipInfo>>(Loadable.Loading)
    val info: StateFlow<Loadable<MembershipInfo>> = _info.asStateFlow()
    private val _track = MutableStateFlow(initialTrack)
    /** 贡献记录筛的线;null 是全部。 */
    val track: StateFlow<String?> = _track.asStateFlow()
    private val _units = MutableStateFlow(newUnits())
    val units: StateFlow<Pager<UnitItem>> = _units.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _saved = MutableStateFlow(0)
    /** 佩戴保存成功的次数;佩戴页看到变化就返回。 */
    val saved: StateFlow<Int> = _saved.asStateFlow()
    private val _name = MutableStateFlow<String?>(null)
    /** 会员卡上的昵称;取不到就不显示。 */
    val name: StateFlow<String?> = _name.asStateFlow()

    fun load() {
        loadCached(_info, pages.myAccountId, MeState.MEMBERSHIP) { pages.membership() }
        if (_name.value == null) scope.launch { _name.value = runCatching { pages.user("me").displayName }.getOrNull() }
    }

    fun selectTrack(code: String?) {
        if (_track.value == code) return
        _track.value = code
        _units.value = newUnits()
    }

    /** 佩戴:[codes] 为 null 回到默认。超过 [MAX_FEATURED] 个不发。 */
    fun setFeatured(codes: List<String>?) {
        if (_saving.value) return
        if (codes != null && codes.size > MAX_FEATURED) { say("最多佩戴 $MAX_FEATURED 枚"); return }
        _saving.value = true
        scope.launch {
            attempt {
                _info.value = Loadable.Ready(pages.setFeaturedBadges(codes).also { BizMemo.put(pages.myAccountId, MeState.MEMBERSHIP, it) })
                say("佩戴已更新")
                _saved.update { it + 1 }
            }
            _saving.value = false
        }
    }

    private fun newUnits(): Pager<UnitItem> {
        val t = _track.value
        return Pager(scope) { c, l -> pages.membershipUnits(t, c, l) }
    }

    companion object {
        const val MAX_FEATURED = 3
    }
}

/**
 * 升级庆祝:实时推送(`membership.upgraded`)或回到前台的活跃日接口带回来的升级排队弹;
 * 离线错过的,打开会员数据时按每条线的 maxLevelAt 比上次庆祝过的时间补弹(后端 docs/membership.md)。
 */
/**
 * [shownStore] 记着已经弹过的 (线, 等级):同一次升级经 activeDay、实时推送、离线补弹三路各来一次也只弹一次,
 * 关掉后回前台不再弹。读写由调用方按账号持久化(MembershipPulse 用 SharedPreferences)。
 */
class Celebrations(private val shownStore: ShownStore = ShownStore.Memory()) {
    interface ShownStore {
        fun load(): Set<String>
        fun save(keys: Set<String>)
        class Memory : ShownStore {
            private var keys = emptySet<String>()
            override fun load() = keys
            override fun save(keys: Set<String>) { this.keys = keys }
        }
    }

    private val _pending = MutableStateFlow<List<UpgradeItem>>(emptyList())
    val pending: StateFlow<List<UpgradeItem>> = _pending.asStateFlow()

    fun add(upgrades: List<UpgradeItem>) {
        val seen = shownStore.load()
        val fresh = upgrades.filter { key(it) !in seen }
        if (fresh.isNotEmpty()) _pending.update { merge(it + fresh) }
    }

    /** 弹窗关掉(好的、返回、去看看都算):这一批记成已弹过,再来不弹。 */
    fun shown() {
        val now = _pending.value
        if (now.isNotEmpty()) shownStore.save(shownStore.load() + now.map(::key))
        _pending.update { emptyList() }
    }

    /** 退出登录:清掉排队的,不记成已弹过。 */
    fun clear() = _pending.update { emptyList() }

    companion object {
        /**
         * 同一条线连升几次(实时推送一次一条、离线补弹又来一遍)只留最高的一级;
         * 成长线按第一次出现的顺序,总等级放最后。
         */
        fun merge(list: List<UpgradeItem>): List<UpgradeItem> {
            val best = LinkedHashMap<String?, UpgradeItem>()
            list.forEach { u -> val old = best[u.code]; if (old == null || u.toLevel > old.toLevel) best[u.code] = u }
            return best.values.filter { it.code != null } + best.values.filter { it.code == null }
        }

        /** 一句话:「干饭雷达升到 L3、总等级升到 L1」。 */
        /** 一次升级的身份:哪条线(总等级为 TOTAL)升到几级。 */
        fun key(u: UpgradeItem): String {
            val code = u.code ?: "TOTAL"
            // 0.7.2 契约 I-4:开路人、总等级(及服务端已不展示的修路人线)按新规则清零,庆祝记录加规则版本前缀,清零后重新升级照常弹
            return if (code in RESET_V2) "$RULE_V2:$code:${u.toLevel}" else "$code:${u.toLevel}"
        }
        const val RULE_V2 = "r2"
        private val RESET_V2 = setOf("TOTAL", "LUSHU_PIONEER", "ROUTE_FIXER")

        fun text(list: List<UpgradeItem>): String = list.joinToString("、") { "${it.name}升到 L${it.toLevel}" }
    }
}

// ---------- 情报站 ----------

/** 情报站首页:三种投稿入口、我的投稿(可按类型筛)。 */
class TipsState(private val pages: BizPages, scope: CoroutineScope) : Noticing(scope) {
    private val _kind = MutableStateFlow<TipKind?>(null)
    val kind: StateFlow<TipKind?> = _kind.asStateFlow()
    private val _list = MutableStateFlow(newList())
    val list: StateFlow<Pager<TipItem>> = _list.asStateFlow()

    fun select(kind: TipKind?) {
        if (_kind.value == kind) return
        _kind.value = kind
        _list.value = newList()
    }

    /** 投完回来:从第一页重取。 */
    fun refresh() = _list.value.refresh()

    private fun newList(): Pager<TipItem> {
        val k = _kind.value
        return Pager(scope) { c, l -> pages.myTips(k, c, l) }
    }
}

class TipDetailState(private val pages: BizPages, scope: CoroutineScope, val id: String) : Noticing(scope) {
    private val _tip = MutableStateFlow<Loadable<TipItem>>(Loadable.Loading)
    val tip: StateFlow<Loadable<TipItem>> = _tip.asStateFlow()
    fun load() = loadCached(_tip, pages.myAccountId, "tip:$id") { pages.tip(id) }
}

/**
 * 写一条投稿(新投或驳回后重提)。先取表单规则([TipOptionsInfo]);重提时把原投稿填回来。
 * 图片选好就上传,传完才能提交;提交失败可再点,同一份内容用同一个幂等键,内容改了换新键。
 */
class TipComposeState(
    private val pages: BizPages,
    scope: CoroutineScope,
    val kind: TipKind,
    val resubmissionOfId: String? = null,
) : Noticing(scope) {
    data class Ready(val options: TipOptionsInfo, val rule: TipRule)

    private val _setup = MutableStateFlow<Loadable<Ready>>(Loadable.Loading)
    val setup: StateFlow<Loadable<Ready>> = _setup.asStateFlow()
    private val _form = MutableStateFlow(TipFormState(cityCode = BizPage.DEFAULT_CITY))
    val form: StateFlow<TipFormState> = _form.asStateFlow()
    private val _locating = MutableStateFlow(false)
    val locating: StateFlow<Boolean> = _locating.asStateFlow()
    private val _submitting = MutableStateFlow(false)
    val submitting: StateFlow<Boolean> = _submitting.asStateFlow()
    private val _uploading = MutableStateFlow(0)
    val uploading: StateFlow<Int> = _uploading.asStateFlow()
    private val _done = MutableStateFlow<TipItem?>(null)
    /** 提交成功的那条;页面看到后退出。 */
    val done: StateFlow<TipItem?> = _done.asStateFlow()
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private var key: String? = null
    private var keyFor: TipFormState? = null

    fun load() = loadInto(_setup) {
        val o = pages.tipOptions()
        val rule = o.rule(kind) ?: throw BizError(0, "UNKNOWN", "暂时不能投这类情报")
        if (resubmissionOfId != null) {
            val orig = pages.tip(resubmissionOfId)
            _form.value = TipForms.prefill(orig).let { it.copy(cityCode = it.cityCode ?: BizPage.DEFAULT_CITY) }
        } else if (_form.value.spot == null) {
            locate()
        }
        Ready(o, rule)
    }

    fun edit(transform: (TipFormState) -> TipFormState) { _form.update(transform); _problem.value = null }

    fun toggleReason(code: String, max: Int) = edit { f ->
        when {
            code in f.reasons -> f.copy(reasons = f.reasons - code)
            f.reasons.size >= max -> { say("最多选 $max 个推荐理由"); f }
            else -> f.copy(reasons = f.reasons + code)
        }
    }

    /** 取当前位置(GCJ-02)和地址。 */
    fun locate() {
        if (_locating.value) return
        _locating.value = true
        scope.launch {
            val spot = runCatching { pages.tipSpot() }.getOrNull()
            if (spot == null) say("没有拿到位置，请在系统设置里允许定位后再试")
            else edit { it.copy(spot = spot) }
            _locating.value = false
        }
    }

    fun addImage(image: PickedImage, max: Int) {
        if (_form.value.images.size >= max) { say("最多 $max 张图片"); return }
        edit { it.copy(images = it.images + TipFormImage(image.uri)) }
        _uploading.update { it + 1 }
        scope.launch {
            try {
                val id = pages.uploadTipImage(image.bytes, image.mimeType)
                edit { f -> f.copy(images = f.images.map { if (it.localUri == image.uri && it.mediaId == null) it.copy(mediaId = id) else it }) }
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                edit { f -> f.copy(images = f.images.filterNot { it.localUri == image.uri && it.mediaId == null }) }
                say("图片没传上去：${BizCopy.errorText(e.asBizError())}")
            } finally {
                _uploading.update { it - 1 }
            }
        }
    }

    fun removeImage(index: Int) = edit { f -> f.copy(images = f.images.filterIndexed { i, _ -> i != index }) }

    fun submit() {
        val ready = (_setup.value as? Loadable.Ready)?.value ?: return
        if (_submitting.value) return
        val f = _form.value
        TipForms.problem(ready.rule, ready.options.maxReasons, f)?.let { _problem.value = it; return }
        if (keyFor != f) { key = pages.newIdempotencyKey(); keyFor = f }
        _submitting.value = true
        scope.launch {
            try {
                _done.value = pages.submitTip(TipForms.submission(kind, f, resubmissionOfId), key!!)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                val err = e.asBizError()
                _problem.value = when (err.code) {
                    "TIP_NOT_RESUBMITTABLE" -> "这条投稿不能再重新提交了"
                    "RATE_LIMITED" -> "投得太快了，歇一会儿再投"
                    else -> BizCopy.errorText(err)
                }
            } finally {
                _submitting.value = false
            }
        }
    }
}
