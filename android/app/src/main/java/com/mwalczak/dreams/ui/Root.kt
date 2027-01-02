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
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.mwalczak.dreams.data.EntryKind
import com.mwalczak.dreams.data.JournalStore
import com.mwalczak.dreams.data.ProposalSort
import com.mwalczak.dreams.data.Settings
import com.mwalczak.dreams.data.Sync
import com.mwalczak.dreams.inbox.InboxNotice
import com.mwalczak.dreams.update.News
import com.mwalczak.dreams.update.UpdateNotice
import com.mwalczak.dreams.update.Updater
import java.time.YearMonth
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
@Serializable data class MonthRoute(val month: String)
@Serializable object RitualsRoute
@Serializable data class RitualRoute(val id: String)
/** A new one, or changing the one with [id]; the same below. */
@Serializable data class RitualFormRoute(val id: String? = null)
@Serializable object SynchronicitiesRoute
@Serializable data class SynchronicityRoute(val id: String)
@Serializable data class SynchronicityFormRoute(val id: String? = null)
@Serializable object InsightsRoute
@Serializable data class InsightRoute(val id: String)
@Serializable data class InsightFormRoute(val id: String? = null)
@Serializable object ChatsRoute
/** With only proposals of this [sort] at first, or all. */
@Serializable data class InboxRoute(val sort: String? = null)

private class Tab(val route: Any, val type: KClass<*>, val label: String, val icon: ImageVector)

private val TABS = listOf(
    Tab(TodayRoute, TodayRoute::class, "Dziś", Icons.Outlined.WbTwilight),
    Tab(JournalRoute, JournalRoute::class, "Dziennik", Icons.Outlined.AutoStories),
    Tab(AtlasRoute, AtlasRoute::class, "Atlas", Icons.Outlined.Hub),
    Tab(MeRoute, MeRoute::class, "Ja", Icons.Outlined.SelfImprovement),
)

/** How many proposals wait, on the icon that leads to them. */
@Composable
private fun WithCount(n: Int, icon: @Composable () -> Unit) = BadgedBox({
    if (n > 0) Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
        Text(if (n > 99) "99+" else "$n", Modifier.semantics { contentDescription = "Do akceptacji: ${proposals(n)}" })
    }
}) { icon() }

