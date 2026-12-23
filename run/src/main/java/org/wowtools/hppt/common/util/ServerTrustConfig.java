package org.wowtools.hppt.common.util;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.extern.slf4j.Slf4j;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.X509Certificate;
import java.util.List;

/**
 * 服务端证书信任配置，与 {@link ClientCertConfig} 相对：后者解决"我是谁"，本配置解决"我信谁"。
 * <p>
 * 用于服务端证书由私有CA签发（不在JDK默认cacerts里）的场景。
 * <p>
 * 不配置时行为与历史完全一致：post 沿用信任所有，websocket 沿用 JDK 默认信任库。
 * 配置后仅替换信任锚，不引入"跳过全部校验"这种开关。
 * <p>
 * 本配置只解决信任链问题，默认<b>不放宽有效期校验</b>。服务端证书过期仍然会握手失败，
 * 那属于运维需要更换证书的问题。确有需要时用 {@link #expiredCertPin} 按指纹放行单张证书，
 * 而不是给一个总开关。
 *
 * @author liuyu
 */
@Slf4j
@JsonIgnoreProperties(ignoreUnknown = true)
public class ServerTrustConfig {

    /**
     * 信任库文件路径。PEM（单个CA证书或CA束）或JKS/PKCS#12。
     */
    public String store;

    /**
     * JKS/PKCS#12 的仓库口令。PEM不需要。
     */
    public String storePassword;

    /**
     * 可选，{@code JKS} 或 {@code PKCS12}。不填则按内容自动判别。
     */
    public String storeType;

    /**
     * 可选。服务端<b>叶子证书</b>的 SHA-256 指纹，格式与
     * {@code openssl x509 -fingerprint -sha256} 一致，冒号可省。
     * <p>
     * 作用范围刻意收得很窄：只有当握手<b>确实是因为过期而失败</b>、且失败链里叶子证书的指纹
     * 与本值一致时，才放行这一次握手。其余任何校验失败（信任锚对不上、签名不对、主机名不符、
     * 证书尚未生效）都照常拒绝。
     * <p>
     * 这不是"信任所有"。指纹一致意味着我们带外确认过就是这一张证书，此时有效期校验已经不
     * 提供任何额外信息——它只是提醒你应该去换证书。换完把本项删掉即可。
     */
    public String expiredCertPin;

    public boolean enabled() {
        return notBlank(store);
    }

    /**
     * 启动期校验，避免等到第一次拨号才失败。
     */
    public void validate() {
        if (!enabled()) {
            return;
        }
        Path p = storePath();
        if (!Files.exists(p)) {
            throw new IllegalArgumentException("serverTrust.store 指向的文件不存在: " + p);
        }
        if (Files.isDirectory(p)) {
            throw new IllegalArgumentException("serverTrust.store 指向的是目录而不是文件: " + p);
        }
        if (!Files.isReadable(p)) {
            throw new IllegalArgumentException("serverTrust.store 指向的文件不可读: " + p);
        }
        if (notBlank(expiredCertPin)) {
            String normalized = normalizePin(expiredCertPin);
            if (64 != normalized.length()) {
                //与其在握手时静默不匹配，不如启动时就告诉用户配错了
                throw new IllegalArgumentException(
                        "serverTrust.expiredCertPin 必须是64位十六进制的SHA-256指纹，当前解析出 "
                                + normalized.length() + " 位: " + expiredCertPin);
            }
        }
    }

    public Path storePath() {
        return Paths.get(store.trim());
    }

    /**
     * 缓存键。刻意不含口令——它可能进日志。
     */
    public String cacheKey() {
        return storePath().toAbsolutePath() + "|" + (notBlank(storeType) ? storeType.trim() : "-")
                + "|" + (notBlank(expiredCertPin) ? normalizePin(expiredCertPin) : "-");
    }

    /**
     * 指纹是否已配置。配置了才需要包装TrustManager。
     */
    public boolean pinEnabled() {
        return enabled() && notBlank(expiredCertPin);
    }

