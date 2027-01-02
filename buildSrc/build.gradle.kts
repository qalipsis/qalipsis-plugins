plugins {
    `kotlin-dsl`
}

gradlePlugin {
    plugins {
        register("qalipsis-build") {
            id = "io.qalipsis.build"
            implementationClass = "io.qalipsis.gradle.build.QalipsisBuildPlugin"
        }
    }
}

repositories {
    mavenLocal()
    mavenCentral()
    gradlePluginPortal()
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10")
    implementation("org.jetbrains.kotlin:kotlin-allopen:2.4.10")
    implementation("com.google.devtools.ksp:symbol-processing-gradle-plugin:2.3.16")
    implementation("io.aeris-consulting:catadioptre-gradle-plugin:1.0.0")
    implementation("org.jreleaser:jreleaser-gradle-plugin:1.27.0")
    implementation("com.github.jk1:gradle-license-report:3.1.6")
    implementation("com.palantir.gradle.gitversion:gradle-git-version:5.2.0")
    implementation("org.apache.maven:maven-artifact:3.9.6")
    implementation("com.gradleup.shadow:shadow-gradle-plugin:8.3.8")
    implementation("org.graalvm.buildtools:native-gradle-plugin:1.1.21")

    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
}

tasks.test {
    useJUnitPlatform()
}
