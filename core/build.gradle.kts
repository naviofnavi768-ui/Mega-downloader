import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    `java-test-fixtures`
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_1_8
        // minSdk 26에서 쓸 수 없는 Java 9+ API가 섞이면 컴파일 단계에서 걸러낸다.
        freeCompilerArgs.add("-Xjdk-release=1.8")
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp)
    implementation(libs.junrar)
    implementation(libs.zip4j)
    implementation(libs.commons.compress)
    implementation(libs.xz)

    testFixturesImplementation(libs.okhttp.mockwebserver)
    testFixturesImplementation(libs.zip4j)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

tasks.register<JavaExec>("devServer") {
    group = "verification"
    description = "앱을 시험할 수 있는 가짜 MEGA 서버를 띄운다."
    classpath = sourceSets.testFixtures.get().runtimeClasspath
    mainClass = "app.megadownloader.testing.DevServerKt"
    environment("LC_ALL", "C.UTF-8")
    jvmArgs("-Dstdout.encoding=UTF-8")
}

tasks.test {
    useJUnit()
    // 로캘이 ASCII인 컨테이너에서도 한글 파일 이름을 시험할 수 있게 한다.
    environment("LC_ALL", "C.UTF-8")
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
