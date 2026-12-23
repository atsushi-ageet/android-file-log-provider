import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("com.android.library")
    `maven-publish`
    signing
}

val commonCompileSdkVersion: Int by project
val commonMinSdkVersion: Int by project

android {
    namespace = "com.ageet.filelogprovider.directboot"
    compileSdk = commonCompileSdkVersion

    defaultConfig {
        minSdk = commonMinSdkVersion

        consumerProguardFiles("consumer-rules.pro")
        aarMetadata {
            // AGP 9 uses compileSdk by default, which forces apps to use the same or a higher compileSdk
            minCompileSdk = 1
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        buildConfig = false
        resValues = false
    }
    publishing {
        singleVariant("release") {
            withSourcesJar()
            withJavadocJar()
        }
    }
}

kotlin {
    // Keeps the library usable from apps that are compiled with Kotlin 2.0
    coreLibrariesVersion = "2.0.21"
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_0)
        apiVersion.set(KotlinVersion.KOTLIN_2_0)
    }
}

dependencies {
    api(project(":provider"))
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                pom {
                    name.set("File Log Provider for Direct Boot")
                    description.set("file log library for android(direct boot)")
                    url.set("https://github.com/atsushi-ageet/android-file-log-provider")
                    licenses {
                        license {
                            name.set("The Apache License, Version 2.0")
                            url.set("http://www.apache.org/licenses/LICENSE-2.0.txt")
                        }
                    }
                    developers {
                        developer {
                            id.set("atsushi")
                            name.set("Atsushi Yamauchi")
                        }
                    }
                    scm {
                        connection.set("scm:git:git://github.com/atsushi-ageet/android-file-log-provider.git")
                        developerConnection.set("scm:git:ssh:git@github.com:atsushi-ageet/android-file-log-provider.git")
                        url.set("https://github.com/atsushi-ageet/android-file-log-provider/tree/master")
                    }
                }
            }
        }
        repositories {
            maven {
                name = "sonatype"
                val releasesRepoUrl = "https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/"
                val snapshotsRepoUrl = "https://central.sonatype.com/repository/maven-snapshots/"
                url = uri(if (version.toString().endsWith("SNAPSHOT")) snapshotsRepoUrl else releasesRepoUrl)
                logger.quiet("sonatype: $url")
                credentials {
                    username = project.properties["sonatype.user"].toString()
                    password = project.properties["sonatype.password"].toString()
                }
            }
        }
    }
    signing {
        findProperty("signingKey")?.let { useInMemoryPgpKeys(it.toString(), findProperty("signingPassword")?.toString()) }
        sign(publishing.publications["release"])
    }
}
