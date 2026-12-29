import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    // 业务页的 React Native(rn/,见 docs/dev/rn.md):JS 打包成 Hermes 字节码进 assets、自动链接、codegen
    id("com.facebook.react")
}

// RN 子工程在仓库根下的 rn/,node_modules 由 pnpm 装好(settings.gradle.kts 里检查)
val rnRoot = rootProject.file("rn")
/** RN 原生库编哪些架构(gradle.properties 的 reactNativeArchitectures;取舍见 docs/dev/rn.md#体积)。 */
val rnAbis: List<String> = providers.gradleProperty("reactNativeArchitectures").get().split(",").map(String::trim).filter(String::isNotEmpty)
    .also { require("arm64-v8a" in it) { "reactNativeArchitectures 必须含 arm64-v8a(发布的 arm64 包)" } }
// reanimated、worklets 从 App 工程的 ext 找 react-native 的位置(找不到时去仓库根跑 node 解析,会失败)
extra["REACT_NATIVE_NODE_MODULES_DIR"] = rnRoot.resolve("node_modules/react-native").absolutePath
react {
    root.set(rnRoot)
    reactNativeDir.set(rnRoot.resolve("node_modules/react-native"))
    codegenDir.set(rnRoot.resolve("node_modules/@react-native/codegen"))
    cliFile.set(rnRoot.resolve("node_modules/react-native/cli.js"))
    entryFile.set(rnRoot.resolve("index.js"))
    // 默认每个构建类型都把 bundle 编成 Hermes 字节码打进 APK:调试包不连 Metro 也能直接跑(真机验收)。
    // 调试包照样能连 Metro(开着就优先用 Metro 的),只想连 Metro、省掉打包时间时加 -PrnMetroOnly
    debuggableVariants.set(if (providers.gradleProperty("rnMetroOnly").isPresent) listOf("debug") else emptyList())
    autolinkLibrariesWithApp()
}

// 关于页上的构建编号:当前提交的短哈希;没有 git(如从源码包编译)时写 dev
val gitHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"

