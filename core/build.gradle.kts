plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Java 17 bytecode, built by whatever JDK runs Gradle: Android Studio's bundled
// JetBrains Runtime, or the same JBR in CI. Matches the app module.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    implementation(libs.tomlj)
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    // Tests read the game content straight from the repo's assets/ folder.
    systemProperty("cc.assets", rootProject.file("assets").absolutePath)
    inputs.dir(rootProject.file("assets"))
    // `-PpreviewCats=tabby,calico` limits build/cat-preview.html to those cats.
    (findProperty("previewCats") as String?)?.let {
        systemProperty("cc.preview.cats", it)
        inputs.property("previewCats", it)
    }
}
