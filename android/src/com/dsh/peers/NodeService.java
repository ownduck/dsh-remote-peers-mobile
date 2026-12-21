package com.dsh.peers;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 前台服务：入网、sshd、网关都挂在它身上，App 退到后台也不断。 */
public class NodeService extends Service {

    public static final String ACTION_START = "com.dsh.peers.START";
    public static final String ACTION_STOP = "com.dsh.peers.STOP";
    public static final String EXTRA_NETWORK = "network";
    public static final String EXTRA_TARGET_NAME = "targetName";
    public static final String EXTRA_TARGET_VIP = "targetVip";

    public static volatile boolean running = false;
    public static volatile String stage = "未启动";
    public static volatile String error = "";
    public static volatile String networkId = "";
    public static volatile String vip = "";
    public static volatile String localName = "";
    public static volatile String targetName = "";
    public static volatile String targetVip = "";
    public static volatile int targetPort = 0;
    public static volatile String sshLine = "";
    private static volatile List<PeerList.Node> snapshot = Collections.emptyList();

    public static List<PeerList.Node> nodes() {
        return snapshot;
    }

    /** 现读一次节点列表：只由看得见节点页的时候调用，页面不在前台就不必打扰内核。 */
    public static synchronized void refresh() {
        NodeCore c = kernel;
        if (c == null) return;
        String infos = c.infos();
        if (infos == null || infos.isEmpty()) return;
        vip = c.refreshVip(infos);
        localName = PeerList.myName(infos);
        snapshot = PeerList.parse(infos, vip, localName);
    }

    /** 这个网络是否已经在这个进程里跑着。 */
    public static boolean isCurrent(String id) {
        return running && id.equals(networkId);
    }

    private static final String CHANNEL = "node";
    /** 转发/状态进入终态时唤醒等待的 ShellActivity，替代固定 sleep 轮询。 */
    public static final Object gate = new Object();
    public static volatile int gateVersion = 0;

    static void pulseGate() {
        synchronized (gate) {
            gateVersion++;
            gate.notifyAll();
        }
    }

    private static volatile NodeCore kernel;
    private NodeCore core;
    private PeerGateway gateway;
    private static volatile FileBridge bridge;
    private Thread worker;

