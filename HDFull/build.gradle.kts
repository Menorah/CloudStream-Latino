version = 2

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
}

cloudstream {
    description = "Películas, series, anime y novelas de HDFull (hdfull.org). Requiere iniciar sesión con una cuenta gratuita desde Ajustes del complemento."
    authors = listOf("Menorah")
    status = 1
    tvTypes = listOf("Movie", "TvSeries", "Anime", "AnimeMovie")
    language = "es-419"
    iconUrl = "https://raw.githubusercontent.com/Menorah/CloudStream-Latino/main/assets/icons/hdfull.png"
}
