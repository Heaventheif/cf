package app.clipforge.feature.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.clipforge.feature.editor.EditorScreen
import app.clipforge.feature.export.ExportScreen
import androidx.navigation.compose.dialog
import app.clipforge.feature.home.HomeScreen
import app.clipforge.feature.relink.RelinkScreen
import app.clipforge.feature.settings.SettingsScreen

/**
 * Navigation graph: Home → Editor (projectId) → Export; Home → Settings. Editor opens Relink
 * first when the project has missing sources.
 */
@Composable
fun ClipForgeNavHost(deps: AppDependencies) {
    val navController = rememberNavController()
    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onOpenProject = { id -> navController.navigate("editor/$id") },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                deps = deps,
            )
        }
        composable(
            route = "editor/{projectId}",
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { backStack ->
            val projectId = backStack.arguments?.getString("projectId")
            EditorScreen(
                projectId = projectId,
                onBack = { navController.popBackStack() },
                onExport = { navController.navigate("export/$projectId") },
                onMissingMedia = { navController.navigate("relink/$projectId") },
                deps = deps,
            )
        }
        composable(
            route = "relink/{projectId}",
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { backStack ->
            val projectId = backStack.arguments?.getString("projectId")
            RelinkScreen(
                projectId = projectId ?: return@composable,
                onDone = { navController.popBackStack() },
                deps = deps,
            )
        }
        dialog(
            route = "export/{projectId}",
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
            dialogProperties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) { backStack ->
            val exportProjectId = backStack.arguments?.getString("projectId") ?: ""
            ExportScreen(
                projectId = exportProjectId,
                onBack = { navController.popBackStack() },
                deps = deps,
            )
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                deps = deps,
            )
        }
    }
}