// 包名:0.5.0 起正式包名是 xianhuang.mobile(ICP 备案),签名 signing/keystore-mobile.properties(0.5.2 起是备案登记的那把 xianhuang-release,MD5 730a56af…)。
// 旧包名 ai.xianhuang.agent 0.6.9 起不再发版;-PlegacyPackage 只留给本机复现旧包问题,发版脚本不再用。
// 两份签名都不进仓库;没有时 release 不签名。
val legacyPackage = providers.gradleProperty("legacyPackage").isPresent
// 本机号码一键登录(阿里云号码认证)的客户端密钥:signing/numberauth.properties 的 NUMBER_AUTH_SECRET,不进仓库;没有时不显示一键登录
val numberAuth = Properties().apply { rootProject.file("signing/numberauth.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
// 高德 Android 地图 SDK 的 Key:local.properties 的 AMAP_ANDROID_KEY(绑定 xianhuang.mobile + 发布 / 调试签名 SHA1),不进仓库;
// 没有时路线详情的地图显示「地图暂时加载不出来」
val amapKey: String = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    .getProperty("AMAP_ANDROID_KEY", "").trim()
// 应用商店精简包(-Pstore,首发小米应用商店):同包名、同签名,只留手机号登录和基本对话;
// 清单叠 src/store/AndroidManifest.xml 剔掉其余组件和权限,代码按 BuildConfig.STORE 关掉入口(见 docs/dev/store-build.md)
val storeBuild = providers.gradleProperty("store").isPresent
/** App 的 ICP 备案号(服务备案号)。开源版留空,关于页不显示这一行;自己上架时用 -PappIcp= 填自己的。 */
val APP_ICP_DEFAULT = ""
/**
 * 版本号的奇偶校验(见 docs/dev/store-build.md#版本号):应用商店版和官网版共用一条 versionCode 线,
 * versionCode 偶数 = 应用商店版、奇数 = 官网版(官网版总比同组商店版大 1,官网包能直接覆盖商店包)。
 * 商店包(-Pstore)versionCode 不是偶数、或 versionName 末位不是偶数,直接构建失败;
 * 官网包 versionCode 是偶数时只打 warning(本分支和门禁要用同一份版本号打官网包,不挡构建,发版脚本另查)。
 */
fun checkVersionParity(versionName: String, versionCode: Int) {
    val core = versionName.removeSuffix("-mi")
    val last = core.substringAfterLast('.').toIntOrNull()
        ?: throw GradleException("versionName $versionName 的末位不是数字,读不出商店版 / 官网版")
    if (storeBuild && (versionCode % 2 != 0 || last % 2 != 0)) throw GradleException(
        "-Pstore 是应用商店版:versionCode 必须是偶数、versionName 末位必须是偶数(含 0),现在是 $core / $versionCode。" +
            "奇数留给官网版,见 docs/dev/store-build.md#版本号")
    if (!storeBuild && versionCode % 2 == 0) logger.warn(
        "warning: 官网版(不带 -Pstore)versionCode 应是奇数,现在是 $versionCode(偶数留给应用商店版),见 docs/dev/store-build.md")
}
val xhSigning = Properties().apply {
    rootProject.file(if (legacyPackage) "signing/keystore.properties" else "signing/keystore-mobile.properties")
        .takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "ai.xianhuang.agent"
    compileSdk = 36
    // RN 的 C++ 入口(libappmodules.so:codegen 出的 TurboModule 与自动链接的原生库)用这版 NDK 编
    // (根工程的 RN 插件会先求值 :app,这里读不到根工程的 ext,版本放在 gradle.properties 的 xhNdkVersion)
    ndkVersion = providers.gradleProperty("xhNdkVersion").get()

    defaultConfig {
        applicationId = if (legacyPackage) "ai.xianhuang.agent" else "xianhuang.mobile"
        minSdk = 29
        targetSdk = 35
        // 版本号规则(见 docs/dev/store-build.md#版本号):versionCode 偶数 = 应用商店版(versionName 末位偶数、加 -mi),奇数 = 官网版。
        // 已用:0.7.0.4-mi = 110,官网 0.7.1 = 111,0.7.0.6-mi = 112,官网 0.7.1.1 = 112(撞号,发生在规则合进 main 之前),
        // 官网 0.7.1.2 = 113,官网 0.7.2.0 = 114(release 分支当时没带奇偶规则,占了偶数号)。
        // 之后官网用 115、117…,商店版用 116、118…;-Pstore 时 versionCode 或末位不是偶数就构建失败
        // 0.7.2.1 这一轮两个渠道一起打:官网 0.7.2.1 = 115,商店 0.7.0.8-mi = 116(商店版名在 0.7.0.x 上走)。
        // 0.7.2.2 只打官网版:117。商店版这一轮不打,下面仍是上一轮的 0.7.0.8-mi = 116;下次打商店版取 118。
        // 0.7.2.3 只打官网版:119(下一个奇数)。商店版仍是 0.7.0.8-mi = 116;下次打商店版取 118。
        // 0.7.2.5 只打官网版:123(122 留给商店版)。商店版仍是 0.7.0.8-mi = 116。
        // 0.7.2.6 只打官网版:125(124 留给商店版)。商店版仍是 0.7.0.8-mi = 116。
        // 0.7.2.6-honor 荣耀精简包占 126。0.7.2.7 只打官网版:127(下一个奇数)。商店版仍是 0.7.0.8-mi = 116。
        // 发版脚本用 sed 读「versionCode = 数字」「versionName = "…"」的第一处,官网值必须照这个写法放在前面
        // 0.7.2.9 = 131。0.7.2.10 只打官网版:133(132 留给商店版)。
        // 0.7.3.1 = 141（只打官网版）。
        // 0.7.3.2 = 143（只打官网版；142、144 留给商店分支上的 0.7.3.2-<渠道> 精简包和 0.7.3.4-mi 全功能包）。
        // 0.7.3.3 = 145（只打官网版；144 仍留给商店分支的 0.7.3.4-mi 全功能包）。
        // 0.7.3.4 = 147（只打官网版；146 留给商店分支的 0.7.3.4-<渠道> 全功能包）。
        // 0.7.3.5 = 149（只打官网版；148 是偶数，留给商店分支）。
        // 0.7.3.6 = 151（只打官网版；150 是偶数，留给商店分支）。
        // 0.7.3.7 = 153（只打官网版；152 是偶数，留给商店分支）。
        // 0.7.3.8 = 155（只打官网版；154 是偶数，留给商店分支）。
        // 0.7.3.14 = 167（只打官网版；166 是偶数，留给商店分支）。
        versionCode = 181
        versionName = "0.7.3.21"
        if (storeBuild) {
            versionCode = 116
            versionName = "0.7.0.8-mi"
        }
        // 实验测试包(如四步法 0.7.2.3-s4.<n>)用 -PtestVersionName 改版本名;商店包不认,发版脚本读的仍是上面的值
        providers.gradleProperty("testVersionName").orNull?.takeIf { !storeBuild }?.let { versionName = it }
        checkVersionParity(versionName!!, versionCode!!)
        testInstrumentationRunner = if (providers.gradleProperty("agendaFixtureInstrumentation").isPresent)
            "ai.xianhuang.agent.rn.AgendaFixtureRunner"
        else "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        // 关于页版本号后的 Beta 标记;出正式版时改成 false
        buildConfigField("boolean", "BETA", "false")
        // 后端根地址(所有接口用完整路径拼在后面,如 根地址/v1/huanger/llm):开源版默认是占位地址,连不上任何服务;
        // 自建后端后用 -PhuangerApi=https://你的后端 指定(后端不在本仓库里)
        val huangerApi = providers.gradleProperty("huangerApi").getOrElse("https://api.example.com")
        // 0737-H M4:测试包(-PdevInstall、-PdevLabel、-PtestVersionName、-PevalBuild)必须写明连哪个服。
        // 0.7.3.6 的测试包漏了 -PhuangerApi,默认连了正式服,公用机上的测试服账号全部登录失效。
        // 打完包用 tools/release/check-apk-api.py <apk> 读出包里实际的根地址,留进验收记录
        val testPackageFlags = listOf("devInstall", "devLabel", "testVersionName", "evalBuild").filter { providers.gradleProperty(it).isPresent }
        if (testPackageFlags.isNotEmpty() && !storeBuild && providers.gradleProperty("huangerApi").orNull.isNullOrBlank())
            throw GradleException("测试包(-P${testPackageFlags.joinToString("、-P")})要写明 -PhuangerApi:测试服 https://test-api.example.com/huanger/api;确实要连正式服就写 -PhuangerApi=https://api.example.com")
        buildConfigField("String", "HUANGER_API", "\"$huangerApi\"")
        // 包里留一份根地址的明文,tools/release/check-apk-api.py 从 resources.arsc 读出来核对(代码里两个服的地址都有,按字面找不准)
        resValue("string", "build_api_root", "api-root:$huangerApi")
        // 路书接口(分享、下发、执行回报、我的路书、撤回、广场)和其余晃儿接口同在业务后端,同走 HUANGER_API(0.6.4 起不再单独设基址)
        // 新包名与它的发布签名证书(SHA-256):旧包名的过渡版只接受这个包名 + 这张证书的安装包
        // 微信回调 Activity 必须叫「包名.wxapi.WXEntryActivity」
        manifestPlaceholders["wxEntry"] =
            if (legacyPackage) "ai.xianhuang.agent.wxapi.WXEntryActivity" else "xianhuang.mobile.wxapi.WXEntryActivity"
        manifestPlaceholders["wxPayEntry"] =
            if (legacyPackage) "ai.xianhuang.agent.wxapi.WXPayEntryActivity" else "xianhuang.mobile.wxapi.WXPayEntryActivity"
        buildConfigField("String", "AMAP_ANDROID_KEY", "\"$amapKey\"")
        buildConfigField("String", "NEW_PACKAGE", "\"xianhuang.mobile\"")
        buildConfigField("String", "NEW_PACKAGE_SIGNER", "\"a13cac264c51eb2dc0a163d795536461a2c2e8e5c5bf2c42ba29a5b73031a00d\"")
        // 旧包名:新包装好后据此提示卸载旧版(新包里用)
        buildConfigField("String", "LEGACY_PACKAGE", "\"ai.xianhuang.agent\"")
        buildConfigField("String", "NUMBER_AUTH_SECRET", "\"${numberAuth.getProperty("NUMBER_AUTH_SECRET", "")}\"")
        // 真机验收并排装的 Dev 包(-PdevInstall):决策模型等实验默认开到影子模式
        buildConfigField("boolean", "DEV_INSTALL", "false")
        // 应用商店精简包:只留手机号登录和基本对话,其余功能的入口与后台服务都不起
        buildConfigField("boolean", "STORE", storeBuild.toString())
        // 测试包评估开关(0.7.3.6):-PevalBuild 且带 -PtestVersionName、不是商店包时才为 true。只多开两样,都仍由后端按账号下发:
        // 路书软回放可到启用档(正式包最高影子)、主循环试用规则认 /decision/status 的 loopTiers 按账号降档(正式包忽略)。
        // 发版脚本(publish-release.sh)不带这两个参数,正式包恒为 false;见 app 的 DecisionAccess.evalBuild 相关单测
        val evalBuild = providers.gradleProperty("evalBuild").isPresent && !storeBuild
        if (evalBuild && providers.gradleProperty("testVersionName").orNull.isNullOrBlank())
            throw GradleException("-PevalBuild 要和 -PtestVersionName 一起用:评估用的测试包不能和正式版同名")
        buildConfigField("boolean", "EVAL_BUILD", evalBuild.toString())
        // App 的 ICP 备案号(服务备案号,形如「沪ICP备xxxxxxxx号-nA」),关于页底部显示;应用商店要求 App 内可见。可用 -PappIcp 覆盖
        buildConfigField("String", "APP_ICP", "\"${providers.gradleProperty("appIcp").getOrElse(APP_ICP_DEFAULT)}\"")
    }
    if (storeBuild) {
        // 叠一份清单:tools:node="remove" 去掉商店包不要的组件和权限(含依赖库带进来的)。
        // 每种构建类型都叠(商店包不带的 SDK 各类型都不打包,清单里引用它们的组件必须一起去掉);
        // debug 的这份会顶掉 src/debug 的固定数据页声明,商店包调试版本就没有那几个 fixture 页
        listOf("release", "debug", "perf").forEach { sourceSets.maybeCreate(it).manifest.srcFile("src/store/AndroidManifest.xml") }
    }

    // 只打包 App 自己支持的界面语言(res/xml/locales_config.xml 与 values-* 目录);
    // 依赖库(androidx、Material、RN、ML Kit…)自带的其他几十种语言的字符串不再进 resources.arsc
    androidResources {
        localeFilters += listOf("en", "ar", "zh", "zh-rCN", "zh-rTW", "zh-rHK", "b+zh+Hant", "ja", "ko", "es", "pt", "ru", "in")
    }

    // 沙箱程序只有 arm64 版本(jniLibs/arm64-v8a);32 位 arm 设备照常安装、显示「此设备不支持沙箱」。
    // APK 带哪些架构由 reactNativeArchitectures 定(0.6.8 起 arm64-v8a、armeabi-v7a,见 docs/dev/rn.md#体积)。
    // 沙箱程序要从 nativeLibraryDir 直接执行,安装时必须解到磁盘
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // APK 里的架构目录和 RN 编的架构保持一致:某个架构目录里有别的库(如 ML Kit)而缺 RN 的库时,
            // 那种手机会选中这个目录,一打开 RN 页就崩。reactNativeArchitectures 去掉某个架构时,整个目录一起去掉
            (setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64") - rnAbis.toSet()).forEach { excludes += "lib/$it/**" }
            // 商店包没有沙箱:不带沙箱程序
            if (storeBuild) excludes += listOf("lib/*/libhuangerrun.so", "lib/*/libproot.so", "lib/*/libproot_loader.so")
        }
    }
    // 商店包没有沙箱、手机操作自检:不带运行环境(assets/runtime,约 40MB)和沙箱、自检的资源
    if (storeBuild) androidResources {
        ignoreAssetsPatterns += listOf("<dir>runtime", "<dir>sandbox", "<dir>selfcheck")
    }

    // 发布用的包(perf、release)按架构再出一份:除了全架构包(universal),另出只带 arm64-v8a 原生库的小包。
    // 两个包代码、资源、版本号、签名都一样,只差 lib/ 下的其他架构;各自是完整 APK,不是一起安装的拆分包。
    // 产物:app-universal-<类型>.apk、app-arm64-v8a-<类型>.apk(发布只用这两个)。拆分对所有构建类型生效,
    // 所以只在这次构建要出 perf/release 包时打开,单独构建调试包时产物仍是 app-debug.apk。
    // 拆分列表也决定 CMake 给哪些架构编 RN 的 C++ 入口(libappmodules.so):只列 arm64-v8a 时 universal 包的其他架构会缺它,
    // 那些手机一打开 RN 页就崩。所以按 RN 的架构全列上,顺带多出的 app-armeabi-v7a-<类型>.apk 不发布。
    splits {
        abi {
            isEnable = gradle.startParameter.taskNames.any { Regex("(?i)(perf|release)").containsMatchIn(it) }
            reset()
            include(*rnAbis.toTypedArray())
            isUniversalApk = true
        }
    }
    // 自带的运行环境(assets/runtime/rootfs.tar.xz,tools/sandbox/build-runtime.py 生成)已是 xz,不再压一遍
    androidResources { noCompress += "xz" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 评测兜底答话(EvalAnswers)和它的单测:评测包要用,门禁的 JVM 单测(:app:testDebugUnitTest)也要跑到,两边共用一份源码
    listOf("test", "androidTest").forEach { sourceSets.getByName(it).java.srcDir("src/evalShared/java") }
    // Fixture target APK only: disable boot/update delivery before instrumentation replaces Application.
    // Not an androidTest manifest entry; ordinary debug/release never include this overlay.
    if (providers.gradleProperty("agendaFixtureInstrumentation").isPresent) {
        sourceSets.getByName("debug").manifest.srcFile("src/agendaFixture/AndroidManifest.xml")
    }

    signingConfigs {
        if (xhSigning.isNotEmpty()) create("xianhuang") {
            storeFile = rootProject.file(xhSigning.getProperty("storeFile"))
            storePassword = xhSigning.getProperty("storePassword")
            keyAlias = xhSigning.getProperty("keyAlias")
            keyPassword = xhSigning.getProperty("keyPassword")
        }
    }

    buildTypes {
        getByName("release") {
            if (xhSigning.isNotEmpty()) signingConfig = signingConfigs.getByName("xianhuang")
            // 0.6.18 起开 R8:删无用代码 + 删无用资源,不混淆名字(-dontobfuscate,理由与各 SDK 保留规则见 proguard-rules.pro)。
            // -PnoMinify 临时关掉,用来对照排查 R8 引起的问题
            val minify = !providers.gradleProperty("noMinify").isPresent
            isMinifyEnabled = minify
            isShrinkResources = minify
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 商店包不带的 SDK:引用它们的代码走不到,缺类不报错
            if (storeBuild) proguardFiles("proguard-store.pro")
        }
        // 看流畅度用的包:和发布版一样不可调试(调试包不做预先编译,界面慢好几倍,手感不作数),
        // 用本机调试签名,能直接覆盖调试包、保留数据;可被性能工具采样。./gradlew :app:assemblePerf
        create("perf") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isProfileable = true
            matchingFallbacks += "release"
        }
        // 真机验收时并排安装,保留发行版和用户数据;默认构建标识不变。
        // perf 包(和发布版一样走 R8)也认 -PdevInstall:验收 R8 后的发布包行为时装成 .dev,不覆盖正式包
        if (providers.gradleProperty("devInstall").isPresent) listOf(getByName("debug"), getByName("perf")).forEach { it.apply {
            applicationIdSuffix = ".dev"
            // -PdevLabel=009~013:桌面名写成「闲晃009~013」,一眼看出这个包含哪些 bug 的修改;不给就是「闲晃 Dev」
            val devLabel = providers.gradleProperty("devLabel").orNull?.trim().orEmpty()
            resValue("string", "app_name", if (devLabel.isEmpty()) "闲晃 Dev" else "闲晃$devLabel")
            buildConfigField("boolean", "DEV_INSTALL", "true")
        } }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(17)
}

// 不带全部四种架构时(默认就是:只带 arm64-v8a、armeabi-v7a):RN 插件给自己的 so 加的 pickFirst(`**/libreactnative.so` 等)
// 会压过上面按架构的 excludes,去掉的架构目录里还会剩下 RN 的预编译库。换成只在要的架构上 pickFirst
// (这个回调在 RN 插件的之后跑;本工程自己没有别的 pickFirst)。
if (rnAbis.toSet() != setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) androidComponents {
    onVariants { variant ->
        val rnLibs = listOf("libfbjni.so", "libreactnative.so", "libjsi.so", "libc++_shared.so", "libhermesvm.so", "libhermestooling.so")
        variant.packaging.jniLibs.pickFirsts.empty()
        variant.packaging.jniLibs.pickFirsts.addAll(rnAbis.flatMap { abi -> rnLibs.map { "lib/$abi/$it" } })
    }
}

// 商店包用不到的第三方 SDK(微信、支付宝、一键登录、ML Kit、JuggleIM、高德):只参与编译、不打进包;
// 用到它们的代码在商店包里走不到(BuildConfig.STORE),见 docs/dev/store-build.md
val storeExcluded = if (storeBuild) "compileOnly" else "implementation"

dependencies {
    implementation(project(":core"))
    // 微信登录(开放平台移动应用);AppID 由网关 /auth/options 下发,没开通时不显示按钮
    storeExcluded("com.tencent.mm.opensdk:wechat-sdk-android:6.8.40")
    // 会员购买的支付宝 App 支付(官方 Maven);没装支付宝时 SDK 自己走 H5 收银台
    storeExcluded("com.alipay.sdk:alipaysdk-android:15.8.42")
    // 本机号码一键登录:阿里云号码认证 SDK 2.14.25(官方只发 aar);网关 /auth/options 的 oneKey 打开、本机环境支持才显示
    implementation(libs.protobuf.lite)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.biometric)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.xz)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    // 两种识别模型都随 APK 安装；首次使用不依赖 Play 服务下载。
    storeExcluded(libs.mlkit.text.recognition)
    storeExcluded(libs.mlkit.text.recognition.chinese)
    // JuggleIM:只用来收私聊(发消息走后端,ADR 0022)。它声明的 appcompat、material SDK 本身不引用;
    // 七牛只在 SDK 自己上传媒体时用,我们不经 SDK 发消息,也去掉。protobuf-javalite 统一用 App 的 4.x(核对过 SDK 用到的方法都在)
    // React Native 0.85(新架构)与 Hermes:版本由 RN 的 Gradle 插件按 rn/node_modules/react-native 定
    implementation("com.facebook.react:react-android")
    implementation("com.facebook.react:hermes-android")
    // 高德 3D 地图 SDK(路线详情的交互地图,RN 组件 XhAmapView);Key 见上面 amapKey
    storeExcluded("com.amap.api:3dmap:10.0.600")
    storeExcluded(libs.juggleim) {
        exclude(group = "androidx.appcompat")
        exclude(group = "com.google.android.material")
        exclude(group = "com.qiniu")
    }

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // 沙箱路径契约(core 的 testFixtures):AndroidSandbox 在 JVM 与真机上都跑同一套
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(testFixtures(project(":core")))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    // Compose 传递引入的旧版 Espresso 不兼容新系统的输入接口。
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.junit)
}

