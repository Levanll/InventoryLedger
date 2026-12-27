plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

// Original-package release candidates are deliberately unsigned. The local owner-controlled
// signing step is separate from Gradle and must verify the exact final APK.
// Never read keystore configuration or place signing credentials in AGP outputs.

android {
    namespace = "cn.levanll.inventory"
    compileSdk = 34

    defaultConfig {
        // Original package, for normal same-signer in-place updates.
        applicationId = "cn.levanll.inventory"
        minSdk = 24
        targetSdk = 34
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 10
        versionName = "1.4.4"

        vectorDrawables { useSupportLibrary = true }
    }

    buildTypes {
        release {
            // 开启 R8 代码压缩与混淆，包体可显著下降
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = null
            isDebuggable = false
        }
        debug {
            // 调试版保留不变，便于开发时直接安装
            applicationIdSuffix = ""
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Preserve upstream dependency notices instead of dropping them.
            merges += setOf("/META-INF/LICENSE", "/META-INF/LICENSE.txt",
                "/META-INF/NOTICE", "/META-INF/NOTICE.txt", "/META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Inactive original updater HTTP transport; exact audited Apache classic
    // dependency versions, no provider/codec fallback or logging backend.
    implementation("org.apache.httpcomponents.client5:httpclient5:5.6.6") {
        version { strictly("5.6.6") }
    }
    implementation("org.apache.httpcomponents.core5:httpcore5:5.4.4") {
        version { strictly("5.4.4") }
    }
    implementation("org.apache.httpcomponents.core5:httpcore5-h2:5.4.4") {
        version { strictly("5.4.4") }
    }
    implementation("org.slf4j:slf4j-api:1.7.36") {
        version { strictly("1.7.36") }
    }
    runtimeOnly("org.slf4j:slf4j-nop:1.7.36") {
        version { strictly("1.7.36") }
    }
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.06.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")

    val roomVersion = "2.6.1"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // 扫码：只依赖 ZXing core（纯 Java 实现），预览与解码由 CameraX 自建。
    // 不引入 zxing-android-embedded —— 它自带一个 Activity 与旧版 Camera API，
    // 与本项目的 Compose 全屏扫码页重复，且会额外引入 appcompat 依赖。
    implementation("com.google.zxing:core:3.5.3")
    // CameraX 自建预览 + 解码
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
