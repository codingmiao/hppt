package org.wowtools.hppt.common.util;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * 网络代理配置。只有主动拨号的那一侧才需要配置（post 在 sc 侧，rpost 在 ss 侧），
 * 监听/接受连接的一侧配了没有任何作用。
 * <p>
 * 这不是两端必须一致的配置项，与 type、enableEncrypt 不同。
 *
 * @author liuyu
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ProxyConfig {

    public static final String TYPE_HTTP = "HTTP";
    public static final String TYPE_SOCKS5 = "SOCKS5";

    /**
     * 代理地址，留空表示不启用代理（直连）
     */
    public String host;

    /**
     * 代理端口，必须大于0
     */
    public int port;

    /**
     * 代理类型：HTTP 或 SOCKS5，不区分大小写。留空按 HTTP 处理。
     * SOCKS 也视为 SOCKS5 的别名。
     */
    public String type;

    /**
     * 代理认证用户名，可选。留空或为null表示不走认证。
     */
    public String username;

    /**
     * 代理认证密码，可选
     */
    public String password;

    /**
     * 是否启用代理。host为空或port非正数时视为未启用，走直连。
     */
    public boolean enabled() {
        return host != null && !host.trim().isEmpty() && port > 0;
    }

    /**
     * 归一化后的代理类型，未配置时默认HTTP
     */
    public String normalizedType() {
        if (type == null || type.trim().isEmpty()) {
            return TYPE_HTTP;
        }
        String t = type.trim().toUpperCase(Locale.ROOT);
        if ("SOCKS".equals(t)) {
            return TYPE_SOCKS5;
        }
        return t;
    }

    /**
     * 对应的{@link Proxy.Type}。注意：HTTP类型的代理只有okhttp这类自己实现CONNECT的库能用，
     * JDK裸Socket仅支持SOCKS。
     */
    public Proxy.Type proxyType() {
        return TYPE_SOCKS5.equals(normalizedType()) ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
    }

    /**
     * 构造JDK的Proxy对象。host此时才会做DNS解析。
     */
    public Proxy toProxy() {
        return new Proxy(proxyType(), new InetSocketAddress(host.trim(), port));
    }

    /**
     * Proxy-Authorization 头的取值，未配置认证时返回null。
     */
    public String basicAuthHeaderValue() {
        if (username == null || username.isEmpty()) {
            return null;
        }
        String raw = username + ":" + (password == null ? "" : password);
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 是否配置了认证凭据
     */
    public boolean hasAuth() {
        return username != null && !username.isEmpty();
    }

    /**
     * 配置合法性校验，不合法时抛出带明确原因的异常。
     * 只校验静态字段，不做DNS解析，因此可以在启动早期调用。
     */
    public void validate() {
        if (!enabled()) {
            return;
        }
        String t = normalizedType();
        if (!TYPE_HTTP.equals(t) && !TYPE_SOCKS5.equals(t)) {
            throw new IllegalArgumentException(
                    "proxy.type 只能是 " + TYPE_HTTP + " 或 " + TYPE_SOCKS5 + "，当前为: " + type);
        }
        if (port > 65535) {
            throw new IllegalArgumentException("proxy.port 超出范围(1-65535)，当前为: " + port);
        }
        if (TYPE_SOCKS5.equals(t) && hasAuth()) {
            //okhttp不支持SOCKS认证；JDK侧只认全局的java.net.Authenticator，无法按代理实例配置。
            //静默不认证比直接报错更糟，这里快速失败。
            throw new IllegalArgumentException(
                    "proxy.type=SOCKS5 不支持 username/password 认证（okhttp与JDK均无法按代理实例配置SOCKS认证）。"
                            + "请改用 type: HTTP，或清空 username/password 并使用免认证的SOCKS代理。");
        }
    }

    /**
     * 用于缓存client的键，不含凭据（凭据不改变socket）
     */
    public String cacheKey() {
        return host.trim() + ":" + port + ":" + normalizedType();
    }

    @Override
    public String toString() {
        return "ProxyConfig{host='" + host + "', port=" + port + ", type=" + normalizedType()
                + ", auth=" + (hasAuth() ? "yes" : "no") + "}";
    }
}