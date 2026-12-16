package com.easytier.jni;

/** 上游 easytier-android-jni 的 Java 镜像：导出符号固定是 Java_com_easytier_jni_EasyTierJNI_*，包名不能改。 */
public class EasyTierJNI {
    public static native int setTunFd(String instName, int fd);
    public static native int parseConfig(String toml);
    public static native int runNetworkInstance(String toml);
    public static native int retainNetworkInstance(String[] instNames);
    public static native String collectNetworkInfos(int level);
    public static native String getLastError();
    /** 进程内通用管理 RPC：serviceName/methodName 定位方法，payloadJson 传 protobuf JSON，返回 JSON。 */
    public static native String callJsonRpc(String serviceName, String methodName, String domainName, String payloadJson);
}
