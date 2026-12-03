# release R8 规则。
#
# 只裁剪、不混淆：混淆只再省约 150 KB，但会让按类名的外部依赖（反射、dump、日志、
# 将来可能恢复的 JNI）更难排查。保留原类名收益/风险比更好。
-dontobfuscate
# 应用内的反射只命中平台类（android.os.SystemProperties、BluetoothDevice.disconnect），
# 没有按字符串反射应用自己的类，因此不需要为它们保留成员名。
#
# 未来若恢复 v2 协议核 .so，必须保留 JNI 方法名：静态 JNI 绑定依赖
# Java_io_github_shaonialife_cardeck_protocol_NativeBridge_* 的符号名。
-keepclasseswithmembernames class * {
    native <methods>;
}

# Bouncy Castle 仅通过轻量 API 使用，未走 Provider/反射注册；未引用算法由 R8 裁剪。
-dontwarn org.bouncycastle.**
