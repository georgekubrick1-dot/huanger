package ai.xianhuang.agent.vault

/** 密码箱条目封给 VPK / 用 VSK 解开(契约 4.5 的 ECIES),实现放在 account 包的 E2eCodec,这里只转一层免得 vault 直接依赖同步细节。 */
internal object SyncSeal {
    fun seal(vpk: ByteArray, account: String, name: String, plain: ByteArray): ByteArray =
        ai.xianhuang.agent.account.E2eCodec.sealVaultEntry(vpk, account, name, plain)

    fun open(vsk: ByteArray, vpk: ByteArray, account: String, name: String, sealed: ByteArray): ByteArray =
        ai.xianhuang.agent.account.E2eCodec.openVaultEntry(vsk, vpk, account, name, sealed)
}
