# dsh-remote-peers-mobile

手机端两件事：

- **节点**：EasyTier 内核入网（`名字@mobile` 出现在网格里），内嵌 sshd 与网关口，桌面可以 ssh/sftp/文件访问到这台手机。
- **壳**：把网格里某个节点的 DSH 页面装进 WebView——点一下就进那台电脑的会话界面。

## 用法

1. 首页「加入网络」二选一：粘贴/键入整段 `DSHG1-…` 连接码，或用摄像头扫对方网络页上的二维码（同一个码重复加会覆盖，不叠两份）。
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
    MainActivity.java        网络列表（加入：输入连接码 / 扫码、改名 / 详情 / 删除）
    ScanActivity.java        扫码页：CameraX 预览对焦 + ML Kit 端侧解码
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

主用 Gradle / AGP（源码仍在 `android/`，由 `app/build.gradle` 的 sourceSets 指回，无需移动文件）。

前置：JDK 17（AGP 不兼容本机更高版本 JDK）、Android SDK 36（build-tools 36.0.0、platforms/android-36）。`local.properties` 写 `sdk.dir`。

```bat
gradlew.bat assembleDebug
```

产物：`app\build\outputs\apk\debug\app-debug.apk`。本机构建需把 `JAVA_HOME` 指向 JDK 17：

```powershell
$env:JAVA_HOME="D:\java\jdk-17.0.7"; $env:PATH="$env:JAVA_HOME\bin;$env:PATH"
.\gradlew.bat assembleDebug
```

扫码依赖：CameraX 1.6.2（预览/方向/连续对焦）、ML Kit `barcode-scanning` 17.3.0（模型打包进 APK，不依赖 Google Play 服务）。

### Release 签名

`assembleRelease` 出正式签名包（无 debuggable），产物 `app\build\outputs\apk\release\app-release.apk`：

```powershell
.\gradlew.bat assembleRelease
```

签名材料在本机、不入库：`android\release.jks`（长期密钥）与 `android\keystore.properties`（口令/别名，已 gitignore）。换机器时需自备这两个文件，否则 release 回退为未签名。注意：自签名只去掉 debug 调试标记，侧载仍会被系统视为「未知来源」，要零提示需上架商店或企业分发。

### 旧手写构建（fallback）

`android\build.ps1` 是不依赖 Gradle 的 aapt2/d8 手写构建，仅作兜底，产物在 `android\out\remote-peers-mobile.apk`：

```powershell
cd android
pwsh -File build.ps1
```

清掉手写构建产物（`android\out` 与 `android\lib\arm64-v8a\*.so`），源码、jar 与调试签名保留：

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
