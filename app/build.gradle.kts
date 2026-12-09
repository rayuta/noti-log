import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    // 배포 전 패키지명을 바꾸려면 namespace / applicationId 와 소스 패키지를 함께 변경한다 (README 참고).
    namespace = "com.example.notificationlog"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.notificationlog"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    // CI 빌드마다 새 디버그 키가 생성되면 업데이트 설치가 "앱이 설치되지 않음"으로 실패한다.
    // 저장소에 고정한 디버그 키(표준 디버그 비밀번호)로 항상 같은 서명을 사용한다. 배포용 키가 아니다.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.generateKotlin", "true")
    // DB 스키마를 app/schemas 에 기록해 버전 간 마이그레이션을 검증할 수 있게 한다.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.paging.runtime)
    implementation(libs.androidx.paging.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    // 기기 내 AI 모델 실행 (MediaPipe LLM Inference). 모델 파일(.task)은 사용자가 직접 넣는다.
    implementation(libs.mediapipe.tasks.genai)

    testImplementation(libs.junit)
    // 단위 테스트에서 XLSX 읽기(XmlPullParser)를 실행하기 위한 구현체 (기기에는 내장되어 있음)
    testImplementation(libs.kxml2)
    // 단위 테스트에서 AI 응답(JSON) 해석을 실행하기 위한 org.json 구현체 (기기에는 내장되어 있음)
    testImplementation(libs.org.json)
}
