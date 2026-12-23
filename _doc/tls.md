# 证书与信任配置实操

[`config.md`](config.md) 讲的是 `clientCert` / `serverTrust` 有哪些字段，这篇讲的是**文件从哪来、怎么先验一遍、报错了怎么办**。

两者都只作用于 `post` 与 `websocket` 协议、且只有**主动拨号的一侧**（`sc`）需要配。`rpost` 目前不支持。

先厘清这两个配置各管什么，配反了会白忙一场：

| 配置 | 回答的问题 | 类比 curl |
| --- | --- | --- |
| `clientCert` | **我是谁** —— 我出示证书让服务端认我 | `--cert` / `--key` |
| `serverTrust` | **我信不信对面那台机器** —— 它给的证书我认不认 | `--cacert` |

## 我是不是真的需要配

| 你遇到的情况 | 需要配吗 | 配哪个 |
| --- | --- | --- |
| 服务端能正常连，只是想确认对面身份 | 建议配 | `serverTrust` |
| 握手报 `PKIX path building failed` | 要 | `serverTrust`（服务端证书是私有 CA 签的） |
| 服务端要求客户端证书，日志里有 `certificate required` | 要 | `clientCert` |
| 走了公司代理，代理要认证 | 不相关 | 那是 `proxy`，见 [config.md](config.md) |
| 证书过期，但短期内换不了 | 见下文"过期证书" | `serverTrust.expiredCertPin` |

**注意**：`post` 协议原本信任所有服务端证书、也不校验主机名。一旦配上 `serverTrust`，这两项宽松策略会一并收回，改用标准校验。如果原来的 `serverUrl` 指向的证书本来就不合规（自签、过期、主机名不符），配上之后反而连不上了——这是配置在起作用，不是配置错了。

## 一、准备一套自签 CA

内网小规模部署、或者只是想先跑通链路，自己签一套最快。**下面的命令都实测过。**

```shell
# 1. 根 CA。这一份的 ca.crt 就是要填进 serverTrust.store 的文件
openssl req -x509 -newkey rsa:2048 -sha256 -days 3650 -nodes \
  -keyout ca.key -out ca.crt \
  -subj "/CN=your-company-CA" \
  -addext "basicConstraints=critical,CA:TRUE"

# 2. 客户端密钥与 CSR
openssl req -newkey rsa:2048 -nodes \
  -keyout client.key -out client.csr \
  -subj "/CN=your-client-name"

# 3. 用 CA 签发客户端证书
openssl x509 -req -in client.csr -CA ca.crt -CAkey ca.key -CAcreateserial \
  -out client.crt -days 825 -sha256
```

几个容易踩的点：

- **`ca.crt` 是可以外发的，`ca.key` 不是。** `ca.key` 一旦泄露，任何人签出来的证书你都得认。生产环境别把它放在跑 hppt 的机器上。
- `-nodes` 表示私钥不加口令。hppt **不支持带口令的加密私钥**，见下面的转换表。
- 客户端证书**不需要** SAN。SAN（`subjectAltName`）是服务端证书用来做主机名校验的，客户端证书用不上。
- 如果第 3 步是拿别人的 CSR 签**服务端**证书，`openssl x509 -req` 默认**不会**把 CSR 里的扩展（含 SAN）带进证书，要加 `-copy_extensions copy`。少了这个，hppt 侧会报 `Hostname ... not verified`。

签完把证书链拼一下（可选，但拼上更稳妥，有些服务端不会自己补中间证书）：

```shell
cat client.crt ca.crt > client-chain.crt
```

hppt 两种都收：`client.crt` 单张，或 `client-chain.crt` 带链。

## 二、公司已有 CA 的情况

不需要自己造 CA，只要拿到**签发服务端证书的那个 CA 的根证书**就行：

```shell
# 从服务端把证书链抓下来，最后一张通常就是根 CA
openssl s_client -connect your-host:443 -showcerts </dev/null 2>/dev/null \
  | openssl x509 -outform PEM > ca.crt
```

