// 业务页的 React Native 子工程在 rn/(见 docs/dev/rn.md)。RN 的 Gradle 插件、自动链接、JS 打包都从 rn/node_modules 读,
// 所以任何 Gradle 构建之前先在 rn/ 下装好依赖:cd rn && pnpm install --frozen-lockfile
val rnModules = file("rn/node_modules")
if (!file("rn/node_modules/@react-native/gradle-plugin").isDirectory) {
    throw GradleException("缺少 rn/node_modules:先执行 (cd rn && pnpm install --frozen-lockfile),见 docs/dev/rn.md")
}

pluginManagement {
    // RN 的 Gradle 插件随 npm 包发布,从 rn/node_modules 当作包含构建引入
    includeBuild("rn/node_modules/@react-native/gradle-plugin")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("com.facebook.react.settings")
}
dependencyResolutionManagement {
    // RN 插件和各原生库会在工程里加自己的仓库;统一以这里为准(不报错、忽略工程里的)
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        // JuggleIM 安卓 SDK(私聊接收):只从它的官方仓库取 com.juggle.im
        exclusiveContent {
            forRepository { maven("https://repo.juggle.im/repository/maven-releases/") }
            filter { includeGroup("com.juggle.im") }
        }
    }
}
// 自动链接:用 rn/ 里的 RN CLI 列出原生依赖(reanimated、svg 等),作为 Gradle 子工程引入。
// 只在 rn/ 的 package.json、锁文件、react-native.config.js 变了时重跑。
extensions.configure<com.facebook.react.ReactSettingsExtension> {
    autolinkLibrariesFromCommand(
        command = listOf("node", "node_modules/@react-native-community/cli/build/bin.js", "config"),
        workingDirectory = file("rn"),
        lockFiles = files("rn/pnpm-lock.yaml", "rn/package.json", "rn/react-native.config.js"),
    )
}
rootProject.name = "Huanger"
include(":core", ":app")