// LicensesTest 读仓库的 licenses/THIRD_PARTY_NOTICES.md:让它参与测试的增量判断
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("licenses/THIRD_PARTY_NOTICES.md")).withPropertyName("thirdPartyNotices")
    inputs.file(rootProject.file("NOTICE")).withPropertyName("sourceNotice")
    inputs.file(file("src/main/assets/licenses/NOTICE.txt")).withPropertyName("packagedNotice")
}

// 沙箱运行环境(Alpine 根文件系统,约 40MB,含 GPL 组件)不随仓库提交:构建前下载并核对 SHA-256。
// 地址取 gradle.properties 的 huangerRuntimeUrl(或 -PhuangerRuntimeUrl=…);期望的摘要取 BundledRuntime.kt。
val fetchRuntime by tasks.registering {
    val asset = file("src/main/assets/runtime/rootfs.tar.xz")
    val meta = file("src/main/java/ai/xianhuang/agent/cap/sandbox/BundledRuntime.kt")
    val url = providers.gradleProperty("huangerRuntimeUrl").orNull?.trim().orEmpty()
    inputs.file(meta)
    inputs.property("url", url)
    outputs.file(asset)
    doLast {
        val want = Regex("SHA256 = \"([0-9a-f]{64})\"").find(meta.readText())?.groupValues?.get(1)
            ?: throw GradleException("BundledRuntime.kt 里没有 SHA256")
        fun sha(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (asset.isFile && sha(asset) == want) return@doLast
        if (url.isEmpty()) throw GradleException(
            "缺少沙箱运行环境 ${asset.relativeTo(rootDir)}:在 gradle.properties 里填 huangerRuntimeUrl(或加 -PhuangerRuntimeUrl=<地址>)," +
                "或把 SHA-256 为 $want 的 rootfs.tar.xz 放到这个位置。见 tools/sandbox/README.md")
        val tmp = File(temporaryDir, "rootfs.tar.xz")
        URI(url).toURL().openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
        val got = sha(tmp)
        if (got != want) throw GradleException("下载的运行环境摘要不对:要 $want,得到 $got($url)")
        asset.parentFile.mkdirs()
        tmp.copyTo(asset, overwrite = true)
    }
}
// 商店精简包不带沙箱,不用下载
if (!storeBuild) tasks.named("preBuild") { dependsOn(fetchRuntime) }
