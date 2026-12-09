package com.dsh.peers;

import com.easytier.jni.EasyTierJNI;

import java.io.File;

/** 内核与 sshd 的胶水层：不碰 Android API，方便脱离 App 直接跑。 */
public class NodeCore {

    public interface Log { void line(String text); }

    /** 打开节点页的本地入口：`127.0.0.1:22222` 经隧道落到对端网关口。 */
    public static final int FORWARD_PORT = 22222;

    private final File dir;
    private final Log log;
    private String instanceName = "dsh-mobile";
    private SshRunner ssh;
    public volatile int sshPort;
    public volatile String vip = "";

    public NodeCore(File dir, Log log) {
        this.dir = dir;
        this.log = log;
    }

    /** 加载两个 so：jni 库的 DT_NEEDED 指着 ffi，两者都得在 nativeLibraryDir 里。 */
    public static void loadLibs(String ffiPath, String jniPath) {
        System.load(ffiPath);
        System.load(jniPath);
    }

    /** `forwardDst` 为空表示只入网不转发；否则把本地 22222 打到对端 `地址:端口`。 */
    public String startNetwork(ConnectionCode code, String deviceName, String forwardDst) throws Exception {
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

    /** 从内核状态里读自己的虚拟地址，DHCP 分配的那个为准。 */
    public String refreshVip(String infosJson) {
        String found = "";
        int at = infosJson == null ? -1 : infosJson.indexOf("\"virtual_ipv4\":{\"address\":{\"addr\":");
        if (at >= 0) {
            String rest = infosJson.substring(at + "\"virtual_ipv4\":{\"address\":{\"addr\":".length());
            StringBuilder digits = new StringBuilder();
            for (int i = 0; i < rest.length(); i++) {
                char c = rest.charAt(i);
                if (Character.isDigit(c)) digits.append(c); else break;
            }
            if (digits.length() > 0) {
                long addr = Long.parseLong(digits.toString());
                found = ((addr >> 24) & 0xFF) + "." + ((addr >> 16) & 0xFF) + "." + ((addr >> 8) & 0xFF) + "." + (addr & 0xFF);
            }
        }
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
        return sb.toString();
    }
}
