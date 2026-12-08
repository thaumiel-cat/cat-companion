plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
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
}
