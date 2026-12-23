# 配置文件说明

本文档以当前代码中的配置类为准：

- 客户端：`run/src/main/java/org/wowtools/hppt/run/sc/pojo/ScConfig.java`
- 服务端：`run/src/main/java/org/wowtools/hppt/run/ss/pojo/SsConfig.java`
- 公共配置：`run/src/main/java/org/wowtools/hppt/common/util/CommonConfig.java`

说明：

- 当前已移除 relay / 中继模式，文档中的配置均为普通模式
- 未识别字段会被忽略，但建议尽量只保留本文档中的有效字段
- `type` 既可以是内置类型，也可以是自定义插件类名

## 公共配置

客户端与服务端都支持：

```yaml
# 是否启用内容加密，默认 true
enableEncrypt: true
```

## 客户端 sc.yml

### 顶层字段

```yaml
# 内置类型：websocket / post / hppt / rhppt / rpost / file
# 也可以填写自定义 ClientSessionService 实现类名
type: post

# 客户端用户名，每个 sc 进程应使用唯一 user
clientUser: user1
clientPassword: 12345

# 插件目录，默认是程序根目录下的 addons
addonsPath: ./addons

# 客户端 netty workerGroup 线程数，默认 0，表示按 CPU 数动态计算
workerGroupNum: 0

# 默认绑定到本机哪个 IP；若为空则绑定到 0.0.0.0
localHost: 127.0.0.1

# 限制每次向服务端发送的最大包体，默认 10 MiB
maxSendBodySize: 10485760

# 生命周期实现类，全类名；为空则使用默认实现
lifecycle: com.example.MyClientLifecycle

# 心跳周期，毫秒；大于 0 时定期向服务端发心跳，默认 120000
heartbeatPeriod: 120000

# 接收服务端数据的内部队列大小，默认 2048
receiveQueueSize: 2048

# 整个 service 退出后的外层重启等待时间，默认 1000
restartDelayMillis: 1000

# 传输层断开后的首次重连等待时间，默认 1000
transportReconnectBaseDelayMillis: 1000

# 传输层断开后的最大重连等待时间，默认 15000
transportReconnectMaxDelayMillis: 15000

# 传输层重连等待抖动，默认 300
transportReconnectJitterMillis: 300
```

### 端口映射

```yaml
forwards:
  - localPort: 10022
    remoteHost: 127.0.0.1
    remotePort: 22

    # 可选，覆盖顶层 localHost
    localHost: 127.0.0.1
```

### `post`

```yaml
type: post
post:
  # 服务端 HTTP 地址，例如 http://host:20871 或 nginx 代理地址
  serverUrl: http://example.com:20871

  # 人为增加一个发送等待时间，单位毫秒，默认 5
  sendSleepTime: 5

  # 网络代理，可选；不写或 host 留空表示直连
  proxy:
    host: 127.0.0.1
    port: 7890
    # HTTP 或 SOCKS5，不区分大小写；不写按 HTTP 处理
    type: HTTP
    # 代理认证，可选；username 留空或不写表示不走认证
    username: ""
    password: ""

  # 客户端证书，可选，用于双向TLS；只在 serverUrl 为 https 时有意义
  clientCert:
    cert: /etc/hppt/certs/client.crt
    key: /etc/hppt/certs/client.key
    storePassword: ""

  # 服务端证书信任库，可选；服务端证书由私有CA签发时配置
  serverTrust:
    store: /etc/hppt/certs/ca.crt
    storePassword: ""
    storeType: ""
```

### `websocket`

```yaml
type: websocket
websocket:
  # 必须使用 ws:// 或 wss://
  serverUrl: ws://example.com:20871

  # 发送 websocket ping 的周期，毫秒；小于等于 0 则不发送，默认 30000
  pingInterval: 30000

  # 网络代理，可选；字段含义与 post.proxy 完全一致
  proxy:
    host: 127.0.0.1
    port: 7890
    type: HTTP
    username: ""
    password: ""

  # 客户端证书，可选，用于双向TLS；只在 serverUrl 为 wss 时有意义
  clientCert:
    cert: /etc/hppt/certs/client.crt
    key: /etc/hppt/certs/client.key
    storePassword: ""

  # 服务端证书信任库，可选；服务端证书不在JDK默认 cacerts 里时配置
  serverTrust:
    store: /etc/hppt/certs/ca.crt
    storePassword: ""
    storeType: ""

  # 预留字段，默认 0
  workerGroupNum: 0
```

### 关于代理配置

`post` 和 `websocket` 都支持通过代理拨号，字段含义相同：

