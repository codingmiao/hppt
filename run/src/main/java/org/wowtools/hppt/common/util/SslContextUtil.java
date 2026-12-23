package org.wowtools.hppt.common.util;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import java.security.SecureRandom;

/**
 * 组装SSLContext的公共入口。
 * <p>
 * clientCert 与 serverTrust 是两个正交的配置（"我是谁" / "我信谁"），但都要在
 * {@code SSLContext.init} 这一步汇合，所以把组装逻辑收在这里，避免 post 与
 * websocket 两条路径各自演化成不同的信任语义。
 *
 * @author liuyu
 */
public final class SslContextUtil {

    private SslContextUtil() {
    }

    /**
     * @param clientCert  客户端证书，null或未启用表示不出示证书
     * @param serverTrust 服务端信任配置，null表示用JDK默认信任库(cacerts)
     */
    public static SSLContext build(ClientCertConfig clientCert, ServerTrustConfig serverTrust) throws Exception {
        KeyManager[] keyManagers = null;
        if (null != clientCert && clientCert.enabled()) {
            keyManagers = clientCert.keyManagers();
        }
        TrustManager[] trustManagers = (null != serverTrust && serverTrust.enabled())
                ? serverTrust.trustManagers()
                : ServerTrustConfig.defaultTrustManagers();
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(keyManagers, trustManagers, new SecureRandom());
        return sslContext;
    }

    public static SSLSocketFactory sslSocketFactory(ClientCertConfig clientCert, ServerTrustConfig serverTrust)
            throws Exception {
        return build(clientCert, serverTrust).getSocketFactory();
    }
}