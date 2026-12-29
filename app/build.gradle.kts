android {
    namespace = "ru.snt.meter"
    compileSdk = 35 // оставьте ваше значение

    defaultConfig {
        // ... ваши настройки
    }

    // ВОТ ЭТИ ДВА БЛОКА — ПРИВОДИМ К 17:
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        // ... ваши настройки
    }
}
