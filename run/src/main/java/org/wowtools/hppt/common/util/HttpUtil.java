package org.wowtools.hppt.common.util;

import lombok.extern.slf4j.Slf4j;
import okhttp3.*;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.nio.charset.Charset;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * @author liuyu
 * @date 2023/12/22
 */
@Slf4j
public class HttpUtil {

    private static final okhttp3.MediaType bytesMediaType = okhttp3.MediaType.parse("application/octet-stream");
    private static final byte[] emptyBts = new byte[0];

    /**
     * 不带代理时使用的client，与历史行为完全一致
     */
    private static final OkHttpClient okHttpClient = buildClient(null, null, null);

    /**
     * 按代理配置缓存client，避免每次重连都重建连接池和SSLContext
     */
    private static final ConcurrentHashMap<String, OkHttpClient> proxyClients = new ConcurrentHashMap<>();

    /**
     * 按代理+客户端证书+服务端信任配置缓存client。三者互相独立，但okhttp的都只能在
     * client构建期指定，所以只能组合成键。
     */
    private static final ConcurrentHashMap<String, OkHttpClient> certClients = new ConcurrentHashMap<>();

    /**
     * 按代理缓存已算好的Basic认证头，避免每个请求重复做base64
     */
    private static final ConcurrentHashMap<String, String> proxyAuthHeaders = new ConcurrentHashMap<>();

    private static OkHttpClient buildClient(ProxyConfig proxy, ClientCertConfig clientCert,
                                            ServerTrustConfig serverTrust) {
        boolean pinTrust = null != serverTrust && serverTrust.enabled();
        //未配置serverTrust时保持既有行为：信任所有服务端证书且不校验主机名。
        //配置了serverTrust意味着用户明确想要校验服务端身份，此时再沿用宽松的主机名校验
        //是自相矛盾的（钉住了CA却不确认对方是不是那台机器），所以一并交回okhttp默认的校验。
        X509TrustManager trustManager = pinTrust ? x509TrustManagerFrom(serverTrust) : x509TrustManager();
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .sslSocketFactory(sslSocketFactory(clientCert, serverTrust, trustManager), trustManager)
                .retryOnConnectionFailure(true)
                .connectionPool(pool())
                .connectTimeout(60L, TimeUnit.SECONDS)
                .readTimeout(60L, TimeUnit.SECONDS)
                .writeTimeout(60L, TimeUnit.SECONDS);
        if (!pinTrust) {
            builder.hostnameVerifier((hostname, session) -> true);
        }
        if (null != proxy && proxy.enabled()) {
            builder.proxy(proxy.toProxy());
            String auth = authFor(proxy);
            if (null != auth) {
                //兜底：万一代理对预先带上的凭证仍然回407（例如要求别的认证方案），
                //再用此处返回的请求重试。正常情况下走不到这里，见withProxyAuth
                builder.proxyAuthenticator((route, response) ->
                        response.request().newBuilder().header("Proxy-Authorization", auth).build());
            }
        }
        return builder.build();
    }

    /**
     * 表示"此代理不配置认证"的哨兵。computeIfAbsent不会缓存null结果，
     * 无认证的代理必须靠哨兵才不会每个请求都重算一次。
     */
    private static final String NO_AUTH = "";

    private static String authFor(ProxyConfig proxy) {
        String v = proxyAuthHeaders.computeIfAbsent(proxy.cacheKey(), k -> {
            String auth = proxy.basicAuthHeaderValue();
            return null == auth ? NO_AUTH : auth;
        });
        return NO_AUTH.equals(v) ? null : v;
    }

    /**
     * 预先给请求加上Proxy-Authorization。
     * okhttp的proxyAuthenticator是纯挑战驱动的，只有收到407之后才会触发；
     * post是短轮询，每秒上百个请求，若依赖挑战机制则每个请求都要多付一次407往返。
     */
    private static Request withProxyAuth(ProxyConfig proxy, Request request) {
        if (null == proxy || !proxy.enabled()) {
            return request;
        }
        //Proxy-Authorization只对HTTP代理有意义。SOCKS5下这个头会顺着隧道原样到达目标服务器，
        //等于把代理凭证泄露给对端，必须跳过。
        if (!ProxyConfig.TYPE_HTTP.equals(proxy.normalizedType())) {
            return request;
        }
        String auth = authFor(proxy);
        if (null == auth) {
            return request;
        }
        return request.newBuilder().header("Proxy-Authorization", auth).build();
    }

    private static OkHttpClient clientFor(ProxyConfig proxy) {
        if (null == proxy || !proxy.enabled()) {
            return okHttpClient;
        }
        return proxyClients.computeIfAbsent(proxy.cacheKey(), k -> {
            log.info("http client 启用代理 {}", proxy);
            return buildClient(proxy, null, null);
        });
    }

