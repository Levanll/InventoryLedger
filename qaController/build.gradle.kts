plugins {
    id("com.android.application")
}
android {
    namespace = "cn.levanll.qa.recoverycontroller"
    compileSdk = 34
    defaultConfig {
        applicationId = "cn.levanll.qa.recoverycontroller"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
