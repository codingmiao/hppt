package org.wowtools.hppt.common.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PEM解析工具，只依赖JDK，不引入BouncyCastle。
 * <p>
 * 支持的私钥格式：
 * <ul>
 *     <li>{@code BEGIN PRIVATE KEY} —— PKCS#8明文，直接用</li>
 *     <li>{@code BEGIN RSA PRIVATE KEY} —— PKCS#1，需要包装成PKCS#8</li>
 *     <li>{@code BEGIN EC PRIVATE KEY} —— SEC1，需要包装成PKCS#8（曲线OID从[0]标签里取）</li>
 * </ul>
 * 不支持带口令的加密私钥：JDK没有可用的解密入口，这里直接报错并给出openssl转换命令，
 * 比让用户面对一个含糊的解析失败要好。
 *
 * @author liuyu
 */
public class PemUtil {

    private static final Pattern PEM_BLOCK = Pattern.compile(
            "-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", Pattern.DOTALL);

    /** PKCS#8里的算法OID，用来决定用哪个KeyFactory */
    private static final String OID_RSA = "1.2.840.113549.1.1.1";
    private static final String OID_EC = "1.2.840.10045.2.1";
    private static final String OID_DSA = "1.2.840.10040.4.3";
    private static final String OID_ED25519 = "1.3.101.112";
    private static final String OID_ED448 = "1.3.101.110";

