package ai.xianhuang.agent.rn;

import android.content.Context;
import com.facebook.imagepipeline.backends.okhttp3.OkHttpImagePipelineConfigFactory;
import com.facebook.imagepipeline.core.DownsampleMode;
import com.facebook.imagepipeline.core.ImagePipelineConfig;
import com.facebook.imagepipeline.listener.RequestListener;
import com.facebook.react.modules.fresco.ReactOkHttpNetworkFetcher;
import com.facebook.react.modules.fresco.SystraceRequestListener;
import com.facebook.react.modules.network.CookieJarContainer;
import com.facebook.react.modules.network.ForwardingCookieHandler;
import com.facebook.react.modules.network.OkHttpClientProvider;
import java.util.HashSet;
import java.util.Set;
import okhttp3.JavaNetCookieJar;
import okhttp3.OkHttpClient;

/**
 * RN 的 Fresco 配置:和 RN 0.85 自带的 {@code FrescoModule.getDefaultConfigBuilder} 逐项相同(同一个 OkHttp、Cookie 转发、
 * 网络取图器、请求监听、降采样、binary XML),只多换了缓存键工厂 {@link RnImageCacheKeys}。
 * 用 Java 写是因为 RN 的那两个类在 Kotlin 里是 internal;原方法要一个 ReactContext,建 ReactHost 之前拿不到。
 * 升级 RN 时对照 FrescoModule.getDefaultConfigBuilder 再看一遍。
 */
final class RnFrescoConfig {
    private RnFrescoConfig() {}

    static ImagePipelineConfig build(Context context) {
        Set<RequestListener> listeners = new HashSet<>();
        listeners.add(new SystraceRequestListener());
        OkHttpClient client = OkHttpClientProvider.createClient();
        ((CookieJarContainer) client.cookieJar()).setCookieJar(new JavaNetCookieJar(new ForwardingCookieHandler()));
        ImagePipelineConfig.Builder builder = OkHttpImagePipelineConfigFactory.newBuilder(context.getApplicationContext(), client)
                .setNetworkFetcher(new ReactOkHttpNetworkFetcher(client))
                .setDownsampleMode(DownsampleMode.AUTO)
                .setRequestListeners(listeners)
                .setCacheKeyFactory(RnImageCacheKeys.INSTANCE.getFactory());
        builder.experiment().setBinaryXmlEnabled(true);
        return builder.build();
    }
}
