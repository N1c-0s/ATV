plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// L'interface est partagée avec la version Windows : on copie ../../web dans les assets.
val copyWeb by tasks.registering(Copy::class) {
    from(rootProject.file("../web"))
    into(layout.buildDirectory.dir("generated/webassets/web"))
}

android {
    namespace = "com.n1c0s.tvoila"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.n1c0s.tvoila"
        minSdk = 26
        targetSdk = 35
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    signingConfigs {
        create("release") {
            storeFile = file("moniptv.keystore")
            storePassword = "moniptv"
            keyAlias = "moniptv"
            keyPassword = "moniptv"
        }
    }

    buildFeatures { buildConfig = true }

    // Deux applications : « TVoilà » (téléphone, tablette) et « TVoilà TV » (Android TV, box, Fire TV)
    flavorDimensions += "device"
    productFlavors {
        create("phone") {
            dimension = "device"
            buildConfigField("boolean", "IS_TV", "false")
            buildConfigField("boolean", "IS_QUEST", "false")
            resValue("string", "app_name", "TVoilà")
        }
        create("tv") {
            dimension = "device"
            // même identifiant que la version téléphone : l'APK TV remplace (met à jour) TVoilà déjà installé sur la TV
            buildConfigField("boolean", "IS_TV", "true")
            buildConfigField("boolean", "IS_QUEST", "false")
            resValue("string", "app_name", "TVoilà TV")
        }
        create("quest") {
            dimension = "device"
            // Meta Quest (Horizon OS) : appli Android affichée dans une fenêtre dans le casque
            buildConfigField("boolean", "IS_TV", "false")
            buildConfigField("boolean", "IS_QUEST", "true")
            resValue("string", "app_name", "TVoilà")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/webassets"))

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

tasks.named("preBuild") { dependsOn(copyWeb) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    // Lecteur vidéo natif (HLS, TS, MP4, MKV, choix de la piste audio)
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")
    // Chromecast
    implementation("androidx.media3:media3-cast:1.5.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    // Décodage logiciel du son Dolby (AC3, E-AC3, DTS, TrueHD) quand le téléphone ne sait pas le faire
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
}