抓完**一定要核对指纹**，别拿到中间人给你的东西还当根证书用：

```shell
openssl x509 -in ca.crt -noout -fingerprint -sha256 -subject
```

跟运维提供的、或跟公司内网公示的指纹比对一致再往下走。

## 三、格式转换速查

hppt 判断文件格式看的是**文件内容**而不是扩展名——扩展名靠不住，把 PKCS#12 存成 `.pem` 的情况真实存在。

私钥：

| 现状（PEM 首行） | hppt 支持 | 转换命令 |
| --- | --- | --- |
| `BEGIN PRIVATE KEY`（PKCS#8） | 直接用 | — |
| `BEGIN RSA PRIVATE KEY`（PKCS#1） | 直接用（内部包装） | — |
| `BEGIN EC PRIVATE KEY`（SEC1） | 直接用（内部包装） | — |
| `BEGIN ENCRYPTED PRIVATE KEY` | **不支持** | `openssl pkey -in key.pem -out key.pem` |
| `BEGIN DSA PRIVATE KEY` | **不支持** | 换成 RSA/EC 证书 |

证书与信任库：

| 想要的 | 命令 |
| --- | --- |
| PEM → PKCS#12（客户端证书打包） | `openssl pkcs12 -export -in client.crt -inkey client.key -out client.p12 -passout pass:你的口令` |
| PKCS#12 → PEM（拆开看） | `openssl pkcs12 -in client.p12 -nokeys -out client.crt` |
| CA → JKS 信任库 | `keytool -importcert -noprompt -alias my-ca -file ca.crt -keystore ca.jks -storetype JKS -storepass 你的口令` |
| 查 PKCS#12 里有什么 | `keytool -list -v -keystore client.p12 -storepass 你的口令` |
| 查 PEM 里是什么 | `openssl x509 -in ca.crt -noout -subject -issuer -dates` |

上面这些产出的文件，都实测过能被 hppt 直接加载：PKCS#8 / PKCS#1 / 证书链 / PKCS#12 四种客户端证书形态，以及 PEM / JKS / PKCS#12 三种信任库形态。

## 四、写进配置

`sc.yml`，`post` 与 `websocket` 的字段完全一样：

```yaml
type: websocket
websocket:
  serverUrl: wss://your-host:8090/path

  clientCert:
    cert: /etc/hppt/certs/client-chain.crt   # PEM（可含链）或 .p12/.pfx
    key: /etc/hppt/certs/client.key          # cert 是 .p12 时留空
    storePassword: ""                        # 仅 .p12/.pfx 需要

  serverTrust:
    store: /etc/hppt/certs/ca.crt            # PEM（可含多张CA）或 JKS/PKCS#12
    storePassword: ""                        # PEM 留空
    storeType: ""                            # JKS/PKCS12，不填按内容自动探测
```

## 五、上机之前先用 openssl 验一遍

**强烈建议**。证书问题在 openssl 层面几分钟就能定位，混在 hppt 的日志里就得靠猜。

起一个最小的双向 TLS 服务端（拿上面签的 `srv.crt`）：

```shell
openssl s_server -accept 24433 -cert srv.crt -key srv.key -CAfile ca.crt -Verify 1 -quiet
```

然后用**和 hppt 完全相同的那几个文件**去连：

```shell
echo | openssl s_client -connect 127.0.0.1:24433 \
  -cert client.crt -key client.key \
  -CAfile ca.crt -verify_return_error -servername localhost
```

看最后一行：

- `Verify return code: 0 (ok)` —— 证书本身没问题，hppt 连不上就是别的原因（路径写错、文件权限、协议层）
- 非 0 —— 证书有问题，照下面的表处理

`-servername` 别漏。不带它做主机名校验时行为跟 hppt 不一样，会给你一个假的"通过"。

curl 那条路也顺手验一下，能直观看到服务端要不要你出示证书：

