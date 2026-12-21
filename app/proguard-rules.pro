# 保留 dadb（ADB 客户端）全部类，避免 R8 裁掉反射/内部调用的成员
-keep class dadb.** { *; }
-dontwarn kotlinx.coroutines.**

# Conscrypt 里引用了旧版 Android / 可选平台的类，运行时不会走到，R8 忽略即可
-dontwarn com.android.org.conscrypt.**
-dontwarn org.apache.harmony.xnet.provider.jsse.**
-dontwarn org.conscrypt.**

# dadb 的 POM 把 junit-platform-native 作为 runtime 依赖传递进来（仅测试用），
# 以及 JDK 的 ToolProvider 在 Android 上不存在，忽略缺失引用
-dontwarn org.junit.**
-dontwarn org.opentest4j.**
-dontwarn java.util.spi.ToolProvider