import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// 서명 키는 저장소에 넣지 않는다. 만드는 법은 README에 있다.
val signing = rootProject.file("keystore.properties").takeIf { it.isFile }?.let { file ->
    Properties().apply { file.inputStream().use(::load) }
}

// 진짜 MEGA 대신 가짜 서버(:core:devServer)에 접속하는 시험용 앱을 만들 때만 준다.
//     ./gradlew :app:installDebug -PmegaEndpoint=http://10.0.2.2:8090
val fakeEndpoint: String? = providers.gradleProperty("megaEndpoint").orNull

android {
    namespace = "app.megadownloader"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.megadownloader"
        minSdk = 26
        // 35부터는 dataSync 서비스가 하루 6시간으로 제한되어 큰 파일을 끝까지 받지 못한다.
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "MEGA_ENDPOINT", "\"${fakeEndpoint ?: "https://g.api.mega.co.nz"}\"")
    }

    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("en", "ko")
    }

    sourceSets["main"].res.srcDir(if (fakeEndpoint == null) "src/official/res" else "src/fakeServer/res")

    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs["debug"]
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
        resources.excludes += listOf(
            "META-INF/{LICENSE,NOTICE,DEPENDENCIES}*",
            "META-INF/versions/9/OSGI-INF/**",
            "META-INF/versions/9/module-info.class",
            "META-INF/maven/**",
            "META-INF/*.version",
            "DebugProbesKt.bin",
            "kotlin/**.kotlin_builtins",
        )
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
        checkDependencies = true
        // 새 버전이 나왔다는 알림은 빌드 결과와 상관없다.
        disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.ExperimentalFoundationApi",
        )
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)

    testImplementation(testFixtures(project(":core")))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
