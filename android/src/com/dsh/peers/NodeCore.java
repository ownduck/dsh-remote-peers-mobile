package com.dsh.peers;

import com.easytier.jni.EasyTierJNI;

import java.io.File;

/** 内核与 sshd 的胶水层：不碰 Android API，方便脱离 App 直接跑。 */
public class NodeCore {

    public interface Log { void line(String text); }

    /** 打开节点页的本地入口：`127.0.0.1:22222` 经隧道落到对端网关口。 */
    public static final int FORWARD_PORT = 22222;
    /** 观看媒体的本地 UDP 入口：转发到对端 go2rtc WebRTC 口（与桌面插件 SCREEN_PORTS.webrtc 同口径）。 */
    public static final int MEDIA_UDP_PORT = 22223;
    /** SFTP 的本地 TCP 入口：转发到对端节点 SSH 口（20300+末段），与桌面 ensurePortForward 同口径。 */
    public static final int SSH_FORWARD_PORT = 22224;
    /** App 本地文件桥的回环 HTTP 口：WebView 经它调 Java 侧 SFTP 封装，不经过内核隧道。 */
    public static final int BRIDGE_PORT = 22225;
    /** 对端 go2rtc WebRTC 监听口。 */
    public static final int PEER_WEBRTC_PORT = 8555;

    private final File dir;
    private final Log log;
    private String instanceName = "dsh-mobile";
    private SshRunner ssh;
    private static volatile boolean libsLoaded;
    public volatile int sshPort;
    public volatile String vip = "";

    public NodeCore(File dir, Log log) {
        this.dir = dir;
        this.log = log;
    }

    /** 新版 jni so 已把 ffi 静态进来，只加载它一个；放在 nativeLibraryDir 里。 */
    public static void loadLibs(String jniPath) {
        System.load(jniPath);
        libsLoaded = true;
    }

    /** 内核实例是进程级单例：换目标或重入网前必须先把它放掉，否则会报 instance already exists。 */
    public static void stopKernel() {
        if (!libsLoaded) return;
        EasyTierJNI.retainNetworkInstance(new String[0]);
    }

    /** `forwardDst` 为空表示只入网不转发；否则把本地 22222 打到对端 `地址:端口`。 */
    public String startNetwork(ConnectionCode code, String deviceName, String forwardDst) throws Exception {
        stopKernel();
        String toml = buildToml(code, instanceName, deviceName + "@mobile", forwardDst);
        int parsed = EasyTierJNI.parseConfig(toml);
        if (parsed != 0) throw new Exception("parseConfig=" + parsed + " err=" + EasyTierJNI.getLastError());
        int started = EasyTierJNI.runNetworkInstance(toml);
        if (started != 0) throw new Exception("runNetworkInstance=" + started + " err=" + EasyTierJNI.getLastError());
        log.line("内核已启动 net=" + code.net);
        return toml;
    }

    public String infos() {
        return EasyTierJNI.collectNetworkInfos(4);
    }

    /**
     * 运行期把本地端口转发到对端 dstIp:dstPort，内核不重启。
     * 先 CLEAR 再 ADD：本 App 只有这一组转发，CLEAR 不依赖旧目标即可清掉旧规则；
     * 不能用只带 bindAddr 的 REMOVE——服务端匹配要求 dst_addr 也相等，漏删会让新旧两条规则抢同一端口。
     * TCP 那条走节点页；UDP 那条走观看媒体（go2rtc WebRTC）。
     */
    public void setForward(String dstIp, int dstPort) throws Exception {
        int sshPort = sshPortFor(dstIp);
        String tcpCfg = "{\"bindAddr\":" + socketAddr("127.0.0.1", FORWARD_PORT)
                + ",\"dstAddr\":" + socketAddr(dstIp, dstPort) + ",\"socketType\":\"TCP\"}";
        String sshCfg = "{\"bindAddr\":" + socketAddr("127.0.0.1", SSH_FORWARD_PORT)
                + ",\"dstAddr\":" + socketAddr(dstIp, sshPort) + ",\"socketType\":\"TCP\"}";
        String udpCfg = "{\"bindAddr\":" + socketAddr("127.0.0.1", MEDIA_UDP_PORT)
                + ",\"dstAddr\":" + socketAddr(dstIp, PEER_WEBRTC_PORT) + ",\"socketType\":\"UDP\"}";
        String patch = "{\"portForwards\":[{\"action\":\"CLEAR\"},{\"action\":\"ADD\",\"cfg\":"
                + tcpCfg + "},{\"action\":\"ADD\",\"cfg\":" + sshCfg + "},{\"action\":\"ADD\",\"cfg\":" + udpCfg + "}]}";
        callPatch(patch);
    }

    /** 运行期清空转发，回到只入网不转发。 */
    public void clearForward() throws Exception {
        String patch = "{\"portForwards\":[{\"action\":\"CLEAR\"}]}";
        callPatch(patch);
    }

