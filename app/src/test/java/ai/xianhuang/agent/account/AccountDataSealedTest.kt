package ai.xianhuang.agent.account

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提醒(定时任务)按设计只在本机(`docs/decisions/0013`、后端 `docs/agenda.md`:「提醒仍在手机」「不做定时提醒云化」),
 * 不进 `/v1/agenda`。换账号的隔离靠按账号封存:账本和旁路文件都要在封存清单里,换号后看不到、换回来解开恢复。
 */
class AccountDataSealedTest {
    @Test fun reminderLedgerAndAgendaAreSealedPerAccount() {
        assertTrue(AccountData.SEALED.contains("files/triggers-v3.json*"))
        assertTrue(AccountData.SEALED.contains("files/agenda.json*"))
        assertTrue(AccountData.SEALED.contains("files/super-agenda-v1.json*"))
        assertTrue(AccountData.CLEARED.none {
            it.startsWith("files/triggers") || it.startsWith("files/agenda") || it.startsWith("files/super-agenda")
        })
    }
}
