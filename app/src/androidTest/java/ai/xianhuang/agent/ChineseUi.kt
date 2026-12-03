package ai.xianhuang.agent

import android.app.LocaleManager
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import ai.xianhuang.agent.i18n.AppLanguage
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * 真机测试里把 Huanger 的界面固定成简体中文(断言写的是简体中文):安卓 13 起经系统的「应用语言」临时换成简体中文,测完换回;
 * 要放在最外层(`@get:Rule(order = Int.MIN_VALUE)`),在界面起来之前换好。
 * 安卓 12 及以前没有单个 App 的语言,测试界面跟着系统:请在简体中文系统上跑。
 *
 * 跳不跳过按系统记下的应用语言和系统语言判断,不按进程里 `context.resources` 判断:同一个类连着跑几个用例时,
 * 上一个用例把应用语言换回去后,进程的资源要过一会儿才跟着变回系统语言;按它判断会以为「已经是中文」而跳过,
 * 可产品取文字走的 [AppLanguage.resources] 看的是系统记下的应用语言(已经换回英文),胶囊、通知就成了英文。
 */
class ChineseUi : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return base.evaluate()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val lm = context.getSystemService(LocaleManager::class.java)
            val zh = AppLanguage.SimplifiedChinese.tag
            val isZh = { tags: LocaleList -> !tags.isEmpty && AppLanguage.fromTag(tags[0].toLanguageTag()) == AppLanguage.SimplifiedChinese }
            // 系统本来就是简体中文、也没单独给 App 选别的语言:不用换
            if (lm.applicationLocales.isEmpty && isZh(Resources.getSystem().configuration.locales)) return base.evaluate()
            val before = lm.applicationLocales
            // 每个用例都明确设一次(不按「看起来已经是中文」跳过):上一个用例换回去的那次可能还没落定
            lm.applicationLocales = LocaleList.forLanguageTags(zh)
            // 系统记下的、进程的资源、产品取文字用的那份都是简体中文才开始
            waitFor {
                isZh(lm.applicationLocales) &&
                    context.resources.getString(R.string.ui_locale) == zh &&
                    AppLanguage.resources(context).getString(R.string.ui_locale) == zh
            }
            android.util.Log.i("ChineseUi", "start ${description.methodName}: before=$before now=${lm.applicationLocales} res=${context.resources.getString(R.string.ui_locale)}")
            try {
                base.evaluate()
            } finally {
                lm.applicationLocales = before
                // 换回去也等进程资源跟着变回去,下一个用例的规则读到的才是真的现状
                waitFor { lm.applicationLocales == before && (isZh(before) || context.resources.getString(R.string.ui_locale) != zh) }
                android.util.Log.i("ChineseUi", "end ${description.methodName}: restored=${lm.applicationLocales}")
            }
        }
    }

    private fun waitFor(ok: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 5_000
        while (!ok() && SystemClock.uptimeMillis() < until) SystemClock.sleep(50)
    }
}