    /** id-ecPublicKey的OID字节，包装SEC1时要写进AlgorithmIdentifier */
    private static final byte[] OID_EC_PUBLIC_KEY = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 0x02, 0x01};
    /** rsaEncryption的OID字节 */
    private static final byte[] OID_RSA_ENCRYPTION = {0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01};

    private PemUtil() {
    }

    /**
     * 按内容判断是不是PEM，而不是看扩展名——扩展名靠不住（有人把PKCS#12存成.pem的情况确实存在，
     * 反之亦然）。
     * <p>
     * PEM的armor行只可能出现在文本里，而PKCS#12是DER二进制，前几个字节必然是
     * {@code 30 82}（SEQUENCE + 长整数长度），不可能出现 {@code -----BEGIN }。
     * 因此只需找开头一小段就够了，没必要把整个文件当字符串扫一遍。
     */
    public static boolean looksLikePem(byte[] data) {
        if (null == data || data.length == 0) {
            return false;
        }
        int limit = Math.min(data.length, 4096);
        String head = new String(data, 0, limit, StandardCharsets.ISO_8859_1);
        return head.contains(PEM_ARMOR_HINT);
    }

    private static final String PEM_ARMOR_HINT = "-----BEGIN ";

    /**
     * 从文件读取证书链。文件里可以有多段CERTIFICATE（证书链），按出现顺序返回。
     */
    public static List<X509Certificate> readCertificateChain(Path file) throws IOException {
        String text = readText(file);
        List<X509Certificate> chain = new ArrayList<>();
        CertificateFactory factory;
        try {
            factory = CertificateFactory.getInstance("X.509");
        } catch (Exception e) {
            throw new IOException("无法初始化X.509证书解析器", e);
        }
        Matcher m = PEM_BLOCK.matcher(text);
        while (m.find()) {
            String label = m.group(1).trim();
            if (!"CERTIFICATE".equals(label) && !"TRUSTED CERTIFICATE".equals(label) && !"X509 CERTIFICATE".equals(label)) {
                continue;
            }
            byte[] der = base64Decode(m.group(2), label);
            try {
                chain.add((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(der)));
            } catch (CertificateException e) {
                throw new IOException("证书解析失败 " + file + ": " + e.getMessage(), e);
            }
        }
        if (chain.isEmpty()) {
            throw new IOException("文件中没有找到任何 CERTIFICATE 段: " + file);
        }
        return chain;
    }

    /**
     * 从文件读取私钥。自动识别PKCS#8 / PKCS#1 / SEC1三种PEM形态。
     */
    public static PrivateKey readPrivateKey(Path file) throws IOException {
        String text = readText(file);
        Matcher m = PEM_BLOCK.matcher(text);
        List<Block> blocks = new ArrayList<>();
        while (m.find()) {
            blocks.add(new Block(m.group(1).trim(), base64Decode(m.group(2), m.group(1))));
        }
        if (blocks.isEmpty()) {
            throw new IOException("文件中没有找到任何私钥段: " + file);
        }
        Block b = blocks.get(0);
        byte[] pkcs8;
        switch (b.label) {
            case "PRIVATE KEY":
                // 已经是PKCS#8
                pkcs8 = b.der;
                break;
            case "RSA PRIVATE KEY":
                pkcs8 = wrapRsaPkcs1(b.der);
                break;
            case "EC PRIVATE KEY":
                pkcs8 = wrapEcSec1(b.der);
                break;
            case "ENCRYPTED PRIVATE KEY":
                throw new IOException("不支持带口令的加密私钥: " + file
                        + "\n请先转换掉口令，例如:\n"
                        + "  openssl pkey -in " + file.getFileName() + " -out key.pem"
                        + "\n（会提示输入原口令，导出的key.pem即为无口令的PKCS#8）");
            case "DSA PRIVATE KEY":
                throw new IOException("不支持 DSA 私钥: " + file);
            default:
                throw new IOException("无法识别的私钥段类型 \"" + b.label + "\": " + file);
        }
        return decodePkcs8(pkcs8, file);
    }

    private static PrivateKey decodePkcs8(byte[] pkcs8, Path file) throws IOException {
        String algOid = readFirstOid(pkcs8);
        String algorithm;
        if (OID_RSA.equals(algOid)) {
            algorithm = "RSA";
        } else if (OID_EC.equals(algOid)) {
            algorithm = "EC";
        } else if (OID_DSA.equals(algOid)) {
            algorithm = "DSA";
        } else if (OID_ED25519.equals(algOid)) {
            algorithm = "Ed25519";
        } else if (OID_ED448.equals(algOid)) {
            algorithm = "Ed448";
        } else {
            throw new IOException("私钥算法OID无法识别: " + algOid + " (" + file + ")");
        }
        try {
            KeyFactory kf = KeyFactory.getInstance(algorithm);
            return kf.generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        } catch (Exception e) {
            throw new IOException("私钥解析失败(" + algorithm + ") " + file + ": " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------
    // PKCS#1 / SEC1 -> PKCS#8 包装
    // ------------------------------------------------------------------

    /**
     * PKCS#1 RSAPrivateKey 包装成 PKCS#8 PrivateKeyInfo。
     * <pre>
     * PrivateKeyInfo ::= SEQUENCE {
     *   version                   INTEGER (0),
     *   privateKeyAlgorithm       AlgorithmIdentifier,
     *   privateKey                OCTET STRING   &lt;- 这里放PKCS#1的DER
     * }
     * </pre>
     */
    private static byte[] wrapRsaPkcs1(byte[] pkcs1) {
        byte[] algId = derSequence(derOid(OID_RSA_ENCRYPTION), derNull());
        return derSequence(derIntegerZero(), algId, derOctetString(pkcs1));
    }

    /**
     * SEC1 ECPrivateKey 包装成 PKCS#8。曲线的具名OID藏在可选的 [0] 标签里，
     * AlgorithmIdentifier 必须带上它，否则KeyFactory会拒绝。
     */
    private static byte[] wrapEcSec1(byte[] sec1) {
        byte[] curveOid = findNamedCurveOid(sec1);
        if (null == curveOid) {
            throw new IllegalArgumentException(
                    "EC私钥里没有具名曲线OID（可能是显式曲线参数形式，暂不支持），请转成PKCS#8: "
                            + "openssl ec -in key.pem -out key.pem");
        }
        byte[] algId = derSequence(derOid(OID_EC_PUBLIC_KEY), derOid(curveOid));
        return derSequence(derIntegerZero(), algId, derOctetString(sec1));
    }

    /**
     * 在SEC1结构的顶层找 [0] EXPLICIT 里的曲线OID。
     * SEC1 ::= SEQUENCE { version INTEGER, privateKey OCTET STRING,
     *                     parameters [0] EXPLICIT ..., publicKey [1] EXPLICIT ... }
     */
    private static byte[] findNamedCurveOid(byte[] sec1) {
        Tlv seq = outermostSequence(sec1);
        if (null == seq) {
            return null;
        }
        for (Tlv t : children(sec1, seq.contentStart, seq.contentStart + seq.contentLen)) {
            if (t.tag != 0xa0) {
                continue;
            }
            for (Tlv inner : children(sec1, t.contentStart, t.contentStart + t.contentLen)) {
                if (inner.tag == 0x06) {
                    byte[] oid = new byte[inner.contentLen];
                    System.arraycopy(sec1, inner.contentStart, oid, 0, inner.contentLen);
                    return oid;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 极简DER读写
    // ------------------------------------------------------------------

    private record Tlv(int tag, int contentStart, int contentLen) {
    }

    private record Block(String label, byte[] der) {
    }

    /**
     * 读出 [from, to) 区间内的所有TLV。只走到够用的深度，不做完整校验。
     */
    private static List<Tlv> children(byte[] d, int from, int to) {
        List<Tlv> out = new ArrayList<>();
        int i = from;
        while (i < to) {
            int tag = d[i] & 0xff;
            i++;
            int b = d[i++] & 0xff;
            int len;
            if (b < 0x80) {
                len = b;
            } else {
                int n = b & 0x7f;
                if (n > 3 || i + n > to) {
                    break;
                }
                len = 0;
                for (int k = 0; k < n; k++) {
                    len = (len << 8) | (d[i + k] & 0xff);
                }
                i += n;
            }
            if (i + len > to) {
                break;
            }
            out.add(new Tlv(tag, i, len));
            i += len;
        }
        return out;
    }

    /**
     * 取出私钥结构里算法OID的内容字节（不含tag和length）。
     * <p>
     * 传入的是{@code PrivateKeyInfo}或{@code AlgorithmIdentifier}本身，OID在第2层：
     * <pre>
     * PrivateKeyInfo      ::= SEQUENCE { INTEGER, AlgorithmIdentifier, OCTET STRING }
     * AlgorithmIdentifier ::= SEQUENCE { OID, ... }
     * </pre>
     * 所以这里先剥掉顶层SEQUENCE，再在它的直接子元素里找OID，而不是在顶层找SEQUENCE——
     * 顶层那个就是PrivateKeyInfo自己，往里再套一层会找不到。
     */
    private static String readFirstOid(byte[] der) {
        Tlv info = outermostSequence(der);
        if (null == info) {
            return null;
        }
        for (Tlv t : children(der, info.contentStart, info.contentStart + info.contentLen)) {
            if (t.tag == 0x06 && t.contentLen > 0) {
                //der本身就是AlgorithmIdentifier
                return oidToString(der, t.contentStart, t.contentLen);
            }
            if (t.tag == 0x30) {
                //der是PrivateKeyInfo，算法在AlgorithmIdentifier这个子SEQUENCE里
                for (Tlv inner : children(der, t.contentStart, t.contentStart + t.contentLen)) {
                    if (inner.tag == 0x06 && inner.contentLen > 0) {
                        return oidToString(der, inner.contentStart, inner.contentLen);
                    }
                }
            }
        }
        return null;
    }

    private static Tlv outermostSequence(byte[] der) {
        for (Tlv t : children(der, 0, der.length)) {
            return t.tag == 0x30 ? t : null;
        }
        return null;
    }

    private static String oidToString(byte[] d, int start, int len) {
        StringBuilder sb = new StringBuilder();
        sb.append(d[start] / 40).append('.').append(d[start] % 40);
        long value = 0;
        for (int i = start + 1; i < start + len; i++) {
            value = (value << 7) | (d[i] & 0x7f);
            if ((d[i] & 0x80) == 0) {
                sb.append('.').append(value);
                value = 0;
            }
        }
        return sb.toString();
    }

    private static byte[] derLength(int len) {
        if (len < 0x80) {
            return new byte[]{(byte) len};
        }
        int n = 1;
        for (int t = len >>> 8; t != 0; t >>>= 8) {
            n++;
        }
        byte[] r = new byte[n + 1];
        r[0] = (byte) (0x80 | n);
        for (int i = 0; i < n; i++) {
            r[1 + i] = (byte) (len >>> (8 * (n - 1 - i)));
        }
        return r;
    }

    private static byte[] derTlv(int tag, byte[] content) {
        byte[] l = derLength(content.length);
        byte[] r = new byte[1 + l.length + content.length];
        r[0] = (byte) tag;
        System.arraycopy(l, 0, r, 1, l.length);
        System.arraycopy(content, 0, r, 1 + l.length, content.length);
        return r;
    }

    private static byte[] derSequence(byte[]... parts) {
        return derTlv(0x30, concat(parts));
    }

    private static byte[] derOctetString(byte[] content) {
        return derTlv(0x04, content);
    }

    /**
     * OBJECT IDENTIFIER。注意AlgorithmIdentifier里的算法OID是裸OID(0x06)，
     * 不是包在OCTET STRING(0x04)里的——写成后者会产出结构非法的PKCS#8，
     * 而且KeyFactory的报错完全指不到这个原因。
     */
    private static byte[] derOid(byte[] content) {
        return derTlv(0x06, content);
    }

    private static byte[] derNull() {
        return derTlv(0x05, new byte[0]);
    }

    private static byte[] derIntegerZero() {
        return derTlv(0x02, new byte[]{0x00});
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) {
            n += p.length;
        }
        byte[] r = new byte[n];
        int o = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, r, o, p.length);
            o += p.length;
        }
        return r;
    }

    // ------------------------------------------------------------------

    private static String readText(Path file) throws IOException {
        if (!Files.exists(file)) {
            throw new IOException("文件不存在: " + file);
        }
        if (!Files.isReadable(file)) {
            throw new IOException("文件不可读: " + file);
        }
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    private static byte[] base64Decode(String body, String label) throws IOException {
        String clean = body.replaceAll("-----(BEGIN|END) [A-Z0-9 ]+-----", "");
        clean = clean.replaceAll("\\s", "");
        try {
            return Base64.getDecoder().decode(clean);
        } catch (IllegalArgumentException e) {
            throw new IOException("PEM段 base64 解码失败 (" + label + "): " + e.getMessage(), e);
        }
    }
}