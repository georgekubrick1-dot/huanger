# 发布包(release、perf)从 0.6.18 起开 R8:isMinifyEnabled + isShrinkResources(见 app/build.gradle.kts)。
# 不混淆名字(-dontobfuscate):只做删除无用代码和优化。理由:
#   - 本仓库大量用反射调系统隐藏接口、用类全名启动助手进程(HelperHandoff.HELPER_CLASS)、用 e::class.simpleName 写错误码进记录;
#   - 崩溃栈、用户反馈里的日志不用 mapping 就能看懂;
#   - 混淆只多省约 1~2MB,不值得为它承担反射与日志的风险。
# 体积数据与取舍见 docs/dev/build-and-release.md#包体。
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*,Exceptions

# ---------- 本 App 自己 ----------
# 内置助手进程:app_process 按类全名启动 ai.xianhuang.agent.shell.HelperMain.main,R8 看不到这条入口
-keep class ai.xianhuang.agent.shell.HelperMain { public static void main(java.lang.String[]); }
-keep class ai.xianhuang.agent.cap.phone.shell.HelperProcess { *; }
# 助手进程里的 shell 服务实现了 AIDL 接口,经 Binder 跨进程调用;AIDL 生成的 Stub/Proxy 照样保留
-keep class ai.xianhuang.agent.shell.** { *; }
-keep class ai.xianhuang.agent.cap.phone.shell.** { *; }
# 系统隐藏接口的回调(ITaskStackListener 等)按方法名反射/覆写:shell 包整体保留(上一条)

# 提示词、知识、技能是 :core 的 Java 资源(core/src/main/resources),经 ClassLoader.getResourceAsStream 读:
# R8 不删 Java 资源,这里不用规则。

# kotlinx.serialization:@Serializable 类的生成序列化器经 Companion.serializer() 找到
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-dontnote kotlinx.serialization.**

# 枚举的 values()/valueOf() 被按名字查(存储里的枚举名)
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# protobuf-javalite:生成的消息类按字段名反射建表(otel 轨迹 LocalSpan、JuggleIM)
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-dontwarn com.google.protobuf.**

# WebView 的 JS 接口
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ---------- React Native / Hermes(react-android 自带 consumer 规则,下面是补充)----------
# 本 App 的 TurboModule / ViewManager:codegen 生成的 Spec 与 C++ 侧按名字调用
-keep class ai.xianhuang.agent.rn.** { *; }
-keep class com.facebook.react.** { *; }
-keep class com.facebook.hermes.** { *; }
-keep class com.facebook.jni.** { *; }
-keep class com.facebook.yoga.** { *; }
-keep class com.facebook.soloader.** { *; }
-keep class com.facebook.fbreact.specs.** { *; }
-keep class com.facebook.react.viewmanagers.** { *; }
-dontwarn com.facebook.**
# RN 自动链接的原生库(svg、reanimated、worklets、gesture-handler、safe-area-context):C++/JSI 按名字找类和方法
-keep class com.horcrux.svg.** { *; }
-keep class com.swmansion.** { *; }
-keep class com.th3rdwave.safeareacontext.** { *; }
-dontwarn com.swmansion.**

# ---------- 高德 3D 地图 SDK(官方要求的保留规则)----------
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.loc.** { *; }
-keep class com.amap.api.maps.** { *; }
-keep class com.amap.api.mapcore.** { *; }
-keep class com.amap.api.trace.** { *; }
-keep class com.amap.api.services.** { *; }
-keep class com.amap.api.location.** { *; }
-keep class com.amap.api.fence.** { *; }
-keep class com.autonavi.aps.amapapi.model.** { *; }
-dontwarn com.amap.api.**
-dontwarn com.autonavi.**
-dontwarn com.loc.**

# ---------- 阿里云号码认证(aar 自带 consumer 规则,补联通/电信/移动子 SDK)----------
-keep class com.mobile.auth.** { *; }
-keep class com.nirvana.** { *; }
-keep class com.cmic.** { *; }
-keep class cn.com.chinatelecom.** { *; }
-keep class com.unicom.** { *; }
-keep class com.alicom.** { *; }
-dontwarn com.mobile.auth.**
-dontwarn com.cmic.**
-dontwarn cn.com.chinatelecom.**
-dontwarn com.unicom.**
-dontwarn com.nirvana.**

# ---------- 支付宝 App 支付 SDK(官方要求保留的类)----------
-keep class com.alipay.android.app.IAlixPay{*;}
-keep class com.alipay.android.app.IAlixPay$Stub{*;}
-keep class com.alipay.android.app.IRemoteServiceCallback{*;}
-keep class com.alipay.android.app.IRemoteServiceCallback$Stub{*;}
-keep class com.alipay.sdk.app.PayTask{ public *;}
-keep class com.alipay.sdk.app.AuthTask{ public *;}
-keep class com.alipay.sdk.app.H5PayCallback {
    <fields>;
    <methods>;
}
-keep class com.alipay.android.phone.mrpc.core.** { *; }
-keep class com.alipay.apmobilesecuritysdk.** { *; }
-keep class com.alipay.mobile.framework.service.annotation.** { *; }
-keep class com.alipay.mobilesecuritysdk.face.** { *; }
-keep class com.alipay.tscenter.biz.rpc.** { *; }
-keep class org.json.alipay.** { *; }
-keep class com.alipay.tscenter.** { *; }
-keep class com.ta.utdid2.** { *;}
-keep class com.ut.device.** { *;}
# 支付宝 SDK 内部大量反射与 H5 收银台 JS 桥:整个包保留,省下的体积不值得冒支付打不开的险
-keep class com.alipay.** { *; }
-dontwarn com.alipay.**
-dontwarn com.ta.utdid2.**
-dontwarn com.ut.device.**

# ---------- 微信 OpenSDK(登录、支付回调)----------
-keep class com.tencent.mm.opensdk.** { *; }
-keep class com.tencent.wxop.** { *; }
-keep class com.tencent.mm.sdk.** { *; }
-dontwarn com.tencent.**

# ---------- JuggleIM(私聊接收)----------
# aar 没带规则;内部用反射解析消息类型、protobuf、WebSocket 回调
-keep class com.juggle.** { *; }
-dontwarn com.juggle.**

# ---------- ML Kit 文字识别 ----------
# ML Kit 自带 consumer 规则;原生管线经 JNI 回调,补一条整体保留(类不大)
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_text_common.** { *; }
-dontwarn com.google.mlkit.**

# ---------- 其他依赖 ----------
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn org.tukaani.xz.**
# commons-compress 可选依赖(brotli、zstd、asm 等)在安卓上不存在
-dontwarn org.apache.commons.compress.**
-dontwarn org.brotli.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
