# 保留 dnsjava 的 DNS 记录注册表（Record.newRecord 经类型映射反射实例化记录子类）
-keep class org.xbill.DNS.** { *; }
-dontwarn org.xbill.DNS.**

# dnsjava 经 slf4j-api 记日志，但不带日志实现：运行时 slf4j 用 NOP 兜底即可，
# R8 这里只报缺 org.slf4j.impl.StaticLoggerBinder 一个类，忽略它。
-dontwarn org.slf4j.**

# 保留 Xray Go-Mobile 绑定与 hev-socks5-tunnel JNI 符号
-keep class libv2ray.** { *; }
-keep interface libv2ray.** { *; }
-keep class go.** { *; }
-keep class com.wgtunnel.hevtunnel.** { *; }
-dontwarn go.**
-dontwarn libv2ray.**

# 保留 MMKV 多进程存储 JNI 符号
-keep class com.tencent.mmkv.** { *; }
-dontwarn com.tencent.mmkv.**

# 保留 Gson 序列化模型字段、泛型签名与枚举
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class com.iproxy.app.data.model.** { *; }
-keepclassmembers enum com.iproxy.app.data.model.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keep class com.iproxy.app.data.local.AppStorage$BackupPayload { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers class * extends com.google.gson.reflect.TypeToken { *; }
-keep class boxgo.** { *; }
-keep class io.nekohasekai.libbox.** { *; }

# eDEX globe WebView bridge
-keep class com.iproxy.app.ui.edex.EdexGlobeBridge { *; }
-keepclassmembers class com.iproxy.app.ui.edex.EdexGlobeBridge {
    @android.webkit.JavascriptInterface <methods>;
}
