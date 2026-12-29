package ai.xianhuang.agent.rn

import ai.xianhuang.agent.i18n.ResourceTexts
import ai.xianhuang.agent.i18n.UiText
import ai.xianhuang.agent.i18n.UiTexts
import android.content.Context

/** Process-global lease, not general app initialization. Run ONE method per fresh instrumentation
 * process: even sequential reuse is refused. This guard excludes cooperating fixture tests; unrelated
 * writers cannot be locked by androidTest, so null-on-entry and identity-on-exit fail closed instead
 * of overwriting their source. No AppLanguage, HuangerApp or account/service initialization.
 */
internal class AgendaFixtureTexts private constructor(private val previous: UiTexts?, private val owned: UiTexts) : AutoCloseable {
    companion object {
        private val lock = Any()
        private var used = false
        private var owner: AgendaFixtureTexts? = null

        fun acquire(target: Context): AgendaFixtureTexts = synchronized(lock) {
            check(!used && owner == null) { "Run one fixture method in a fresh instrumentation process; concurrent/reused source refused" }
            used = true
            val previous = UiText.source
            check(previous == null) { "Fresh plain Application must have null UiText.source; refusing existing initialization" }
            val source = ResourceTexts { target.resources }
            AgendaFixtureTexts(previous, source).also { lease ->
                owner = lease
                UiText.source = source
            }
        }
    }

    // IDs mirror RnPlans.snapshot labels, not the locale of the instrumentation APK.
    val expectedLabels: Map<String, String> = mapOf(
        "openChat" to ai.xianhuang.agent.R.string.plans_open_chat,
        "delete" to ai.xianhuang.agent.R.string.confirm_delete,
        "deleteTitle" to ai.xianhuang.agent.R.string.plans_delete_title,
        "empty" to ai.xianhuang.agent.R.string.plans_empty,
        "editTime" to ai.xianhuang.agent.R.string.plans_edit_time,
        "editTitle" to ai.xianhuang.agent.R.string.plans_edit_title,
        "cancel" to ai.xianhuang.agent.R.string.cancel,
    ).mapValues { (key, id) ->
        owned.string(id, emptyArray()).also { check(it.isNotBlank()) { "Empty target resource: $key" } }
    }

    private var restoreAttempt: String = "not attempted"

    fun summary(): String = synchronized(lock) {
        "texts owner=${owner === this} sourceOwned=${UiText.source === owned} source=${UiText.source} previous=$previous restoredPrevious=${UiText.source === previous} restore=$restoreAttempt"
    }

    override fun close() = synchronized(lock) {
        val ownerMatched = owner === this
        val sourceMatched = UiText.source === owned
        restoreAttempt = "ownerMatched=$ownerMatched sourceMatched=$sourceMatched"
        check(ownerMatched) { "Fixture text lease owner changed" }
        check(sourceMatched) { "UiText.source replaced by another writer; refusing to overwrite it" }
        UiText.source = previous
        owner = null
        restoreAttempt += " completed=true"
        check(UiText.source === previous && UiText.source !== owned)
    }
}