@Composable
fun Root(store: JournalStore, sync: Sync, settings: Settings, updater: Updater, news: News, updateNotice: UpdateNotice, inboxNotice: InboxNotice, openInbox: Boolean, onInboxOpened: () -> Unit) {
    val nav = rememberNavController()
    val journal by store.journal.collectAsStateWithLifecycle()
    val synced by sync.state.collectAsStateWithLifecycle()
    val entry by nav.currentBackStackEntryAsState()
    val tab = TABS.find { entry?.destination?.hasRoute(it.type) == true }
    val counts = journal?.let { countedBySort(it, synced.proposed) }.orEmpty()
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
                            { if (one.route == TodayRoute) WithCount(counts.values.sum()) { Icon(one.icon, null) } else Icon(one.icon, null) }, label = { Text(one.label) },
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
        fun openRitual(id: String) = nav.navigate(RitualRoute(id))
        fun openSynchronicity(id: String) = nav.navigate(SynchronicityRoute(id))
        fun openInsight(id: String) = nav.navigate(InsightRoute(id))
        fun openMonth(month: YearMonth) = nav.navigate(MonthRoute(month.toString()))
        fun openElement(id: String) = nav.navigate(ElementRoute(id))
        NavHost(nav, TodayRoute, Modifier.padding(inner).consumeWindowInsets(inner)) {
            composable<TodayRoute> { TodayScreen(all, store, counts, { nav.navigate(InboxRoute()) }, { nav.navigate(DreamFormRoute(kind = it)) }, ::open) }
            composable<JournalRoute> { JournalScreen(all, { nav.navigate(DreamFormRoute(day = it?.toString())) }, ::openMonth, ::open) }
            composable<AtlasRoute> { AtlasScreen(all, store, { nav.navigate(InboxRoute(ProposalSort.Atlas.name)) }, { nav.navigate(ElementRoute(it)) }, { nav.navigate(EmotionRoute(it)) }, ::open) }
            composable<MeRoute> { MeScreen({
                nav.navigate(when (it) { Module.Intentions -> RitualsRoute; Module.Synchronicities -> SynchronicitiesRoute; Module.Insights -> InsightsRoute; else -> ModuleRoute(it) })
            }, { nav.navigate(SettingsRoute) }) }
            composable<DreamRoute> {
                DreamScreen(it.toRoute<DreamRoute>().id, all, store, nav::popBackStack, { id -> nav.navigate(DreamFormRoute(id)) }, ::open, { id -> nav.navigate(ElementRoute(id)) }, { name -> nav.navigate(EmotionRoute(name)) }, ::openRitual, ::openSynchronicity, ::openInsight)
            }
            composable<MonthRoute> { MonthScreen(YearMonth.parse(it.toRoute<MonthRoute>().month), all, store, nav::popBackStack) }
            composable<RitualsRoute> { RitualsScreen(all, nav::popBackStack, { nav.navigate(RitualFormRoute()) }, ::openRitual) }
            composable<RitualRoute> {
                val id = it.toRoute<RitualRoute>().id
                RitualScreen(id, all, store, nav::popBackStack, { nav.navigate(RitualFormRoute(id)) }, ::open, ::openElement, ::openSynchronicity)
            }
            composable<RitualFormRoute> { here ->
                val old = here.toRoute<RitualFormRoute>().id
                RitualForm(old, all, store, nav::popBackStack) { nav.popBackStack(); if (old == null) openRitual(it) }
            }
            composable<SynchronicitiesRoute> { SynchronicitiesScreen(all, nav::popBackStack, { nav.navigate(SynchronicityFormRoute()) }, ::openSynchronicity) }
            composable<SynchronicityRoute> {
                val id = it.toRoute<SynchronicityRoute>().id
                SynchronicityScreen(id, all, store, nav::popBackStack, { nav.navigate(SynchronicityFormRoute(id)) }, ::open, ::openElement, ::openRitual)
            }
            composable<SynchronicityFormRoute> { here ->
                val old = here.toRoute<SynchronicityFormRoute>().id
                SynchronicityForm(old, all, store, nav::popBackStack) { nav.popBackStack(); if (old == null) openSynchronicity(it) }
            }
            composable<InsightsRoute> { InsightsScreen(all, store, nav::popBackStack, { nav.navigate(InsightFormRoute(it)) }, ::openInsight) }
            composable<InsightRoute> {
                val id = it.toRoute<InsightRoute>().id
                InsightScreen(id, all, store, nav::popBackStack, { nav.navigate(InsightFormRoute(id)) }, ::open)
            }
            composable<InsightFormRoute> { here ->
                val old = here.toRoute<InsightFormRoute>().id
                InsightForm(old, all, store, nav::popBackStack) { nav.popBackStack(); if (old == null) openInsight(it) }
            }
            composable<DreamFormRoute> { here ->
                val route = here.toRoute<DreamFormRoute>()
                DreamForm(route, all, store, nav::popBackStack) { id ->
                    nav.popBackStack()
                    if (route.id == null) open(id)
                }
            }
            composable<ElementRoute> {
                val id = it.toRoute<ElementRoute>().id
                ElementScreen(id, all, store, nav::popBackStack, ::open, ::openElement, ::openRitual, ::openSynchronicity, ::openInsight)
            }
            composable<EmotionRoute> { EmotionScreen(it.toRoute<EmotionRoute>().name, all, nav::popBackStack, ::open) }
            composable<ModuleRoute> { ModuleScreen(it.toRoute<ModuleRoute>().module, nav::popBackStack) }
            composable<SettingsRoute> { SettingsScreen(settings, sync, updater, news, updateNotice, inboxNotice, { nav.navigate(ChatsRoute) }, nav::popBackStack) }
            composable<ChatsRoute> { ChatsScreen(sync, nav::popBackStack) }
            composable<InboxRoute> { here -> InboxScreen(here.toRoute<InboxRoute>().sort?.let(ProposalSort::valueOf), all, store, sync, inboxNotice, nav::popBackStack, ::open, ::openInsight, { nav.navigate(InsightFormRoute(it)) }, ::openMonth, ::openElement) }
        }
        LaunchedEffect(openInbox) {
            if (openInbox) {
                // What was open, maybe half written, stays under it.
                nav.navigate(InboxRoute()) { launchSingleTop = true }
                onInboxOpened()
            }
        }
    }
}
