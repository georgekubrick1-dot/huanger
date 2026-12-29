package ai.xianhuang.agent.rn

import android.app.Application
import android.content.Context
import androidx.test.runner.AndroidJUnitRunner

/** Opt-in androidTest runner: replaces the target Application before construction/onCreate.
 * Never delegate the manifest's HuangerApp class name. Ordinary instrumentation retains its runner.
 */
class AgendaFixtureRunner : AndroidJUnitRunner() {
    var targetApplication: Application? = null
        private set
    var plainApplicationCreated = false
        private set

    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application {
        check(targetApplication == null) { "Unexpected second target Application" }
        return super.newApplication(cl, Application::class.java.name, context).also {
            check(it.javaClass == Application::class.java)
            targetApplication = it
        }
    }

    override fun callApplicationOnCreate(app: Application) {
        check(app === targetApplication && app.javaClass == Application::class.java) {
            "Refusing to initialize a non-fixture target Application"
        }
        super.callApplicationOnCreate(app)
        plainApplicationCreated = true
    }
}
