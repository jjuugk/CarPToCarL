import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/**
 * 版本号约定：`MAJOR.MINOR.PATCH`（语义化版本）。
 *
 * `versionCode` 由 `versionName` **推导**而不是手填两处——两者不同步是更新失效的
 * 经典原因（系统只看 versionCode，填小了用户装不上新包，且不会有任何提示）。
 * 0.x 为实验阶段；**1.0.0 起为正式版**（1.0.0 → versionCode 10000，仍大于 0.2.19 的 219）。
 * 发布前只需改这一行。
 *
 * **号码禁用规则（用户 2026-11-14 明确要求，长期有效）**：版本号里不得出现
 * **连续两个 4**——`44` / `444` / `4.4` / `4.44` 这一类一律跳过。判定方式是把点去掉后
 * 找 `44` 子串：`1.2.44` → `1244` 命中（跳过，发 `1.2.45`），`1.4.4` → `144` 同样命中。
 * 单个 `4` 不违规（`1.2.43` / `1.2.45` 都合法）。
 *
 * 下面那段 `require` 就是这条规则的执行者：撞号时**构建立刻失败**，而不是等到
 * 发完版才发现号码犯忌。
 */
val appVersionName = "1.3.22"
require(!appVersionName.replace(".", "").contains("44")) {
    // 前面留一段 ASCII 前缀：Gradle 控制台按 GBK 输出时中文会成乱码，前缀至少能被人认出来。
    "[version] $appVersionName contains repeated 4 (44/444/4.4/4.44) —— " +
        "版本号里不得出现连续两个 4，换下一个号码，例如 1.2.44 → 1.2.45。" +
        "规则见本文件上方注释与 README「十一、版本历史」。"
}
val appVersionCode =
    appVersionName
        .split(".")
        .let { (major, minor, patch) -> major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt() }

/**
 * 发布签名配置：从仓库外的 `keystore.properties` 读取（已在 .gitignore 排除）。
 * 文件缺失时 release 退回 **debug 签名**——这样 fork 者与 CI 无需私钥也能
 * `assembleRelease` 出可安装的包；正式发布务必配置真实签名。
 *
 * 密钥泄露 = 任何人可签发你的更新，因此 keystore 与密码**绝不入库**。
 */
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps =
    Properties().apply {
        if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
    }
val hasReleaseKeystore = keystoreProps.getProperty("storeFile") != null

android {
    namespace = "io.github.shaonialife.carptocar"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.shaonialife.carptocar"
        minSdk = 31
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "io.github.shaonialife.carptocar.aap.AaVideoInstrumentation"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // release 开启 R8 代码/资源裁剪：1.3.1 包体从 13.9 MB 降到约 2.0 MB。
            // 只裁剪不混淆（见 proguard-rules.pro），保留类名以避开反射/JNI 风险。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName(if (hasReleaseKeystore) "release" else "debug")
        }
        debug {
            proguardFiles("proguard-aa-video-debug.pro")
            // **debug 与正式包共存**（2026-11-26 用户要求，长期有效）：debug 包用独立
            // 包名 `…carptocar.debug`，可与 release / 主分支包同时装在一台手机上对比测试，
            // 互不覆盖、互不影响数据。桌面图标名加「Dev」后缀以便区分。
            //
            // 代价：debug 包是「另一个应用」，权限（通知使用权、所有文件访问、电池不优化、
            // 蓝牙授权）需要在它自己身上重新授予；两个包同时运行会抢同一个车机，
            // 联调时先把另一个停掉。
            //
            // 2026-12-02：debug 也沿用 release 的 R8 规则（只裁剪不混淆），
            // 包体从 15MB 降到约 3.7MB。保留 debuggable + 独立包名，装车对比不覆盖正式包。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            resValue("string", "app_name", "CarPToCarL Dev")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources {
            // Bouncy Castle 的 Provider/X509/Picnic 资源表在本项目里没有任何引用路径；
            // 只用到了轻量 crypto API（X25519/Ed25519/AES/ChaCha20/HKDF/SHA-512）。
            // 这几张表在未裁剪时约占 1.17 MB，且 R8 不会裁剪 Java resources。
            excludes += "org/bouncycastle/pqc/crypto/picnic/*.properties"
            excludes += "org/bouncycastle/x509/CertPathReviewerMessages*.properties"
        }
    }

    lint {
        // 新代码引入 lint 问题（error 级）直接使构建失败；存量问题在基线文件中豁免。
        //  ./gradlew :app:lintDebug          —— 检查（pre-commit 钩子提交前自动执行）
        //  ./gradlew :app:updateLintBaseline —— 修复问题后重建基线（有意豁免时）
        abortOnError = true
        baseline = file("lint-baseline.xml")
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // AirPlay 配对密码学：X25519/Ed25519/ChaCha20-Poly1305/HKDF-SHA512
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    // [OPPO] Shizuku：以 shell 身份读本机蓝牙 MAC（Android 11+ 普通应用拿不到的字段）。
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Android Auto 协议核（AARE v1.6.0，GPL-3.0，纯 JVM）：默认不参与 CarPlay 链路。
    // 只在用户选 AA 协议时才实例化；ABI/R8 见 proguard-rules.pro。
    implementation(project(":aap"))

    testImplementation("junit:junit:4.13.2")
}
