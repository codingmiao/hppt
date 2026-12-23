package org.wowtools.hppt.common.util;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.Enumeration;
import java.util.List;

/**
 * 客户端证书配置，对应 curl 的 {@code --cert} / {@code --key}。
 * 用于双向TLS（mTLS）：sc 拨号到 ss 时出示自己的证书，由服务端校验。
 * <p>
 * post 与 websocket 共用本配置。只有主动拨号的一侧需要配置。
 * <p>
 * 注意：本配置只解决"我是谁"（客户端身份），不改变"服务端是否可信"。
 * 后者由 {@link ServerTrustConfig} 负责，两者互不影响。
 *
 * @author liuyu
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ClientCertConfig {

    /**
     * 证书文件路径，对应 curl --cert。可以是PEM（可含证书链）或PKCS#12。
     */
    public String cert;

    /**
     * 私钥文件路径，对应 curl --key。PEM格式，支持PKCS#8/PKCS#1/SEC1。
     * 配置了PKCS#12时留空。
     */
    public String key;

    /**
     * PKCS#12的仓库口令，仅在 cert 指向 .p12/.pfx 时使用
     */
    public String storePassword;

    /**
     * 是否启用客户端证书。两个路径都没配置时视为未启用。
     */
    public boolean enabled() {
        return notBlank(cert) || notBlank(key);
    }

    /**
     * 只有证书路径时无法工作：没有私钥就不可能完成客户端认证握手。
     */
    public void validate() {
        if (!enabled()) {
            return;
        }
        if (!notBlank(cert)) {
            throw new IllegalArgumentException("配置了 clientCert 就必须提供 clientCert.cert（只给 key 无法完成握手）");
        }
        Path certPath = certPath();
        requireReadable(certPath, "clientCert.cert");
        // key 在PKCS#12分支里可以留空，所以这里不校验keyPath，交给keyManagers()按需报错
        if (notBlank(key)) {
            requireReadable(keyPath(), "clientCert.key");
        }
    }

    public Path certPath() {
        return Paths.get(cert.trim());
    }

    /**
     * 私钥路径。PKCS#12分支下可能为null。
     */
    public Path keyPath() {
        return notBlank(key) ? Paths.get(key.trim()) : null;
    }

    /**
     * 缓存键。凭证在文件里，键只需要标识"是哪一对文件"。
     */
    public String cacheKey() {
        Path kp = keyPath();
        return certPath().toAbsolutePath() + "|" + (null == kp ? "-" : kp.toAbsolutePath());
    }

    /**
     * 构建客户端KeyManager，供SSLContext.init使用。
     * <p>
     * cert 指向PEM时用PemUtil逐个解析证书链与私钥；指向PKCS#12（.p12/.pfx）时整个文件
     * 由KeyStore加载，此时 key 可以留空。判断依据是文件内容而不是扩展名，
     * 因为扩展名靠不住。
     */
    public KeyManager[] keyManagers() throws Exception {
        byte[] certBytes = Files.readAllBytes(certPath());
        KeyStore ks;
        char[] pw;
        if (PemUtil.looksLikePem(certBytes)) {
            Path kp = keyPath();
            if (null == kp) {
                throw new IOException("clientCert.cert 是PEM格式，此时必须同时提供 clientCert.key");
            }
            List<X509Certificate> chain = PemUtil.readCertificateChain(certPath());
            PrivateKey privateKey = PemUtil.readPrivateKey(kp);
            ks = emptyKeyStore();
            ks.setKeyEntry(ALIAS, privateKey, STORE_PASSWORD, chain.toArray(new X509Certificate[0]));
            pw = STORE_PASSWORD;
        } else {
            ks = KeyStore.getInstance("PKCS12");
            pw = storePasswordChars();
            ks.load(new ByteArrayInputStream(certBytes), pw);
            if (!hasKeyEntry(ks)) {
                throw new IOException("PKCS#12 文件里没有找到私钥条目: " + certPath());
            }
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, pw);
        return kmf.getKeyManagers();
    }

    private static boolean hasKeyEntry(KeyStore ks) throws Exception {
        Enumeration<String> aliases = ks.aliases();
        while (aliases.hasMoreElements()) {
            String alias = aliases.nextElement();
            if (ks.isKeyEntry(alias)) {
                return true;
            }
        }
        return false;
    }

    private static final String ALIAS = "hppt-client";
    private static final char[] STORE_PASSWORD = new char[0];

    private char[] storePasswordChars() {
        if (storePassword == null || storePassword.isEmpty()) {
            return null;
        }
        return storePassword.toCharArray();
    }

    private static KeyStore emptyKeyStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        return ks;
    }

    private static void requireReadable(Path p, String field) {
        if (!Files.exists(p)) {
            throw new IllegalArgumentException(field + " 指向的文件不存在: " + p);
        }
        if (Files.isDirectory(p)) {
            throw new IllegalArgumentException(field + " 指向的是目录而不是文件: " + p);
        }
        if (!Files.isReadable(p)) {
            throw new IllegalArgumentException(field + " 指向的文件不可读: " + p);
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    @Override
    public String toString() {
        return "ClientCertConfig{cert='" + cert + "', key='" + key + "'}";
    }
}