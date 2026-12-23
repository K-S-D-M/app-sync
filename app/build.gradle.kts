import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ktlint)
}

// 只有当本次构建命令里包含 Release 任务时才强制要求签名环境变量；
// 本地 ./gradlew assembleDebug 不受影响。
val buildingRelease = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }

android {
    namespace = "com.lh.appsync"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lh.appsync"
        minSdk = 26
        targetSdk = 35
        versionCode = 27
        versionName = "1.8.0"
        // 只打 64 位 ARM：现代安卓机全支持，可剔除 conscrypt 等库多余的 x86/x86_64/armeabi-v7a
        // 原生库，APK 从约 11MB 降到约 5MB；第三方依赖的 so 也统一受此过滤约束
        ndk { abiFilters += listOf("arm64-v8a") }
        // 发行渠道开关：默认（GitHub 版）保留应用内自更新下载；F-Droid 构建时传
        // -Pfdroid 禁用自更新（商店政策：不得绕过商店自行下载更新），只提示。
        // 用属性而非 flavor，避免改变现有 CI 任务名与 APK 输出路径。
        buildConfigField("boolean", "SELF_UPDATE", if (project.hasProperty("fdroid")) "false" else "true")
    }

    signingConfigs {
        create("release") {
            val storePath = System.getenv("KEYSTORE_FILE")
            if (!storePath.isNullOrBlank() && File(storePath).exists()) {
                storeFile = File(storePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // 开启 R8 混淆压缩 + 资源压缩：release APK 从 22MB+ 明显瘦身
            isMinifyEnabled = true
            isShrinkResources = true
            val rel = signingConfigs.getByName("release")
            if (rel.storeFile != null) {
                signingConfig = rel
            } else if (buildingRelease) {
                // 不再静默回退 debug 签名：避免本地打出的“release 包”签名和 CI 不一致导致覆盖安装失败
                throw GradleException(
                    "打 release 包需要环境变量 KEYSTORE_FILE / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD；" +
                        "本地调试请用 assembleDebug。"
                )
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/LICENSE.md",
                "META-INF/LICENSE-notice.md",
                "META-INF/LICENSE",
                "META-INF/NOTICE.md",
                "META-INF/NOTICE",
                "META-INF/DEPENDENCIES"
            )
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    debugImplementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.datastore.preferences)
    // QR 扫码（CameraX + ZXing 解码）
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.zxing.core)
    // TLS1.3 exportKeyingMaterial 需要 Conscrypt
    implementation(libs.conscrypt.android)
    implementation(libs.kotlinx.coroutines.android)

    // ADB client (no adb binary required)
    implementation(libs.dadb)

    // 单元测试（纯 JVM：差异对比 / 失败归类 / 配对码解析 / SPAKE2 / 证书生成）
    testImplementation(libs.junit)
}

ktlint {
    android.set(true)
    ignoreFailures.set(false)
    reporters {
        reporter(org.jlleitschuh.gradle.ktlint.reporter.ReporterType.PLAIN)
    }
    filter {
        exclude { it.file.path.contains("/build/") }
    }
}
