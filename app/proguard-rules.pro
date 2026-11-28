# Rust 侧用 FindClass/GetStaticMethodID 按名字找 NativeBridge 的 native 方法，
# R8 改名字或裁掉就全废，必须整类保住。
-keep class ru.yourok.m3u8rs.NativeBridge { *; }
-keepclasseswithmembernames class * { native <methods>; }

# Compose / miuix 自带 consumer rules，这里只兜底注解与序列化告警。
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.**
