package ai.xianhuang.agent.task

import android.content.Context
import ai.xianhuang.agent.core.followup.DeliveryFollowup
import ai.xianhuang.agent.core.followup.DeliveryFollowupPort
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.settings.FeatureFlags

/**
 * 外卖跟进的宿主端口:计划走 [TriggerRuntime](安排里的定时任务),开关是 [FeatureFlags.deliveryFollowup](默认开)。
 * 设置页、settings_set、order_followup op=off/on 都经 [setEnabled] 改开关,关掉时一并撤掉全部 `delivery:` 组。
 */
class DeliveryFollowupHost(private val context: Context) : DeliveryFollowupPort {
    override fun enabled(): Boolean = enabled(context)

    override fun setEnabled(on: Boolean): Int = setEnabled(context, on)

    /** 建跟进也是「生成安排」:同一单的几条(同一组)只算一次,见 AgendaHeadsUp。 */
    override fun schedule(trigger: TriggerDefinition): Scheduled = TriggerRuntime.schedule(context, trigger).also {
        ai.xianhuang.agent.settings.AgendaHeadsUp.created(context, trigger.originRun ?: trigger.group ?: trigger.id)
    }

    override fun all(): List<TriggerDefinition> =
        TriggerRuntime.list(context).filter { it.group?.startsWith(DeliveryFollowup.GROUP_PREFIX) == true }

    override fun remove(id: String): Boolean {
        if (TriggerRuntime.list(context).none { it.id == id }) return false
        TriggerRuntime.remove(context, id)
        return true
    }

    override fun removeGroup(group: String): Int = TriggerRuntime.removeGroup(context, group)

    override fun enabledCount(): Int = TriggerRuntime.list(context).count { it.enabled }

    companion object {
        fun enabled(context: Context): Boolean = FeatureFlags.get(context).deliveryFollowup()

        /** 改开关;关掉时撤掉全部 `delivery:` 组的计划(连同系统闹钟重新布置),返回撤掉了几条。 */
        fun setEnabled(context: Context, on: Boolean): Int {
            FeatureFlags.get(context).setDeliveryFollowup(on)
            return if (on) 0 else TriggerRuntime.removeGroupPrefix(context, DeliveryFollowup.GROUP_PREFIX)
        }
    }
}