    private void callPatch(String patch) throws Exception {
        String request = "{\"instance\":{\"instanceSelector\":{\"name\":" + q(instanceName)
                + "}},\"patch\":" + patch + "}";
        String response = EasyTierJNI.callJsonRpc(
                "api.config.ConfigRpcService", "patch_config", null, request);
        if (response == null) {
            throw new Exception("callJsonRpc 失败: " + EasyTierJNI.getLastError());
        }
    }

    /** 构造 common.SocketAddr 的 protobuf JSON：{"ipv4":{"addr":n},"port":p}。 */
    static String socketAddr(String ip, int port) throws Exception {
        return "{\"ipv4\":{\"addr\":" + ipv4Num(ip) + "},\"port\":" + port + "}";
    }

    /** 点分 IPv4 转 protobuf 里的 uint32（无符号，用 long 承载）。 */
    static long ipv4Num(String ip) throws Exception {
        String[] parts = String.valueOf(ip).trim().split("\\.");
        if (parts.length != 4) throw new Exception("IP 不合法: " + ip);
        long num = 0;
        for (String part : parts) {
            int v = Integer.parseInt(part.trim());
            if (v < 0 || v > 255) throw new Exception("IP 段越界: " + ip);
            num = (num << 8) | v;
        }
        return num & 0xFFFFFFFFL;
    }

    /** 从内核状态里读自己的虚拟地址，DHCP 分配的那个为准。 */
    public String refreshVip(String infosJson) {
        String found = PeerList.myVip(infosJson);
        if (!found.isEmpty()) vip = found;
        return vip;
    }

    /** 端口跟着虚拟地址末段走：`20300 + 末段`，与桌面插件 sshListenPortOf 同口径。 */
    public static int sshPortFor(String vip) throws Exception {
        return 20300 + vipIndex(vip);
    }

    /** 网关端口：`20000 + 末段`，桌面插件 gatewayPortOf 同口径。 */
    public static int gatewayPortFor(String vip) throws Exception {
        return 20000 + vipIndex(vip);
    }

    static int vipIndex(String vip) throws Exception {
        String text = String.valueOf(vip).trim();
        int slash = text.indexOf('/');
        if (slash > 0) text = text.substring(0, slash);
        String[] parts = text.split("\\.");
        if (parts.length != 4) throw new Exception("虚拟地址不合法: " + vip);
        int last = Integer.parseInt(parts[3]);
        if (last < 0 || last > 254) throw new Exception("虚拟地址末段越界: " + vip);
        return last;
    }

    public void startSsh(int port, SshRunner.Auth auth, String sftpRoot) throws Exception {
        stopSsh();
        SshRunner runner = new SshRunner(dir, new SshRunner.Log() {
            @Override
            public void line(String text) {
                log.line(text);
            }
        });
        runner.start(port, auth, sftpRoot);
        ssh = runner;
        sshPort = port;
    }

    public void stopSsh() {
        SshRunner old = ssh;
        ssh = null;
        sshPort = 0;
        if (old != null) old.stop();
    }

    static String q(String value) {
        return "\"" + String.valueOf(value).replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String buildToml(ConnectionCode code, String instanceName, String hostname, String forwardDst) {
        StringBuilder sb = new StringBuilder();
        sb.append("instance_name = ").append(q(instanceName)).append('\n');
        sb.append("hostname = ").append(q(hostname)).append('\n');
        sb.append("dhcp = true\n");
        sb.append("listeners = [\"tcp://0.0.0.0:11010\", \"udp://0.0.0.0:11010\"]\n");
        sb.append("[network_identity]\n");
        sb.append("network_name = ").append(q(code.net)).append('\n');
        sb.append("network_secret = ").append(q(code.secret)).append('\n');
        for (String relay : code.relay) {
            sb.append("[[peer]]\n");
            sb.append("uri = ").append(q(relay)).append('\n');
        }
        if (forwardDst != null && !forwardDst.isEmpty()) {
            sb.append("[[port_forward]]\n");
            sb.append("bind_addr = ").append(q("127.0.0.1:" + FORWARD_PORT)).append('\n');
            sb.append("dst_addr = ").append(q(forwardDst)).append('\n');
            sb.append("proto = \"tcp\"\n");
        }
        sb.append("[flags]\n");
        sb.append("no_tun = true\n");
        // UDP 直连隧道开 FEC 前向纠错，抗公网 UDP 丢包（对端也需 2.7.1 且开启才生效）。
        sb.append("enable_udp_fec = true\n");
        // KCP 代理：把隧道里的 TCP 流封成 KCP 抗丢包；FEC 纳入 KCP，与桌面端口径一致，两端同开才生效。
        sb.append("enable_kcp_proxy = true\n");
        sb.append("enable_udp_fec_kcp = true\n");
        return sb.toString();
    }
}
