package org.wowtools.hppt.run.sc.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.wowtools.hppt.common.util.ClientCertConfig;
import org.wowtools.hppt.common.util.CommonConfig;
import org.wowtools.hppt.common.util.ProxyConfig;
import org.wowtools.hppt.common.util.ServerTrustConfig;

import java.util.ArrayList;

/**
 * @author liuyu
 * @date 2023/11/5
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ScConfig extends CommonConfig {

    /**
     * 客户端netty workerGroup 线程数，默认按CPU数计算
     */
    public int workerGroupNum = 0;

    /**
     * 插件目录，默认在根目录的addons下
     */
    public String addonsPath;

    /**
     * 绑定到本机的哪个ip
     */
    public String localHost;

    public static final class Forward {
        /**
         * 绑定到本机的哪个ip
         */
        public String localHost;
        /**
         * 本机代理端口
         */
        public int localPort;
        /**
         * 远程ip或域名
         */
        public String remoteHost;
        /**
         * 远程端口
         */
        public int remotePort;

    }

    public static final class PostConfig {
        /**
         * 服务端http地址，可以填nginx转发过的地址
         */
        public String serverUrl;

        /**
         * 人为添加一个发送等待时间（毫秒），若网络质量不佳或发送请求过于频繁，可设置一个大于0的值来等待若干毫秒后一起发送
         */
        public long sendSleepTime = 5;

        /**
         * 网络代理，可选。不配置或host留空则直连。
         * 只有sc侧（拨出方）需要配置，ss侧是http服务端，配了无效。
         */
        public ProxyConfig proxy;

        /**
         * 客户端证书，可选，用于双向TLS。只有sc侧需要配置。
         * 仅在serverUrl为https时生效。
         */
        public ClientCertConfig clientCert;

        /**
         * 服务端证书信任配置，可选。服务端证书由私有CA签发时配置。
         * 不配置则沿用既有行为（post侧信任所有）。
         */
        public ServerTrustConfig serverTrust;

    }

    public static final class WebSocketConfig {
        /**
         * 服务端http地址，可以填nginx转发过的地址，但注意加允许ws转发的配置
         */
        public String serverUrl;

        /**
         * 网络代理，可选。不配置或host留空则直连。
         * 只有sc侧（拨出方）需要配置。HTTP代理和SOCKS5代理均支持。
         */
        public ProxyConfig proxy;

        /**
         * 客户端证书，可选，用于双向TLS。只有sc侧需要配置。
         * 仅在serverUrl为wss时生效。
         */
        public ClientCertConfig clientCert;

        /**
         * 服务端证书信任配置，可选。服务端证书由私有CA签发（不在JDK cacerts里）时配置。
         * 不配置则沿用JDK默认信任库。
         */
        public ServerTrustConfig serverTrust;

        /**
         * 发送websocket ping的周期(毫秒)，定期发送一个ping心跳信号以防止ws闲置断开，小于等于0则不执行心跳ping，默认3000
         */
        public long pingInterval = 30000;

        /**
         * netty workerGroupNum 默认按CPU数计算
         */
        public int workerGroupNum = 0;
    }

    public static final class HpptConfig {
        /**
         * 服务端host
         */
        public String host;
        /**
         * 服务端端口
         */
        public int port;

        /**
         * 用几个字节来作为长度位，对应最多可发送Max(256^lengthFieldLength-1,2^31-1)长度的字节，只支持1、2、3、4，服务端与客户端必须一致，默认3
         */
        public int lengthFieldLength = 3;

        /**
         * netty workerGroupNum 默认0，即按cpu核心数动态计算
         */
        public int workerGroupNum = 0;
    }

    public static final class RHpptConfig {
        /**
         * 启动服务端口
         */
        public int port;

        /**
         * 用几个字节来作为长度位，对应最多可发送Max(256^lengthFieldLength-1,2^31-1)长度的字节，只支持1、2、3、4，服务端与客户端必须一致，默认3
         */
        public int lengthFieldLength = 3;

    }

    public static final class RPostConfig {
        /**
         * 启动服务端口
         */
        public int port;

        /**
         * 等待真实端口返回数据的毫秒数，一般设一个略小于http服务超时时间的值
         */
        public long waitResponseTime = 30000;

        /**
         * 回复的servlet人为设置的延迟，避免客户端过于频繁的发请求
         */
        public long replyDelayTime = 0;

        /**
         * 服务端netty bossGroupNum 默认1
         */
        public int bossGroupNum = 1;

        /**
         * 服务端netty workerGroupNum 默认按CPU数计算
         */
        public int workerGroupNum = 0;
    }

    public static final class FileConfig {
        /**
         * 共享文件夹路径
         */
        public String fileDir;
    }

    /**
     * 运行类型 支持 websocket(以websocket协议传输数据)、post(以http post协议传输数据)、hppt(以hppt自定义的协议传输数据)
     */
    public String type;

    /**
     * 客户端用户名，每个sc进程用一个，不要重复
     */
    public String clientUser;
    /**
     * 客户端密码
     */
    public String clientPassword;

    /**
     * 向服务端发数据包包体的最大字节数，默认10M。包体过小影响传输性能，包体过大则可能导致发包超时或服务端拒绝等问题。
     * 例如，在使用nginx代理服务端端口时，有时会出现413 Request Entity Too Large问题，没办法改nginx的话就用这个值限制。
     */
    public int maxSendBodySize = 10 * 1024 * 1024;

    /**
     * 端口转发
     */
    public ArrayList<Forward> forwards;

    /**
     * 自定义生命周期实现类
     */
    public String lifecycle;

    public PostConfig post = new PostConfig();

    public WebSocketConfig websocket = new WebSocketConfig();

    public HpptConfig hppt = new HpptConfig();

    public RHpptConfig rhppt = new RHpptConfig();

    public RPostConfig rpost = new RPostConfig();

    public FileConfig file = new FileConfig();

    /**
     * 心跳周期 毫秒，若此值大于0，定期向服务端发送心跳包
     */
    public long heartbeatPeriod  = 120_000;

    /**
     * 接收服务端数据的内部队列大小，默认2048。
     * 对于RDP等突发高带宽协议，建议设置较大的值（如2048或更高）以避免队列溢出导致连接断开。
     */
    public int receiveQueueSize = 2048;

    /**
     * 连接断开或服务异常退出后的重启等待时间(毫秒)
     */
    public long restartDelayMillis = 1000;

    /**
     * 传输层断开后的首次重连等待时间(毫秒)
     */
    public long transportReconnectBaseDelayMillis = 1000;

    /**
     * 传输层断开后的最大重连等待时间(毫秒)
     */
    public long transportReconnectMaxDelayMillis = 15000;

    /**
     * 传输层重连等待抖动(毫秒)
     */
    public long transportReconnectJitterMillis = 300;


}
