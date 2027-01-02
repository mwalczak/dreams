package com.mwalczak.dreams.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.SelfImprovement
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater
import kotlin.reflect.KClass
import kotlinx.serialization.Serializable

// Every screen has its route here; a new module adds its own.
@Serializable object TodayRoute
@Serializable object JournalRoute
@Serializable object AtlasRoute
@Serializable object MeRoute
@Serializable data class DreamRoute(val id: String)
/** A new dream, or changing the one with [id]. */
@Serializable data class DreamFormRoute(val id: String? = null, val day: String? = null, val kind: EntryKind = EntryKind.Dream)
@Serializable data class ElementRoute(val id: String)
@Serializable data class EmotionRoute(val name: String)
@Serializable data class ModuleRoute(val module: Module)
@Serializable object SettingsRoute
@Serializable object ChatsRoute
@Serializable object ProposedDreamsRoute

private class Tab(val route: Any, val type: KClass<*>, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab(TodayRoute, TodayRoute::class, "Dziś", Icons.Outlined.WbTwilight),
    Tab(JournalRoute, JournalRoute::class, "Dziennik", Icons.Outlined.AutoStories),
    Tab(AtlasRoute, AtlasRoute::class, "Atlas", Icons.Outlined.Hub),
    Tab(MeRoute, MeRoute::class, "Ja", Icons.Outlined.SelfImprovement),
)

@Composable
fun Root(store: JournalStore, sync: Sync, settings: Settings, updater: Updater, news: News, updateNotice: UpdateNotice, nav: NavHostController = rememberNavController()) {
    val journal by store.journal.collectAsStateWithLifecycle()
    val synced by sync.state.collectAsStateWithLifecycle()
    val entry by nav.currentBackStackEntryAsState()
    val tab = TABS.find { entry?.destination?.hasRoute(it.type) == true }
    AskForNotices(updater, updateNotice)
    UpdatedDialog(news)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        // Only on the four main screens: the others need the room.
        bottomBar = {
            if (tab != null) Column {
                UpdateBanner(updater)
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    TABS.forEach { one ->
                        NavigationBarItem(
                            one == tab,
                            { nav.navigate(one.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } },
                            { Icon(one.icon, null) }, label = { Text(one.label) },
                            colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.primaryContainer, selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer, selectedTextColor = MaterialTheme.colorScheme.onSurface),
                        )
                    }
                }
            }
        },
    ) { inner ->
        // Reading takes a moment; an empty journal must not be shown in the meantime.
        val all = journal ?: return@Scaffold Box(Modifier.fillMaxSize())
        fun open(id: String) = nav.navigate(DreamRoute(id))
        NavHost(nav, TodayRoute, Modifier.padding(inner).consumeWindowInsets(inner)) {
            composable<TodayRoute> { TodayScreen(all, store, synced.proposed, { nav.navigate(ProposedDreamsRoute) }, { nav.navigate(DreamFormRoute(kind = it)) }, ::open) }
            composable<JournalRoute> { JournalScreen(all, { nav.navigate(DreamFormRoute(day = it?.toString())) }, ::open) }
            composable<AtlasRoute> { AtlasScreen(all, { nav.navigate(ElementRoute(it)) }, { nav.navigate(EmotionRoute(it)) }, ::open) }
            composable<MeRoute> { MeScreen({ nav.navigate(ModuleRoute(it)) }, { nav.navigate(SettingsRoute) }) }
            composable<DreamRoute> {
                DreamScreen(it.toRoute<DreamRoute>().id, all, store, nav::popBackStack, { id -> nav.navigate(DreamFormRoute(id)) }, ::open, { id -> nav.navigate(ElementRoute(id)) }, { name -> nav.navigate(EmotionRoute(name)) })
            }
            composable<DreamFormRoute> { here ->
                val route = here.toRoute<DreamFormRoute>()
                DreamForm(route, all, store, nav::popBackStack) { id ->
                    nav.popBackStack()
                    if (route.id == null) open(id)
                }
            }
            composable<ElementRoute> { ElementScreen(it.toRoute<ElementRoute>().id, all, store, nav::popBackStack, ::open) }
            composable<EmotionRoute> { EmotionScreen(it.toRoute<EmotionRoute>().name, all, nav::popBackStack, ::open) }
            composable<ModuleRoute> { ModuleScreen(it.toRoute<ModuleRoute>().module, nav::popBackStack) }
            composable<SettingsRoute> { SettingsScreen(settings, sync, updater, news, updateNotice, { nav.navigate(ChatsRoute) }, nav::popBackStack) }
            composable<ChatsRoute> { ChatsScreen(sync, nav::popBackStack) }
            composable<ProposedDreamsRoute> { ProposedDreamsScreen(sync, nav::popBackStack, ::open) }
        }
    }
}
