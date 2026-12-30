package com.jarvis.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.jarvis.app.ui.theme.JarvisTheme

/**
 * Root composable. States are passed as providers so reading them happens inside the screen that shows them,
 * and only that screen recomposes when they change.
 */
@Composable
fun JarvisApp(
    home: () -> HomeUiState,
    settings: () -> SettingsUiState,
    library: () -> LibraryUiState,
    micLevel: () -> Float,
    actions: JarvisActions
) {
    JarvisTheme {
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }
        Crossfade(targetState = screen, label = "screen") { current ->
            when (current) {
                Screen.HOME -> HomeScreen(
                    state = home(), micLevel = micLevel, actions = actions,
                    onOpenSettings = { screen = Screen.SETTINGS }, onOpenLibrary = { screen = Screen.LIBRARY }
                )
                Screen.SETTINGS -> SettingsScreen(settings(), actions) { screen = Screen.HOME }
                Screen.LIBRARY -> LibraryScreen(library(), actions) { screen = Screen.HOME }
            }
        }
    }
}