    /**
     * 按配置构建TrustManager。
     * <p>
     * PEM与JKS/PKCS#12的判别依据是文件内容而不是扩展名，理由同 {@link ClientCertConfig}。
     * PEM分支复用 {@link PemUtil} 解析，因此支持一个文件里放多张CA证书。
     */
    public TrustManager[] trustManagers() throws Exception {
        byte[] bytes = Files.readAllBytes(storePath());
        KeyStore ks;
        char[] pw;
        if (PemUtil.looksLikePem(bytes)) {
            ks = emptyKeyStore();
            List<X509Certificate> cas = PemUtil.readCertificateChain(storePath());
            if (cas.isEmpty()) {
                throw new IOException("serverTrust.store 里没有解析出任何证书: " + storePath());
            }
            for (int i = 0; i < cas.size(); i++) {
                ks.setCertificateEntry("ca-" + i, cas.get(i));
            }
            pw = null;
        } else {
            ks = loadBinaryKeyStore(bytes);
            pw = passwordChars();
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        TrustManager[] tms = tmf.getTrustManagers();
        if (pinEnabled()) {
            tms = wrapWithExpiryTolerance(tms);
        }
        return tms;
    }

    /**
     * 把指纹放行逻辑包在标准TrustManager外面。
     * <p>
     * 包一层而不是自己实现，是为了让信任锚、签名、链构建这些校验原封不动地交给JDK——
     * 我们只接管"过期"这一种失败。
     */
    private TrustManager[] wrapWithExpiryTolerance(TrustManager[] tms) {
        TrustManager[] result = new TrustManager[tms.length];
        for (int i = 0; i < tms.length; i++) {
            result[i] = (tms[i] instanceof X509TrustManager)
                    ? new ExpiryToleratingTrustManager((X509TrustManager) tms[i], normalizePin(expiredCertPin))
                    : tms[i];
        }
        return result;
    }

    /**
     * 未配置时使用JDK默认信任库(cacerts)，与 websocket 传输的历史行为一致。
     */
    public static TrustManager[] defaultTrustManagers() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        //init(null)表示使用JDK默认信任库
        tmf.init((KeyStore) null);
        return tmf.getTrustManagers();
    }

    /**
     * 按 storeType 加载；未指定时先试PKCS#12再试JKS。
     * JDK的KeyStore对类型是挑的——拿JKS的reader去读PKCS#12会直接抛异常而不是返回空库。
     */
    private KeyStore loadBinaryKeyStore(byte[] bytes) throws Exception {
        if (notBlank(storeType)) {
            return load(bytes, storeType.trim(), passwordChars());
        }
        Exception last = null;
        for (String type : new String[]{"PKCS12", "JKS"}) {
            try {
                return load(bytes, type, passwordChars());
            } catch (Exception e) {
                last = e;
            }
        }
        throw new IOException("serverTrust.store 既不是PKCS#12也不是JKS，可以用 serverTrust.storeType 显式指定: "
                + storePath(), last);
    }

    private static KeyStore load(byte[] bytes, String type, char[] pw) throws Exception {
        KeyStore ks = KeyStore.getInstance(type);
        ks.load(new java.io.ByteArrayInputStream(bytes), pw);
        return ks;
    }

    private static KeyStore emptyKeyStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        return ks;
    }

    private char[] passwordChars() {
        if (!notBlank(storePassword)) {
            return null;
        }
        return storePassword.toCharArray();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    @Override
    public String toString() {
        //刻意不打印 storePassword；指纹是公开信息，打印出来便于核对
        return "ServerTrustConfig{store='" + store + "', type='" + storeType
                + "', expiredCertPin='" + expiredCertPin + "'}";
    }

    /**
     * 去掉冒号与空格并转小写，让用户可以原样粘贴 openssl 的输出。
     */
    static String normalizePin(String s) {
        return null == s ? "" : s.replace(":", "").replace(" ", "").trim().toLowerCase();
    }

    static String sha256Hex(X509Certificate cert) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /**
     * 仅因过期而失败时，比对叶子证书指纹决定是否放行。
     * <p>
     * 注意失败原因的判定：只有 {@link CertificateExpiredException} 才触发比对。
     * 证书尚未生效、信任锚缺失、签名不通过等一律照常抛出——否则这个开关就变相成了
     * "信任所有"，那正是它被设计出来要避免的东西。
     */
    private static final class ExpiryToleratingTrustManager implements X509TrustManager {

        private final X509TrustManager delegate;
        private final String expectedPin;

        ExpiryToleratingTrustManager(X509TrustManager delegate, String expectedPin) {
            this.delegate = delegate;
            this.expectedPin = expectedPin;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            delegate.checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return delegate.getAcceptedIssuers();
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                delegate.checkServerTrusted(chain, authType);
                return;
            } catch (CertificateException e) {
                if (!isExpiryFailure(e) || !matchesLeafPin(chain)) {
                    throw e;
                }
                log.warn("服务端证书已过期，但叶子证书指纹与 serverTrust.expiredCertPin 一致，本次放行。"
                        + "请尽快更换证书并删除该配置项。subject={}", chain[0].getSubjectX500Principal());
            }
        }

        private boolean matchesLeafPin(X509Certificate[] chain) {
            if (null == chain || chain.length == 0) {
                return false;
            }
            try {
                return expectedPin.equals(sha256Hex(chain[0]));
            } catch (Exception e) {
                log.warn("比对服务端证书指纹失败，按不放行处理", e);
                return false;
            }
        }

        private static boolean isExpiryFailure(Throwable t) {
            for (Throwable c = t; null != c; c = c.getCause()) {
                if (c instanceof CertificateExpiredException) {
                    return true;
                }
                if (c == c.getCause()) {
                    break;
                }
            }
            return false;
        }
    }
}