| 字段 | 说明 |
| --- | --- |
| `host` | 代理地址。留空或整个 `proxy` 不写 = 直连 |
| `port` | 代理端口，必须大于 0 |
| `type` | `HTTP` 或 `SOCKS5`（`SOCKS` 是 `SOCKS5` 的别名），不区分大小写；不写按 `HTTP` 处理 |
| `username` | 代理认证用户名，可选。留空表示不走认证。**仅 `type: HTTP` 支持** |
| `password` | 代理认证密码，可选 |

注意几点：

- **只有主动拨号的一侧需要配置。** `post` / `websocket` 场景下是 `sc` 侧；`ss` 侧是监听方，配了没有任何作用。
- **这不是两端必须一致的配置**，与 `type`、`enableEncrypt` 不同。
- `rpost` 目前**不支持**代理。它的拨号方在 `ss` 侧，尚未实现。
- `post` 与 `websocket` 对两种代理类型的支持方式不同：`post` 由 okhttp 原生处理；`websocket` 的 SOCKS5 交给 JDK，HTTP 代理则由 hppt 自行实现 `CONNECT` 隧道。两者对使用者没有差别。
- 代理认证失败会给出明确报错（例如 `HTTP代理拒绝建立隧道: HTTP/1.1 407 Proxy Authentication Required`），不会静默直连。
- 配置非法（如 `type` 填了 `HTTP`/`SOCKS5` 以外的值）会在启动时直接报错。
- **`type: SOCKS5` 不支持 `username`/`password`**，配了会在启动时直接报错而不是静默不认证。原因是 okhttp 不支持 SOCKS 认证，JDK 侧只认全局的 `java.net.Authenticator`，无法按代理实例配置。需要认证请用 `type: HTTP`，或使用免认证的 SOCKS 代理。
- HTTP 代理的 `Proxy-Authorization` 是**预先**加在每个请求上的，不是等代理返回 407 再重试。后者会让每个请求多付一次往返，并且彻底废掉连接复用（实测连接复用率从数千倍掉到 2 倍，吞吐损失 33%~52%）。`proxyAuthenticator` 仍保留作兜底。

### 关于客户端证书配置（双向TLS）

> 本节只讲字段含义。证书文件怎么生成、怎么转换格式、报错怎么查，见 [证书与信任配置实操](tls.md)。

`post` 与 `websocket` 都支持在拨号时出示自己的证书，等价于 curl 的 `--cert` / `--key`：

```shell
curl -sk --cert /etc/hppt/certs/client.crt \
     --key  /etc/hppt/certs/client.key \
     -X POST 'https://xxx/s'
```

| 字段 | 说明 |
| --- | --- |
| `cert` | 证书文件路径。PEM（可含证书链）或 PKCS#12（`.p12`/`.pfx`） |
| `key` | 私钥文件路径，PEM 格式。`cert` 是 PKCS#12 时留空 |
| `storePassword` | PKCS#12 的仓库口令，仅在 `cert` 指向 `.p12`/`.pfx` 时需要 |

`cert` 与 `key` 都不写表示不启用；只写 `key` 会在启动时报错（没有证书无法完成握手）。

支持的私钥形态：

| PEM 头 | 格式 | 说明 |
| --- | --- | --- |
| `BEGIN PRIVATE KEY` | PKCS#8 | 直接使用 |
| `BEGIN RSA PRIVATE KEY` | PKCS#1 | 内部包装成 PKCS#8 |
| `BEGIN EC PRIVATE KEY` | SEC1 | 内部包装成 PKCS#8，曲线 OID 从文件里取 |

判断 PEM 还是 PKCS#12 依据的是**文件内容**而不是扩展名，扩展名靠不住。

注意几点：

