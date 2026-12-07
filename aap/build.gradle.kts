// AAP（Android Auto Projection）协议核，phone 侧。
//
// 来源：AARE v1.6.0（https://github.com/prototux/AARE），GPL-3.0-or-later。
// **原样搬入，未改一个字节**——18 个 Kotlin 源文件 + 275 个 protobuf 生成类。
// 纯 JVM，零 Android 依赖，独立 module 不进 app 的 spotless/lint 范围。
//
// GPL 合规：主仓已由维护者拍板接受 GPL-3.0 引入（见 docs/current/LEGAL-NOTES.md §5.1）。
// 引入时同步更新根 LICENSE 与 NOTICE；本 module 源码头部保留上游版权。
//
// protobuf 用预生成的 Java 类（随源码入库）而不是 proto 插件 + protoc：
//   1. 避免在构建链里引入 protoc 下载（国内网络不稳定，AARE 上游已踩过）；
//   2. protobuf-java 4.36.2 与生成代码版本必须精确匹配，写死在这里。
plugins {
    id("java-library")
    id("org.jetbrains.kotlin.jvm")
}

// 说明：上游 AARE 源码有 4 处从根包出发的完全限定引用（aap_protobuf.xxx）。
// 本仓 Kotlin 固定 2.0.21（AGP 8.7.3 约束），其编译器解析不了这类根包引用；
// 已在 AapSession.kt 里把这 4 处改成 import 短名（逻辑零变化），其余源码逐字节未动。

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    // 与生成类版本严格一致（4.36.2 protoc 生成）。
    api("com.google.protobuf:protobuf-javalite:4.36.2")

    testImplementation("junit:junit:4.13.2")
}
