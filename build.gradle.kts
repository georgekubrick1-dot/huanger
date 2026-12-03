plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    // React Native 业务页(rn/,见 docs/dev/rn.md):让自动链接的原生库在 :app 之后求值,codegen 先于 :app 的 CMake
    id("com.facebook.react.rootproject")
}

// 自动链接进来的 RN 原生库(reanimated、svg 等)从根工程的 ext 读 SDK、NDK、Kotlin 版本,与 :app 保持一致
extra["compileSdkVersion"] = 36
extra["minSdkVersion"] = 29
extra["targetSdkVersion"] = 35
extra["buildToolsVersion"] = "36.0.0"
extra["ndkVersion"] = providers.gradleProperty("xhNdkVersion").get()
extra["kotlinVersion"] = libs.versions.kotlin.get()
extra["REACT_NATIVE_NODE_MODULES_DIR"] = file("rn/node_modules/react-native").absolutePath
