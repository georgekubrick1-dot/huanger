package ai.xianhuang.agent.task

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 小窗上「X 自己禁止截屏」/「暂时取不到画面」这句说明什么时候该去认、什么时候该撤(纯逻辑,[TaskRun] 用)。
 *
 * 说明只描述副屏的黑帧:小窗来源是这块副屏、且副屏此刻在出黑帧时才去认;
 * 来源切到网页(或别的不是这块副屏的来源)就撤掉,切回副屏时按此刻的黑帧状态重新认。
 * 以前只跟着副屏黑帧变化走,任务从淘宝改到网页后,小窗已是网页画面,上面还压着淘宝的旧说明。
 */
internal object SecureNoteSource {
    fun probes(black: Boolean, previewOnWeb: Boolean): Boolean = black && !previewOnWeb

    /** true = 去认是哪个 App 禁止截屏;false = 撤掉说明。只在结论变化时发。 */
    fun requests(black: Flow<Boolean>, previewOnWeb: Flow<Boolean>): Flow<Boolean> =
        combine(black, previewOnWeb, ::probes).distinctUntilChanged()
}
