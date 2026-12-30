package com.gallery.app

import android.content.ContentUris
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.gallery.app.navigation.GalleryNavGraph
import com.gallery.app.navigation.Screen
import com.gallery.core.domain.model.ThemeMode
import com.gallery.core.domain.repository.MediaRepository
import com.gallery.core.domain.repository.SettingsRepository
import com.gallery.core.ui.theme.GalleryTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var mediaRepository: MediaRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialDestination = resolveStartDestination(intent)

        setContent {
            val themeMode by settingsRepository.themeMode.collectAsStateWithLifecycle(ThemeMode.SYSTEM)

            GalleryTheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    GalleryNavGraph(
                        navController = navController,
                        startDestination = initialDestination
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(Dispatchers.IO) {
            mediaRepository.reconcileFavoritesTwoWay(forceFullMerge = false)
        }
    }

    private fun resolveStartDestination(intent: Intent?): String {
        if (intent?.action != Intent.ACTION_VIEW) return Screen.Gallery.route
        val uri = intent.data ?: return Screen.Gallery.route
        val resolvedMime = intent.type?.takeIf { it.isNotBlank() && it != "*/*" }
            ?: try {
                contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
        val isVideo = resolvedMime?.startsWith("video/") == true ||
            uri.toString().lowercase().contains("/video/")

        val mediaStoreId = try {
            val path = uri.path.orEmpty()
            if (uri.authority == MediaStore.AUTHORITY &&
                (path.contains("/images/media/") || path.contains("/video/media/"))
            ) {
                ContentUris.parseId(uri)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }

        return if (mediaStoreId != null && mediaStoreId > 0L) {
            Screen.Viewer.createRoute(mediaStoreId, isVideo, -1L)
        } else {
            Screen.ExternalViewer.createRoute(uri.toString(), isVideo, resolvedMime)
        }
    }
}
