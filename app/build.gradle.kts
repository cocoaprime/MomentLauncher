plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.cocoaprime.moment"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.cocoaprime.moment.launcher"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        minSdk = 30
        targetSdk = 37
        versionCode = 88
        versionName = "0.21.3"
    }

    buildTypes {
        release {
            isDebuggable = false
        }
    }
    dependenciesInfo { includeInApk = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.savedstate)
}