- **只有主动拨号的一侧需要配置**，即 `post` / `websocket` 场景下的 `sc` 侧。`rpost` 目前不支持。
- **这不是两端必须一致的配置**，与 `type`、`enableEncrypt` 不同。
- **本配置只解决"我是谁"，不改变"服务端是否可信"。** 后者由下面的 [serverTrust](#关于服务端证书信任配置) 负责。具体来说：`post` 侧沿用既有的信任所有服务端证书行为；`websocket` 侧沿用 JDK 默认信任库（`cacerts`）。配置了客户端证书**不会**放宽服务端证书的校验——否则等于用一个无关的配置项降级了安全性。
- **不支持带口令的加密私钥**（`BEGIN ENCRYPTED PRIVATE KEY`），会直接报错并给出转换命令：`openssl pkey -in key.pem -out key.pem`。不支持 DSA 私钥。
- 启动时校验的是**路径**（存在、不是目录、可读）；**文件内容**是懒加载的——`post` 侧在第一次发请求时构建 client，`websocket` 侧在建连前构建 SSLContext。两者都只构建一次并缓存，不会在每次重连时重复读盘。想在上机前就确认内容能解析，用 [`tls.md`](tls.md) 第五节的 openssl 自检先跑一遍。

### 关于服务端证书信任配置

> 同上，文件的准备与排查见 [证书与信任配置实操](tls.md)。

`clientCert` 解决"我是谁"，`serverTrust` 解决"对方是不是我要连的那台机器"。服务端证书由私有 CA 签发、不在 JDK 默认 `cacerts` 里时，握手会报 `PKIX path building failed`，此时配置本项：

| 字段 | 说明 |
| --- | --- |
| `store` | 信任库文件路径。PEM 证书（可含多张 CA）或 JKS / PKCS#12 |
| `storePassword` | JKS / PKCS#12 的口令，PEM 时留空 |
| `storeType` | 二进制库的类型（`JKS` / `PKCS12`），可选。不写则自动探测 |
| `expiredCertPin` | 可选。服务端叶子证书的 SHA-256 指纹，用于放行过期证书。默认不填 = 不放宽 |

`store` 不写表示不启用，沿用既有的默认信任行为。判断 PEM 还是 JKS/PKCS#12 依据的同样是**文件内容**而不是扩展名。

注意几点：

- **只有主动拨号的一侧需要配置**，即 `post` / `websocket` 场景下的 `sc` 侧。与 `clientCert` 一样，`rpost` 目前不支持。
- **配了就会真正校验服务端身份，包括主机名。** 这一点两个协议的行为不同，是刻意的：`post` 侧原本信任所有服务端证书、也不校验主机名；一旦配置了 `serverTrust`，这两项宽松策略会一并收回，改用标准校验。理由是钉住了 CA 却不确认对方是不是那台机器是自相矛盾的。`websocket` 侧本来就走 JDK 默认校验，行为不变。
- **本配置只解决信任链，默认不放宽有效期校验。** 服务端证书过期仍然会握手失败（`CertificateExpiredException`），那属于运维需要更换证书的问题。
- 口令不会进入日志，也不会参与 client 缓存键的计算。
- 与 `clientCert` 一样：启动时只校验路径，文件内容懒加载并缓存一次。

证书文件的准备、格式转换、以及上机前如何用 openssl 先验一遍，见 [`tls.md`](tls.md)。

#### 关于过期证书的指纹豁免

运维推不动、又确实需要连一台证书已过期的机器时，用 `expiredCertPin` 按**证书指纹**放行单张证书，而不是给一个"信任所有"的总开关：

```shell
openssl x509 -in server.crt -noout -fingerprint -sha256
```

```yaml
serverTrust:
  store: /etc/hppt/certs/ca.crt
  # 换成你自己服务端证书的指纹，冒号可省
  expiredCertPin: "AA:BB:CC:DD:..."
```

冒号可以省略，直接粘贴 openssl 的输出即可。放行时日志会打一条 WARN 提醒，避免这个临时措施变成永久配置。

**放行的条件很窄，四条同时满足才放行：**

1. `store` 里的信任锚确实能建起链；
2. 握手失败的原因**确实**是证书过期（`CertificateExpiredException`）；
3. 失败链里叶子证书的 SHA-256 指纹与 `expiredCertPin` 一致；
4. 其余校验（签名、信任锚、主机名）照常执行。

证书尚未生效、信任锚对不上、签名不通过，这些一律照常拒绝——指纹匹配也不会放行。换句话说，这个开关只关掉"日期"这一项检查，别的一项都没关。

**证书换了之后请把这一项删掉。** 指纹一致意味着你带外确认过就是这一张证书，此时有效期检查已经不再提供额外信息，它剩下的唯一作用就是提醒你去换证书。

注意一个语义细节：如果把服务端证书本身（而不是签发它的 CA）放进了 `store`，那张证书自己就成了信任锚，配上 `expiredCertPin` 后会连上。这是预期行为——`store` 里放的就是这张证书，等于你已经确认过它了，指纹只影响日期判断，没有比 `store` 本身放宽任何东西。

### `hppt`

```yaml
type: hppt
hppt:
  host: 127.0.0.1
  port: 20871

  # 长度字段字节数，支持 1/2/3/4，默认 3
  lengthFieldLength: 3

  # 预留字段，默认 0
  workerGroupNum: 0
```

### `rhppt`

```yaml
type: rhppt
rhppt:
  # 本机监听端口，等待服务端反向连接
  port: 20871

  # 长度字段字节数，支持 1/2/3/4，默认 3
  lengthFieldLength: 3
```

### `rpost`

```yaml
type: rpost
rpost:
  # 本机监听 HTTP 端口，等待服务端通过 HTTP 反向访问
  port: 20871

  # 等待真实端口返回数据的毫秒数，默认 30000
  waitResponseTime: 30000

  # 回复前的人为延迟，默认 0
  replyDelayTime: 0

  # 预留字段
  bossGroupNum: 1
  workerGroupNum: 0
```

### `file`

```yaml
type: file
file:
  fileDir: /path/to/shared/dir
```

## 服务端 ss.yml

### 顶层字段

```yaml
# 内置类型：websocket / post / hppt / rhppt / rpost / file
# 也可以填写自定义 ServerSessionService 实现类名
type: post

# 插件目录，默认是程序根目录下的 addons
addonsPath: ./addons

# 服务端监听端口
port: 20871

# 服务端心跳超时，毫秒；小于等于 0 表示不启用
heartbeatTimeout: -1

# 新建真实连接时的超时时间，默认 30000
initSessionTimeout: 30000

# session 空闲检查周期相关超时，默认 300000
sessionTimeout: 300000

# 服务端缓存队列大小，默认 2048
messageQueueSize: 2048

# 每次向客户端返回的最大包体，默认 10 MiB
maxReturnBodySize: 10485760

# 生命周期实现类，全类名；为空则使用默认实现
lifecycle: com.example.MyServerLifecycle

# 密码最大尝试次数，默认 5
passwordRetryNum: 5

# 整个 service 退出后的外层重启等待时间，默认 1000
restartDelayMillis: 1000

# 传输层断开后的首次重连等待时间，默认 1000
transportReconnectBaseDelayMillis: 1000

# 传输层断开后的最大重连等待时间，默认 15000
transportReconnectMaxDelayMillis: 15000

# 传输层重连等待抖动，默认 300
transportReconnectJitterMillis: 300
```

### 管理接口

`ss` 可选开启本机 RESTful 管理接口。`management.port <= 0` 时关闭此特性；管理端口绑定失败会导致进程启动失败，避免进程存活但管理面不可用。

详细接口说明见 [`management-api.md`](management-api.md)。

```yaml
management:
  # <=0 表示关闭管理接口，默认 0
  port: 0

  # 默认仅监听本机
  host: 127.0.0.1

  # 可选 Bearer token；host 不是 localhost/127.0.0.1/::1 时必须配置
  token: ""
```

启用示例：

```yaml
management:
  host: 127.0.0.1
  port: 19091
  token: "change-me"
```

接口：

- `GET /api/v1/health`：健康状态，`UP`/`DEGRADED` 返回 HTTP 200，`STARTING`/`DOWN` 返回 HTTP 503
- `GET /api/v1/status`：进程、配置、当前 service、客户端与 session 明细
- `GET /api/v1/sessions`：活跃目标 TCP session 列表
- `GET /api/v1/clients`：已登录客户端列表
- `POST /api/v1/restart`：重启当前业务 service，不退出 JVM；管理端口保持可用
- `POST /api/v1/stop`：正常停止业务 service 并退出 `ss` 进程
- `POST /api/v1/stop?force=true`：强制执行 `System.exit(0)`

配置 `token` 后，请求需携带：

```bash
curl -H 'Authorization: Bearer change-me' http://127.0.0.1:19091/api/v1/health
```

### 允许的客户端

```yaml
clients:
  - user: user1
    password: 12345
  - user: user2
    password: 112233
```

### `post`

```yaml
type: post
post:
  # 等待真实端口返回数据的毫秒数，默认 10000
  waitResponseTime: 10000

  # 回复前的人为延迟，默认 0
  replyDelayTime: 0

  # 预留字段
  bossGroupNum: 1
  workerGroupNum: 0
```

### `websocket`

```yaml
type: websocket
websocket:
  # 预留字段
  bossGroupNum: 1
  workerGroupNum: 0
```

### `hppt`

```yaml
type: hppt
hppt:
  # 长度字段字节数，支持 1/2/3/4，默认 3
  lengthFieldLength: 3

  # 预留字段
  bossGroupNum: 1
  workerGroupNum: 0
```

### `rhppt`

```yaml
type: rhppt
rhppt:
  # 指向客户端监听端
  host: 127.0.0.1
  port: 20871

  # 长度字段字节数，支持 1/2/3/4，默认 3
  lengthFieldLength: 3
```

### `rpost`

```yaml
type: rpost
rpost:
  # 指向客户端监听的 HTTP 地址
  serverUrl: http://example.com:20871
```

### `file`

```yaml
type: file
file:
  fileDir: /path/to/shared/dir
```

## 关于重启与重连

推荐区分两个概念：

- `restartDelayMillis`
  - 整个 service 已经退出，由外层重新拉起时等待多久
- `transportReconnect*`
  - service 还活着，只是传输层断开时的局部重连退避

例如：

```yaml
restartDelayMillis: 1000
transportReconnectBaseDelayMillis: 1000
transportReconnectMaxDelayMillis: 60000
transportReconnectJitterMillis: 500
```

这表示：

- service 真退出时，1 秒后由外层重新启动
- transport 断开时按 1s、2s、4s... 的指数退避重试，直到上限 60s
