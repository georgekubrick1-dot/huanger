package ai.xianhuang.agent.account

import ai.xianhuang.agent.vault.VaultStore

/**
 * 云端同步钥匙的几个动作(ADR 0048「16:04 修订」),把服务端密钥包([E2eSync])和本机包装([VaultStore])串起来,界面
 * (`SyncKeyDialogs`)只管步骤和文案。每个动作的 [localKey] 都是这一次输对 6 位二次验证密码(或刚设好)解开的密码箱数据钥,
 * 调用方用完清零;这里拿到的同步钥 K、VSK 用完也清零。
 *
 * - 开通:[prepare] 生成 K、密码箱密钥对和 24 位恢复码 → 用户确认保存好恢复码 → [commitSetup] 建包、用二次验证密码包本机钥匙;
 * - 新设备或重装:[unlock] 用恢复码解开 → [finishUnlock] 用二次验证密码包本机钥匙后才开始同步(中途取消就不同步、不覆盖云端);
 * - 重置:[prepare] → 确认 → [reset] 清空云端、换新 K;
 * - 重新生成恢复码:[newRecoveryCode] → 确认 → [rotateRecovery] 只重包 recovery,旧恢复码作废。
 */
internal class SyncKeyActions(private val e2e: E2eSync, private val store: VaultStore) {

    fun prepare(account: String): Triple<SyncKeyPackage, SyncKeyPackage.Unwrapped, String> = e2e.prepare(account)

    fun newRecoveryCode(): String = SyncKeyPackage.newRecoveryCode()

    /** 建包([E2eSync.commitSetup]);成功后把 K、VSK 用本机数据钥包进密码箱。[prepared] 的钥由这里清零。 */
    fun commitSetup(account: String, localKey: ByteArray, prepared: Triple<SyncKeyPackage, SyncKeyPackage.Unwrapped, String>): E2eSync.Commit {
        val (pkg, keys) = prepared
        try {
            val r = e2e.commitSetup(account, pkg, keys)
            if (r is E2eSync.Commit.Ok) store.adoptSyncKeys(localKey, keys.k, keys.vsk, pkg.vpk, account)
            return r
        } finally { keys.wipe() }
    }

    fun unlock(account: String, code: String): SyncKeyPackage.Unlock = e2e.unlock(account, code)

    /** 恢复码解开之后:用本机数据钥包好 K、VSK,再让同步开始。[keys] 由这里清零。 */
    fun finishUnlock(account: String, localKey: ByteArray, keys: SyncKeyPackage.Unwrapped): Boolean {
        try {
            val vpk = e2e.vaultPublicKey(account) ?: return false
            store.adoptSyncKeys(localKey, keys.k, keys.vsk, vpk, account)
            e2e.acceptUnlocked(account, keys)
            return true
        } finally { keys.wipe() }
    }

    /** 重置:清空云端、换上新钥;本机旧的同步封装作废后用新钥重新包。[prepared] 的钥由这里清零。 */
    fun reset(account: String, localKey: ByteArray, prepared: Triple<SyncKeyPackage, SyncKeyPackage.Unwrapped, String>): Boolean {
        val (pkg, keys) = prepared
        try {
            if (!e2e.reset(account, pkg, keys)) return false
            store.dropSync()
            store.adoptSyncKeys(localKey, keys.k, keys.vsk, pkg.vpk, account)
            return true
        } finally { keys.wipe() }
    }

    sealed interface Rotate {
        data object Ok : Rotate
        /** 这台手机没有用二次验证密码包着的同步钥(比如清空过密码箱):换不了,要在已接上的手机上换,或重置。 */
        data object NoLocalCopy : Rotate
        /** 别的设备已重置:本机 K 已丢掉,要输入新恢复码。 */
        data object KeyChanged : Rotate
        data object Conflict : Rotate
    }

    /** 重新生成恢复码:从本机包装解开 K、VSK,用 [code] 重包 recovery,覆盖服务端。旧恢复码随即作废。 */
    fun rotateRecovery(account: String, localKey: ByteArray, code: String): Rotate {
        val (k, vsk) = store.syncSecrets(localKey) ?: return Rotate.NoLocalCopy
        val keys = SyncKeyPackage.Unwrapped(k, vsk)
        try {
            return when (e2e.rotateRecovery(account, keys, code)) {
                E2eSync.Rotate.Ok -> Rotate.Ok
                E2eSync.Rotate.KeyChanged -> { store.dropSync(); Rotate.KeyChanged }
                E2eSync.Rotate.Conflict -> Rotate.Conflict
            }
        } finally { keys.wipe() }
    }

    /** 新设备发起「用旧手机授权」配对请求。 */
    fun startHandoff(deviceName: String? = null): E2eSync.HandoffSession = e2e.startHandoff(deviceName)

    /** 新设备轮询配对结果;解开后返回 [E2eSync.HandoffPoll.Approved],随后同样走 [finishUnlock] 设本机二次验证密码后启用同步。 */
    fun pollHandoff(account: String, session: E2eSync.HandoffSession): E2eSync.HandoffPoll = e2e.pollHandoff(account, session)

    /** 旧设备点「取消」:真的拒绝这次配对请求,新手机马上看到「对方已拒绝」。 */
    fun rejectHandoff(pending: E2eSync.PendingHandoff): Boolean = e2e.rejectHandoff(pending)

    sealed interface HandoffApprove {
        data object Ok : HandoffApprove
        data object NoLocalCopy : HandoffApprove
        data object Expired : HandoffApprove
        data object Used : HandoffApprove
        data object KeyChanged : HandoffApprove
    }

    /** 旧设备核对 6 位配对码并输对二次验证密码后:解开本机 K、VSK,用新手机公钥 ECDH 加密上传并立即抹除明文。 */
    fun approveHandoff(account: String, localKey: ByteArray, pending: E2eSync.PendingHandoff): HandoffApprove {
        val (k, vsk) = store.syncSecrets(localKey) ?: return HandoffApprove.NoLocalCopy
        val keys = SyncKeyPackage.Unwrapped(k, vsk)
        try {
            return when (e2e.approveHandoff(account, pending, keys)) {
                E2eSync.HandoffApprove.Ok -> HandoffApprove.Ok
                E2eSync.HandoffApprove.Expired -> HandoffApprove.Expired
                E2eSync.HandoffApprove.Used -> HandoffApprove.Used
                E2eSync.HandoffApprove.KeyChanged -> { store.dropSync(); HandoffApprove.KeyChanged }
            }
        } finally { keys.wipe() }
    }
}
