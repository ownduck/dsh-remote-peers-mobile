# dsh-remote-peers-mobile

手机端两件事：

- **节点**：EasyTier 内核入网（`名字@mobile` 出现在网格里），内嵌 sshd 与网关口，桌面可以 ssh/sftp/文件访问到这台手机。
- **壳**：把网格里某个节点的 DSH 页面装进 WebView——点一下就进那台电脑的会话界面。

## 用法

1. 首页「添加连接码」粘 `DSHG1-…`，存成一个网络（同一个码重复加会覆盖，不叠两份）。
2. 点网络进节点列表：节点从内核状态里实时读，去中心化，不预连。
3. 点某个节点：手机内核为它建一条本地转发 `127.0.0.1:22222 → 对端VIP:2000x`，用网络密钥派生的口令换页面 cookie，直接打开节点页。

## 结构

```
android/
  AndroidManifest.xml
  build.ps1                  手写 aapt2/d8 构建，不依赖 Gradle
  lib/arm64-v8a/*.so         EasyTier 内核（由 build.ps1 从本地 EasyTier 产物复制）
  src/com/easytier/jni/EasyTierJNI.java
  src/com/dsh/peers/
    MainActivity.java        网络列表（加码 / 改名 / 详情 / 删除）
    NetworkActivity.java     一个网络的节点列表
    ShellActivity.java       WebView 打开节点页
    NodeService.java         前台服务：入网 + sshd + 网关口，按选定节点配转发
    NodeCore.java            内核与 sshd 的胶水层（含 [[port_forward]] 生成）
    PeerList.java            从内核状态里解析节点
    NetworkStore.java        网络落盘（networks.json）
    ConnectionCode.java      连接码解析 + 网关口令派生
    SshRunner.java / PeerGateway.java
```

## 构建

```bat
build.bat
```

根目录 `build.bat` 是最短入口：优先用 `pwsh`，没有就退回 Windows PowerShell，转调 `android\build.ps1`，产物在 `android\out\remote-peers-mobile.apk`。也可以直接跑 PowerShell：

```powershell
cd android
pwsh -File build.ps1
```

前置：Android SDK 36 的 build-tools 与 platforms/android-36、Android Studio 的 jbr、Git 自带 `zip.exe`、本地 EasyTier 的 aarch64 产物（`libeasytier_ffi.so` / `libeasytier_android_jni.so`）。MINA sshd 的 4 个 jar 已随工程放在 `android\libs`。外部路径写在 `build.ps1` 顶部。

清掉构建产物（`android\out` 与 `android\lib\arm64-v8a\*.so`），源码、jar 与调试签名保留：

```bat
build-clean.bat
```

## 口径

| 东西 | 值 |
| --- | --- |
| 网关口 | `20000 + 虚拟地址末段` |
| sshd | `20300 + 虚拟地址末段` |
| 打开节点页的本地入口 | `127.0.0.1:22222` |
| 页面口令 | `HMAC-SHA256(网络密钥, "dsh-remote-peers/v1/gateway-token")` 的 base64url，与桌面插件同值，两端不交换 |

## 已知限制

- 切换节点要重配转发，会重启一次内核（约 2–3 秒重连）。JNI 目前没导出运行期改转发，后续可以补。
- 只做 arm64-v8a、`no_tun`（不建 VPN，不抢系统流量）。