    /** 当前活跃的文件桥，供 ShellActivity 下载落盘复用同一条 SFTP 连接。 */
    static FileBridge activeBridge() { return bridge; }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "节点", NotificationManager.IMPORTANCE_LOW));
        startForeground(1, new Notification.Builder(this, CHANNEL)
                .setContentTitle("移动节点")
                .setContentText("网络已连接")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .build());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopNode();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(action)) {
            String net = intent.getStringExtra(EXTRA_NETWORK);
            if (kernel != null && isCurrent(net)) {
                // 内核已在跑：只动态增删转发，不重启。
                reattach(intent);
            } else {
                stopNode();
                startNode(intent);
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopNode();
        super.onDestroy();
    }

    void log(String text) {
        stage = text;
        android.util.Log.i("Peers", text);
        appendDiag(text);
    }

    /** 阶段日志同步落 filesDir/rp-debug.log，绕开部分 ROM 对三方 App logcat 的限制。 */
    private void appendDiag(String text) {
        try {
            File f = new File(getFilesDir(), "rp-debug.log");
            String stamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(new Date());
            FileOutputStream fos = new FileOutputStream(f, true);
            fos.write((stamp + " " + text + "\n").getBytes(StandardCharsets.UTF_8));
            fos.close();
        } catch (Exception ignored) { }
    }

    /** 记录当前错误，供界面状态展示。 */
    void recordError(String text) {
        error = text;
        appendDiag("错误: " + text);
    }

    /** 内核常驻时，按目标动态加/删转发，毫秒级完成，不重启实例。 */
    void reattach(Intent intent) {
        targetName = intent.getStringExtra(EXTRA_TARGET_NAME);
        targetVip = intent.getStringExtra(EXTRA_TARGET_VIP);
        targetPort = targetVip == null || targetVip.isEmpty() ? 0 : portOf(targetVip);
        final NodeCore c = kernel;
        if (c == null) return;
        error = "";
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (targetPort == 0) {
                        c.clearForward();
                        stage = "运行中";
                    } else {
                        stage = "接通中";
                        c.setForward(targetVip, targetPort);
                        int ssh = NodeCore.sshPortFor(targetVip);
                        log("已接到 " + targetName + " 网关=" + targetVip + ":" + targetPort + " ssh=" + targetVip + ":" + ssh);
                        stage = "已接到 " + targetName;
                    }
                } catch (Exception e) {
                    recordError(String.valueOf(e.getMessage()));
                    stage = "失败";
                } finally {
                    pulseGate();
                }
            }
        }, "peers-attach").start();
    }

    synchronized void startNode(Intent intent) {
        networkId = intent.getStringExtra(EXTRA_NETWORK);
        targetName = intent.getStringExtra(EXTRA_TARGET_NAME);
        targetVip = intent.getStringExtra(EXTRA_TARGET_VIP);
        targetPort = targetVip == null || targetVip.isEmpty() ? 0 : portOf(targetVip);
        running = true;
        error = "";
        vip = "";
        sshLine = "";
        snapshot = Collections.emptyList();

        JSONObject network = networkId == null ? null : find(new NetworkStore(this).list(), networkId);
        if (network == null) {
            running = false;
            stage = "失败";
            error = "找不到这个网络";
            return;
        }
        final ConnectionCode code = new NetworkStore(this).codeOf(network);

        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dir = new File(getFilesDir(), "node");
                    if (!dir.exists() && !dir.mkdirs()) throw new Exception("建不了工作目录");

                    stage = "加载内核";
                    String libDir = getApplicationInfo().nativeLibraryDir;
                    NodeCore.loadLibs(libDir + "/libeasytier_android_jni.so");

                    core = new NodeCore(dir, new NodeCore.Log() {
                        @Override
                        public void line(String text) {
                            log(text);
                        }
                    });
                    kernel = core;

                    stage = "入网";
                    // 首次只入网不转发，目标转发在拿到虚拟地址后用 PatchConfig 动态加。
                    String toml = core.startNetwork(code, deviceHost(), "");
                    log("配置 " + toml.replace('\n', '|'));

                    String mine = "";
                    for (int i = 0; i < 60 && running; i++) {
                        Thread.sleep(200);
                        String infos = core.infos();
                        if (i % 5 == 0) log("等待虚拟地址 " + i + " " + (infos == null ? "null" : infos.substring(0, Math.min(160, infos.length()))));
                        mine = core.refreshVip(infos);
                        if (!mine.isEmpty()) break;
                    }
                    if (mine.isEmpty()) throw new Exception("等不到 DHCP 分配的虚拟地址");
                    vip = mine;

                    // 访问根只给共享存储：SFTP 已放开到真实 `/`，起始位置落在可读的地方。
                    final String homePath = "/storage/emulated/0";
                    final String rootsJson = "[{\"label\":\"内部存储\",\"path\":\"/storage/emulated/0\"}]";
                    gateway = new PeerGateway(code.token, new PeerGateway.Status() {
                        @Override
                        public boolean running() {
                            return core != null && core.sshPort > 0;
                        }

                        @Override
                        public int sshPort() {
                            return core == null ? 0 : core.sshPort;
                        }

                        @Override
                        public String home() {
                            return homePath;
                        }

                        @Override
                        public String rootsJson() {
                            return rootsJson;
                        }
                    }, new PeerGateway.Log() {
                        @Override
                        public void line(String text) {
                            log(text);
                        }

                        @Override
                        public void debug(String text) {
                            android.util.Log.i("Peers", text);
                        }
                    });

                    int sshPort = NodeCore.sshPortFor(mine);
                    stage = "起 sshd";
                    core.startSsh(sshPort, new SshRunner.Auth() {
                        @Override
                        public String accessFor(String user, String password) {
                            return gateway.accessFor(password);
                        }
                    }, "/");

                    int gatewayPort = NodeCore.gatewayPortFor(mine);
                    stage = "起网关";
                    gateway.start(gatewayPort);

                    stage = "起文件桥";
                    bridge = new FileBridge(NodeService.this, code.token, new FileBridge.Log() {
                        @Override
                        public void line(String text) { log(text); }
                        @Override
                        public void debug(String text) { android.util.Log.i("Peers", text); }
                    });
                    bridge.start();

                    sshLine = "ssh " + mine + ":" + sshPort + "（用户 dsh，口令同网关口令）\n网关 " + mine + ":" + gatewayPort;

                    refresh();
                    if (targetPort != 0) {
                        stage = "接通中";
                        core.setForward(targetVip, targetPort);
                        int ssh = NodeCore.sshPortFor(targetVip);
                        log("已接到 " + targetName + " 网关=" + targetVip + ":" + targetPort + " ssh=" + targetVip + ":" + ssh);
                    }
                    stage = targetPort == 0 ? "运行中" : "已接到 " + targetName;
                    pulseGate();
                    while (running) Thread.sleep(2000);
                } catch (Throwable t) {
                    recordError(String.valueOf(t.getMessage()));
                    stage = "失败";
                    running = false;
                    pulseGate();
                }
            }
        }, "peers-node");
        worker.start();
    }

    synchronized void stopNode() {
        running = false;
        Thread t = worker;
        worker = null;
        if (t != null) {
            try { t.interrupt(); } catch (Exception ignored) { }
        }
        NodeCore c = core;
        core = null;
        kernel = null;
        PeerGateway g = gateway;
        gateway = null;
        if (g != null) g.stop();
        FileBridge b = bridge;
        bridge = null;
        if (b != null) b.stop();
        if (c != null) {
            try { c.stopSsh(); } catch (Exception ignored) { }
        }
        NodeCore.stopKernel();
        snapshot = Collections.emptyList();
        vip = "";
        sshLine = "";
        stage = "未启动";
    }

    static JSONObject find(org.json.JSONArray items, String id) {
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null && item.optString("id").equals(id)) return item;
        }
        return null;
    }

    static String deviceHost() {
        String model = String.valueOf(Build.MODEL).toLowerCase().replaceAll("[^a-z0-9]+", "-");
        if (model.isEmpty()) model = "phone";
        return model;
    }

    /** 对端网关口：`20000 + 虚拟地址末段`，与桌面插件同口径。 */
    static int portOf(String vip) {
        try {
            return 20000 + Integer.parseInt(vip.split("\\.")[3]);
        } catch (Exception ignored) {
            return 0;
        }
    }
}
