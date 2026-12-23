package org.wowtools.hppt.run.sc.websocket;

import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.framing.PingFrame;
import org.java_websocket.handshake.ServerHandshake;
import org.wowtools.hppt.common.util.ClientCertConfig;
import org.wowtools.hppt.common.util.IoThreadUtil;
import org.wowtools.hppt.common.util.ProxyConfig;
import org.wowtools.hppt.common.util.ReconnectBackoff;
import org.wowtools.hppt.common.util.ServerTrustConfig;
import org.wowtools.hppt.common.util.SslContextUtil;
import org.wowtools.hppt.run.sc.common.ClientSessionService;
import org.wowtools.hppt.run.sc.pojo.ScConfig;

import javax.net.ssl.SSLSocketFactory;

import java.net.URI;
import java.nio.ByteBuffer;

/**
 * WebSocket协议客户端 - Java-WebSocket实现
 * SC主动连接SS，使用WebSocket二进制帧传输数据
 *
 * @author liuyu
 * @date 2024/3/12
 */
@Slf4j
public class WebSocketClientSessionService extends ClientSessionService {

    private WebSocketClient wsClient;

    public WebSocketClientSessionService(ScConfig config) throws Exception {
        super(config);
    }

    @Override
    public void connectToServer(ScConfig config, Cb cb) throws Exception {
        String url = config.websocket.serverUrl + "/s";
        ProxyConfig proxy = config.websocket.proxy;
        if (null != proxy) {
            proxy.validate();
        }
        ClientCertConfig clientCert = config.websocket.clientCert;
        if (null != clientCert) {
            clientCert.validate();
        }
        ServerTrustConfig serverTrust = config.websocket.serverTrust;
        if (null != serverTrust) {
            serverTrust.validate();
        }
        //两者都没配时保持null，让TLS升级走原来的 SSLSocketFactory.getDefault() 路径，
        //不引入任何行为差异。配了任一项才在重连循环外解析一次：既是快速失败
        //（配置错了不要每次重连都刷一遍同样的异常），也避免每次重连都重新读盘解析PEM
        boolean needCustomSsl = (null != clientCert && clientCert.enabled())
                || (null != serverTrust && serverTrust.enabled());
        SSLSocketFactory sslSocketFactory = needCustomSsl
                ? SslContextUtil.sslSocketFactory(clientCert, serverTrust)
                : null;
        if (null != sslSocketFactory) {
            if (null != clientCert && clientCert.enabled()) {
                log.info("websocket 启用客户端证书 {}", clientCert);
            }
            if (null != serverTrust && serverTrust.enabled()) {
                log.info("websocket 启用服务端信任库 {}", serverTrust);
            }
        }
        ReconnectBackoff backoff = new ReconnectBackoff(config.transportReconnectBaseDelayMillis,
                config.transportReconnectMaxDelayMillis, config.transportReconnectJitterMillis);
        IoThreadUtil.startIoThread(() -> {
            while (running) {
                final String[] disconnectReason = {"websocket closed"};
                WebSocketClient currentClient = new WebSocketClient(URI.create(url)) {
                    @Override
                    public void onOpen(ServerHandshake handshake) {
                        log.info("ws opened {}", url);
                    }

                    @Override
                    public void onMessage(ByteBuffer bytes) {
                        try {
                            byte[] data = new byte[bytes.remaining()];
                            bytes.get(data);
                            receiveServerBytes(data);
                        } catch (Exception e) {
                            log.warn("receiveServerBytes err", e);
                            disconnectReason[0] = "receiveServerBytes err:" + e.getMessage();
                            close();
                        }
                    }

                    @Override
                    public void onMessage(String message) {
                        //只使用二进制消息，忽略文本消息
                    }

                    @Override
                    public void onClose(int code, String reason, boolean remote) {
                        disconnectReason[0] = "ws closed code=" + code + " reason=" + reason + " remote=" + remote;
                        log.info("{}", disconnectReason[0]);
                    }

                    @Override
                    public void onError(Exception ex) {
                        disconnectReason[0] = "ws error:" + ex.getMessage();
                        if (running) {
                            log.warn("ws error", ex);
                        }
                    }
                };
                currentClient.setConnectionLostTimeout(0);
                if (null != sslSocketFactory) {
                    //必须在connectBlocking之前设置。只影响wss的TLS升级，不动ws的socket路径
                    //日志已经在循环外打过了，这里不要再打，否则每断一次刷一遍
                    currentClient.setSslSocketFactory(sslSocketFactory);
                }
                if (null != proxy && proxy.enabled()) {
                    //必须在connectBlocking之前设置
                    currentClient.setProxy(proxy.toProxy());
                    String auth = proxy.basicAuthHeaderValue();
                    if (null != auth) {
                        currentClient.setProxyAuthorization(auth);
                    }
                    log.info("websocket 启用代理 {}", proxy);
                }
                try {
                    if (!currentClient.connectBlocking()) {
                        disconnectReason[0] = "ws connectBlocking false";
                    } else {
                        wsClient = currentClient;
                        markTransportReady("websocket");
                        backoff.reset();
                        cb.end(null);
                        while (running && currentClient.isOpen()) {
                            try {
                                Thread.sleep(200);
                            } catch (InterruptedException ignored) {
                            }
                        }
                    }
                } catch (Exception e) {
                    disconnectReason[0] = "ws client err:" + e.getMessage();
                    if (running) {
                        log.warn("ws connect err", e);
                    }
                } finally {
                    closeClient(currentClient);
                }
                if (!running) {
                    return;
                }
                long delayMillis = backoff.nextDelayMillis();
                transportDisconnected(disconnectReason[0]);
                recordTransportReconnect("websocket", disconnectReason[0],
                        backoff.getConsecutiveFailures(), delayMillis);
                sleepForReconnect(delayMillis);
            }
        }, "hppt-io-ws-client");

        //启动ping线程
        long pingInterval = config.websocket.pingInterval;
        if (pingInterval > 0) {
            Thread.startVirtualThread(() -> {
                while (running) {
                    try {
                        Thread.sleep(pingInterval);
                    } catch (InterruptedException ignored) {
                        break;
                    }
                    try {
                        WebSocketClient currentClient = wsClient;
                        if (running && currentClient != null && currentClient.isOpen()) {
                            currentClient.sendFrame(new PingFrame());
                        }
                    } catch (Exception e) {
                        log.warn("ping err", e);
                        closeClient(wsClient);
                    }
                }
            });
        }
    }

    @Override
    public void sendBytesToServer(byte[] bytes) {
        try {
            WebSocketClient currentClient = wsClient;
            if (currentClient != null && currentClient.isOpen()) {
                currentClient.sendDirect(bytes);
            }
        } catch (Exception e) {
            log.warn("sendBytesToServer err", e);
            closeClient(wsClient);
        }
    }

    @Override
    protected void doClose() throws Exception {
        if (null != wsClient) {
            wsClient.close();
        }
    }

    private void closeClient(WebSocketClient currentClient) {
        if (currentClient == null) {
            return;
        }
        try {
            currentClient.close();
        } catch (Exception ignored) {
        }
        if (wsClient == currentClient) {
            wsClient = null;
        }
    }
}
