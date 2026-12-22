plugins {
    `java-platform`
    id("qalipsis-publication")
}

group = "io.qalipsis"
description = "Bill of materials for QALIPSIS scenario development"

repositories {
    mavenLocal()
    if (version.toString().endsWith("-SNAPSHOT")) {
        maven {
            name = "QALIPSIS OSS Snapshots"
            url = uri("https://maven.qalipsis.com/repository/oss-snapshots")
            content {
                includeGroup("io.qalipsis")
                includeGroup("io.qalipsis.plugin")
            }
        }
    }
    mavenCentral()
}

publishing {
    publications {
        create<MavenPublication>("qalipsisPlatform") {
            pom {
                name.set(project.name)
                description.set(project.description)

                if (rootProject.version.toString().endsWith("-SNAPSHOT")) {
                    withXml {
                        asNode().appendNode("distributionManagement").appendNode("repository").apply {
                            appendNode("id", "qalipsis-oss-snapshots")
                            appendNode("name", "QALIPSIS OSS Snapshots")
                            appendNode("url", "https://maven.qalipsis.com/repository/oss-snapshots")
                        }
                    }
                }
                url.set("https://qalipsis.io")
                licenses {
                    license {
                        name.set("Apache License, Version 2.0 (Apache-2.0)")
                        url.set("https://opensource.org/license/apache-2-0")
                    }
                }
                developers {
                    developer {
                        id.set("ericjesse")
                        name.set("Eric Jessé")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/qalipsis/qalipsis-plugins.git")
                    url.set("https://github.com/qalipsis/qalipsis-plugins.git/")
                }
            }

            from(components["javaPlatform"])
        }
    }
}

val ossVersion: String? by project

javaPlatform {
    allowDependencies()
}

dependencies {
    // Core modules.
    api(platform("io.qalipsis:qalipsis-dev-platform:$ossVersion"))
    api("io.qalipsis:qalipsis-api-dsl:$ossVersion")

    constraints {
        // API modules.
        api("io.qalipsis:qalipsis-api-processors:$ossVersion")
        api("io.qalipsis:qalipsis-api-common:$ossVersion")
        api("io.qalipsis:qalipsis-api-scenario-descriptor:$ossVersion")
        api("io.qalipsis:qalipsis-api-dev:$ossVersion")
        api("io.qalipsis:qalipsis-api-dsl:$ossVersion")
        api("io.qalipsis:qalipsis-test:$ossVersion")

        // Core modules.
        api("io.qalipsis:qalipsis-runtime:$ossVersion")
        api("io.qalipsis:qalipsis-head:$ossVersion")
        api("io.qalipsis:qalipsis-webapp:${ossVersion}")
        api("io.qalipsis:qalipsis-factory:$ossVersion")

        // Plugins.
        api(project(":qalipsis-plugin-cassandra"))
        api(project(":qalipsis-plugin-elasticsearch"))
        api(project(":qalipsis-plugin-graphite"))
        api(project(":qalipsis-plugin-http"))
        api(project(":qalipsis-plugin-influxdb"))
        api(project(":qalipsis-plugin-jackson"))
        api(project(":qalipsis-plugin-jakarta-ee-messaging"))
        api(project(":qalipsis-plugin-jms"))
        api(project(":qalipsis-plugin-kafka"))
        api(project(":qalipsis-plugin-mail"))
        api(project(":qalipsis-plugin-mongodb"))
        api(project(":qalipsis-plugin-netty"))
        api(project(":qalipsis-plugin-r2dbc-jasync"))
        api(project(":qalipsis-plugin-rabbitmq"))
        api(project(":qalipsis-plugin-redis-lettuce"))
        api(project(":qalipsis-plugin-slack"))
        api(project(":qalipsis-plugin-sql"))
        api(project(":qalipsis-plugin-timescaledb"))
    }
}
