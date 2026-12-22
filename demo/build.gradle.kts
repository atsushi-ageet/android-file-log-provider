plugins {
    id("com.android.application")
}

android {
    namespace = "com.ageet.filelogprovider.demo"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ageet.filelogprovider.demo"
        minSdk = 16
        targetSdk = 33
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.4.2")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("com.google.android.material:material:1.6.1")
    implementation("com.jakewharton.timber:timber:4.7.1")
    implementation(project(":provider"))
}