```shell
curl -v --cert /etc/hppt/certs/client-chain.crt --key /etc/hppt/certs/client.key \
     --cacert /etc/hppt/certs/ca.crt \
     'https://your-host:8090/path'
```

## 六、常见报错对照

| 报错 | 出在哪一侧 | 原因与处理 |
| --- | --- | --- |
| `PKIX path building failed` / `unable to find valid certification path` | sc | 信任库里没有签发服务端证书的 CA。把**根** CA（不是叶子证书）放进 `serverTrust.store` |
| `CertificateExpiredException` | sc | 证书过期。换证书；实在换不了见下文"过期证书" |
| `Hostname your-host not verified` | sc | 服务端证书 SAN 里没有这个主机名。要么让运维重签带上 SAN，要么用证书里写着的名字连 |
| `Received fatal alert: certificate_required` | 服务端 | 服务端要客户端证书，你没配 `clientCert` |
| `bad certificate` / `unknown ca` | 服务端 | 你的客户端证书服务端不认。确认服务端信任的是你这套 CA |
| `不支持带口令的加密私钥` | sc 启动/首次请求 | 按上面的转换表用 `openssl pkey` 去掉口令 |
| `配置了 clientCert 就必须提供 clientCert.cert` | sc 启动 | 只写了 `key`。PEM 形态下 `cert` 是必填的 |
| `PKCS#12 文件里没有找到私钥条目` | sc | 那个 `.p12` 只装了证书没装私钥，重新 `openssl pkcs12 -export` |
| `serverTrust.store 既不是PKCS#12也不是JKS` | sc | 文件内容不是这几种格式，显式指定 `storeType` 或转成 PEM |
| `clientCert.cert 是PEM格式，此时必须同时提供 clientCert.key` | sc | PEM 证书必须配私钥；只有 PKCS#12 才能只给一个文件 |

## 七、过期证书

服务端证书过期属于运维问题，正确解法是换证书。推不动、又确实要连的时候，可以用 `expiredCertPin` 按**证书指纹**放行单张证书：

```shell
openssl x509 -in server.crt -noout -fingerprint -sha256
```

```yaml
serverTrust:
  store: /etc/hppt/certs/ca.crt
  expiredCertPin: "AA:BB:CC:DD:..."   # 冒号可省，直接粘 openssl 的输出
```

放行条件很窄：**信任锚能建链** + **失败原因确实是过期** + **叶子证书指纹一致**，三条同时满足才放行；签名、信任锚、主机名照常校验。证书尚未生效、信任锚对不上、签名不通过，指纹再对也不放行。

放行时日志会打一条 WARN。**证书换了就把这项删掉**——它的唯一作用是提醒你去换证书。

## 八、部署上的几件事

**文件权限。** 私钥按 600、属主设为跑 hppt 的那个用户：

```shell
chmod 600 /etc/hppt/certs/client.key
chown hppt:hppt /etc/hppt/certs/*.key
```

**改动不会热生效。** 证书和信任库只在建立 SSLContext 时读一次并缓存。换了文件要**重启 sc 进程**，不是重连一下就够。

**启动时校验的只是路径。** `validate()` 在启动时检查文件存在、不是目录、可读；**文件内容**（PEM 能否解析、PKCS#12 口令对不对）是懒加载的——`post` 侧在第一次发请求时构建 client，`websocket` 侧在建连前构建。所以想在上机前就确认内容没问题，跑一遍第五节的 openssl 自检。

**别把证书提交进仓库。** 仓库的 `.gitignore` 已经排除了 `*.pem` `*.key` `*.crt` `*.p12` `*.jks` 等。配置里写的是**路径**，证书文件本身放在部署机上。

**定期看到期时间：**

```shell
for f in /etc/hppt/certs/*.crt; do
  printf '%-40s %s\n' "$f" "$(openssl x509 -in "$f" -noout -enddate 2>/dev/null || echo '非证书文件')"
done
```

CA 的有效期一般比叶子证书长得多，但自签 CA 设成 10 年也别忘了它——CA 一过期，它签过的一切都得重来。