    /**
     * 按代理+客户端证书+服务端信任配置取client。三者都缺省时复用那个历史行为的静态client。
     */
    private static OkHttpClient clientFor(ProxyConfig proxy, ClientCertConfig clientCert,
                                          ServerTrustConfig serverTrust) {
        boolean hasProxy = null != proxy && proxy.enabled();
        boolean hasCert = null != clientCert && clientCert.enabled();
        boolean hasTrust = null != serverTrust && serverTrust.enabled();
        if (!hasProxy && !hasCert && !hasTrust) {
            return okHttpClient;
        }
        if (!hasCert && !hasTrust) {
            return clientFor(proxy);
        }
        String key = (hasProxy ? proxy.cacheKey() : "-")
                + "#" + (hasCert ? clientCert.cacheKey() : "-")
                + "#" + (hasTrust ? serverTrust.cacheKey() : "-");
        return certClients.computeIfAbsent(key, k -> {
            if (hasCert) {
                log.info("http client 启用客户端证书 {}", clientCert);
            }
            if (hasTrust) {
                log.info("http client 启用服务端信任库 {}", serverTrust);
            }
            return buildClient(proxy, clientCert, serverTrust);
        });
    }


    public static Response doGet(String url) {
        Request.Builder builder = new Request.Builder();
        Request request = builder.url(url).build();
        return execute(request);
    }

    public static Response doPost(String url) {
        RequestBody body = RequestBody.create(bytesMediaType, emptyBts);
        Request request = new Request.Builder().url(url).post(body).build();
        return execute(request);
    }

    public static Response doPost(String url, byte[] bytes) {
        return doPost(null, url, bytes);
    }

    public static Response doPost(ProxyConfig proxy, String url, byte[] bytes) {
        return doPost(proxy, null, url, bytes);
    }

    public static Response doPost(ProxyConfig proxy, ClientCertConfig clientCert, String url, byte[] bytes) {
        return doPost(proxy, clientCert, null, url, bytes);
    }

    public static Response doPost(ProxyConfig proxy, ClientCertConfig clientCert, ServerTrustConfig serverTrust,
                                  String url, byte[] bytes) {
        RequestBody body = RequestBody.create(bytesMediaType, bytes == null ? emptyBts : bytes);
        Request request = new Request.Builder().url(url).post(body).build();
        return execute(proxy, clientCert, serverTrust, request);
    }


    public static Response execute(Request request) {
        return execute(null, request);
    }


    public static Response execute(ProxyConfig proxy, Request request) {
        return execute(proxy, null, request);
    }

    public static Response execute(ProxyConfig proxy, ClientCertConfig clientCert, Request request) {
        return execute(proxy, clientCert, null, request);
    }

    public static Response execute(ProxyConfig proxy, ClientCertConfig clientCert, ServerTrustConfig serverTrust,
                                   Request request) {
        OkHttpClient client = clientFor(proxy, clientCert, serverTrust);
        Request req = withProxyAuth(proxy, request);
        java.io.InterruptedIOException interruptedIOException = null;
        //做一个循环防止被假唤醒打断
        for (int i = 0; i < 5; i++) {
            try {
                return client.newCall(req).execute();
            } catch (java.io.InterruptedIOException e) {
                interruptedIOException = e;
                try {
                    Thread.sleep(10);
                } catch (Exception ex) {
                    log.debug("发送请求sleep被打断");
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        throw new RuntimeException(interruptedIOException);

    }


    private static X509TrustManager x509TrustManager() {
        return new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
    }

    /**
     * 构造SSLSocketFactory。
     * <p>
     * trust manager 由调用方传入：未配置 serverTrust 时是信任所有的既有实现，
     * 配置了则是按指定信任库构建的实现。clientCert 只负责客户端身份，不参与这里的决策。
     */
    private static SSLSocketFactory sslSocketFactory(ClientCertConfig clientCert, ServerTrustConfig serverTrust,
                                                     X509TrustManager trustManager) {
        try {
            KeyManager[] keyManagers = null;
            if (null != clientCert && clientCert.enabled()) {
                keyManagers = clientCert.keyManagers();
            }
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(keyManagers, new TrustManager[]{trustManager}, new SecureRandom());
            return sslContext.getSocketFactory();
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            throw new RuntimeException(e);
        } catch (Exception e) {
            throw new RuntimeException("客户端证书加载失败: " + e.getMessage(), e);
        }
    }

    /**
     * 从配置好的信任库里取出okhttp需要的X509TrustManager。
     * TrustManagerFactory默认给出的就是X509TrustManager的实现，这里只是做一次带说明的强转。
     */
    private static X509TrustManager x509TrustManagerFrom(ServerTrustConfig serverTrust) {
        try {
            for (TrustManager tm : serverTrust.trustManagers()) {
                if (tm instanceof X509TrustManager) {
                    return (X509TrustManager) tm;
                }
            }
            throw new IllegalStateException("serverTrust 没有给出可用的X509TrustManager");
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("服务端信任库加载失败: " + e.getMessage(), e);
        }
    }

    private static ConnectionPool pool() {
        return new ConnectionPool(5, 1L, TimeUnit.MINUTES);
    }

}
