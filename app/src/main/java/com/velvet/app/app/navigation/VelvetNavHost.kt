package com.velvet.app.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.velvet.app.feature.chat.ChatScreen
import com.velvet.app.feature.create.CreateCharacterScreen
import com.velvet.app.feature.group.GroupChatScreen
import com.velvet.app.feature.home.HomeScreen
import com.velvet.app.feature.memories.MemoriesScreen
import com.velvet.app.feature.modelmanager.ModelManagerScreen
import com.velvet.app.feature.onboarding.OnboardingScreen
import com.velvet.app.feature.onboarding.SplashScreen
import com.velvet.app.feature.profile.CharacterProfileScreen
import com.velvet.app.feature.settings.UserProfileScreen

object Routes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val MODELS = "models"
    const val USER_PROFILE = "user_profile"
    fun profile(id: String) = "profile/$id"
    fun chat(id: String, scenario: Int = -1) = "chat/$id?scenario=$scenario"
    fun memories(id: String) = "memories/$id"
    fun create(id: String = "new") = "create/$id"
}

@Composable
fun VelvetNavHost(openCharacter: String?, onCharacterOpened: () -> Unit) {
    val nav = rememberNavController()

    NavHost(navController = nav, startDestination = Routes.SPLASH) {
        composable(Routes.SPLASH) {
            SplashScreen(
                onReady = { onboarded ->
                    nav.navigate(if (onboarded) Routes.HOME else Routes.ONBOARDING) {
                        popUpTo(Routes.SPLASH) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.ONBOARDING) {
            OnboardingScreen(onFinished = {
                nav.navigate(Routes.HOME) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
            })
        }
        composable(Routes.HOME) {
            LaunchedEffect(openCharacter) {
                if (openCharacter != null) {
                    nav.navigate(Routes.chat(openCharacter))
                    onCharacterOpened()
                }
            }
            HomeScreen(
                onOpenCharacter = { nav.navigate(Routes.profile(it)) },
                onOpenChat = { nav.navigate(Routes.chat(it)) },
                onOpenModels = { nav.navigate(Routes.MODELS) },
                onOpenUserProfile = { nav.navigate(Routes.USER_PROFILE) },
                onCreateCharacter = { nav.navigate(Routes.create()) },
                onOpenGroup = { nav.navigate("group/$it") },
                onDataWiped = {
                    nav.navigate(Routes.ONBOARDING) { popUpTo(0) { inclusive = true } }
                },
            )
        }
        composable(
            "profile/{id}",
            arguments = listOf(navArgument("id") { type = NavType.StringType }),
        ) {
            CharacterProfileScreen(
                onBack = { nav.popBackStack() },
                onChat = { id, scenario -> nav.navigate(Routes.chat(id, scenario)) },
                onMemories = { nav.navigate(Routes.memories(it)) },
                onEdit = { nav.navigate(Routes.create(it)) },
            )
        }
        composable(
            "chat/{id}?scenario={scenario}",
            arguments = listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("scenario") { type = NavType.IntType; defaultValue = -1 },
            ),
        ) {
            ChatScreen(
                onBack = { nav.popBackStack() },
                onProfile = { nav.navigate(Routes.profile(it)) },
                onMemories = { nav.navigate(Routes.memories(it)) },
                onModels = { nav.navigate(Routes.MODELS) },
            )
        }
        composable("memories/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            MemoriesScreen(onBack = { nav.popBackStack() })
        }
        composable("create/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            CreateCharacterScreen(
                onBack = { nav.popBackStack(Routes.HOME, false) },
                onSaved = { id -> nav.navigate(Routes.profile(id)) { popUpTo(Routes.HOME) } },
            )
        }
        composable("group/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) {
            GroupChatScreen(onBack = { nav.popBackStack() })
        }
        composable(Routes.MODELS) { ModelManagerScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.USER_PROFILE) { UserProfileScreen(onBack = { nav.popBackStack() }) }
    }
}
