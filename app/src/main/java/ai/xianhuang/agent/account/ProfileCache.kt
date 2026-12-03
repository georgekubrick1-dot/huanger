package ai.xianhuang.agent.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 抽屉头部、个人入口要显示的那点资料:昵称、头像、等级。属于 [owner] 这个账号(登录的账号 id)。 */
data class ProfileCard(
    val owner: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val avatarSeed: String? = null,
    val level: Int? = null,
)

/**
 * 当前账号资料的内存缓存:抽屉每次进组合(从「记忆」「路书」返回)都先显示上次取到的,后台再刷新,
 * 不再先闪一下打码手机号和默认头像(vivo Y37 0.6.14 RC1)。只认当前登录的账号,换号、退出后读不到旧资料。
 */
class ProfileCache {
    private val _card = MutableStateFlow<ProfileCard?>(null)
    val card: StateFlow<ProfileCard?> = _card.asStateFlow()

    /** [account] 的缓存;不是这个账号的(或没有)返回 null。 */
    fun of(account: String?): ProfileCard? = _card.value?.takeIf { account != null && it.owner == account }

    /** 记下新取到的资料;不是当前账号的不记(取的过程中换了号)。 */
    fun put(current: String?, card: ProfileCard) {
        if (current != null && card.owner == current) _card.value = card
    }

    /** 只更新等级(会员信息比主页晚到)。 */
    fun putLevel(current: String?, level: Int?) {
        val c = of(current) ?: return
        if (level != null && level > 0 && level != c.level) _card.value = c.copy(level = level)
    }

    fun clear() { _card.value = null }
}
