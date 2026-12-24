package app.megadownloader.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.megadownloader.BuildConfig
import app.megadownloader.R

@Composable
fun AboutScreen(model: MainViewModel) = Scaffold(
    topBar = { BackBar(stringResource(R.string.about_title), model::back) },
) { padding ->
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.about_text))
        Text(stringResource(R.string.about_unofficial))
        HorizontalDivider()
        Text(stringResource(R.string.about_libraries), style = MaterialTheme.typography.titleMedium)
        for ((name, license) in LIBRARIES) {
            Column {
                Text(name)
                Text(license, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(stringResource(R.string.about_unrar), style = MaterialTheme.typography.bodySmall)
    }
}

private const val APACHE = "Apache License 2.0"

private val LIBRARIES = listOf(
    "Kotlin, kotlinx.coroutines, kotlinx.serialization" to APACHE,
    "AndroidX, Jetpack Compose, Media3" to APACHE,
    "Material Icons" to APACHE,
    "OkHttp, Okio" to APACHE,
    "Apache Commons Compress, Codec, IO, Lang" to APACHE,
    "Zip4j" to APACHE,
    "XZ for Java" to "BSD Zero Clause License",
    "SLF4J" to "MIT License",
    "Junrar" to "UnRar License",
)
