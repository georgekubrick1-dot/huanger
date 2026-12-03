package ai.xianhuang.agent.realtime

/** 判断进程是不是插桩/评测进程:测试 APK 的 runner 类和目标 App 在同一个 ClassLoader 里,正式包里没有这些类。 */
object InstrumentationProbe {
    val RUNNER_CLASSES = listOf(
        "androidx.test.platform.app.InstrumentationRegistry",
        "androidx.test.runner.AndroidJUnitRunner",
    )

    fun isInstrumented(loader: ClassLoader?, classes: List<String> = RUNNER_CLASSES): Boolean =
        classes.any { name -> runCatching { Class.forName(name, false, loader) }.isSuccess }
}
