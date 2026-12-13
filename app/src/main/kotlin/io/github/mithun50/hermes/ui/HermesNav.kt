package io.github.mithun50.hermes.ui

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.ui.NavDisplay
import io.github.mithun50.hermes.HermesApp
import io.github.mithun50.hermes.ui.chat.ChatScreen
import io.github.mithun50.hermes.ui.home.HomeScreen
import io.github.mithun50.hermes.ui.sessions.SessionsScreen
import io.github.mithun50.hermes.ui.logs.LogsScreen
import io.github.mithun50.hermes.ui.manage.ManageScreen
import io.github.mithun50.hermes.ui.memory.MemoryScreen
import io.github.mithun50.hermes.ui.model.ModelSetupScreen
import io.github.mithun50.hermes.ui.phone.PhoneToolsScreen
import io.github.mithun50.hermes.ui.settings.SettingsScreen
import io.github.mithun50.hermes.ui.setup.SetupScreen
import io.github.mithun50.hermes.ui.terminal.TerminalScreen
import io.github.mithun50.hermes.ui.wizard.SetupSteps
import io.github.mithun50.hermes.ui.wizard.WizardScreen

sealed interface Route : NavKey {
    data object Setup : Route
    data object Home : Route
    data object Terminal : Route
    data object Logs : Route
    data object Settings : Route
    data object Sessions : Route
    data class Chat(val sessionId: String?, val prefill: String? = null) : Route
    data object ModelSetup : Route
    data object FullSetup : Route
    data object PhoneTools : Route
    data object Manage : Route
    data object Memory : Route
    data object Servers : Route
    data object Messaging : Route
    data object Usage : Route
}

@Composable
fun HermesNav(
    app: HermesApp,
    shared: String? = null,
    onShareConsumed: () -> Unit = {},
    openSession: String? = null,
    onOpenConsumed: () -> Unit = {},
) {
    val start: Route = if (app.runtime.bootstrapper.isInstalled()) Route.Home else Route.Setup
    val backStack = remember { mutableStateListOf<NavKey>(start) }
    fun go(r: Route) = backStack.add(r)
    fun back() { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }

    // Notification tap opens that chat (unless it's already on top).
    androidx.compose.runtime.LaunchedEffect(openSession) {
        if (openSession != null && app.runtime.bootstrapper.isInstalled()) {
            when (openSession) {
                io.github.mithun50.hermes.MainActivity.TARGET_NEW_CHAT -> backStack.add(Route.Chat(null))
                io.github.mithun50.hermes.MainActivity.TARGET_CHATS -> if (backStack.lastOrNull() != Route.Sessions) backStack.add(Route.Sessions)
                else -> if ((backStack.lastOrNull() as? Route.Chat)?.sessionId != openSession) backStack.add(Route.Chat(openSession))
            }
            onOpenConsumed()
        }
    }

    // Shared text opens a fresh chat with it pre-filled (Hermes must be installed).
    androidx.compose.runtime.LaunchedEffect(shared) {
        if (shared != null && app.runtime.bootstrapper.isInstalled()) {
            backStack.add(Route.Chat(null, prefill = shared))
            onShareConsumed()
        }
    }

    val forward = slideInHorizontally(tween(300)) { it / 3 } + fadeIn(tween(300)) togetherWith
        slideOutHorizontally(tween(300)) { -it / 6 } + fadeOut(tween(200))
    val backward = slideInHorizontally(tween(300)) { -it / 6 } + fadeIn(tween(300)) togetherWith
        slideOutHorizontally(tween(300)) { it / 3 } + fadeOut(tween(200))
    // Leaving a screen must close its keyboard. Compose fields do this themselves, but the
    // terminal is a classic View whose IME stays up after navigating away, so hide it here.
    val rootView = androidx.compose.ui.platform.LocalView.current
    val top = backStack.lastOrNull()
    androidx.compose.runtime.LaunchedEffect(top) {
        val imm = rootView.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(rootView.windowToken, 0)
        rootView.findFocus()?.clearFocus()
    }
    NavDisplay(
        backStack = backStack,
        onBack = { back() },
        transitionSpec = { forward },
        popTransitionSpec = { backward },
        predictivePopTransitionSpec = { backward },
        entryProvider = entryProvider {
            entry<Route.Setup> {
                SetupScreen(app, onDone = {
                    backStack.clear()
                    backStack.add(Route.Home)
                    backStack.add(Route.ModelSetup) // straight on to connecting a model
                })
            }
            entry<Route.Home> {
                HomeScreen(
                    app,
                    onTerminal = { go(Route.Terminal) },
                    onLogs = { go(Route.Logs) },
                    onSettings = { go(Route.Settings) },
                    onChats = { go(Route.Sessions) },
                    onModelSetup = { go(Route.ModelSetup) },
                    onFullSetup = { go(Route.FullSetup) },
                    onPhoneTools = { go(Route.PhoneTools) },
                    onManage = { go(Route.Manage) },
                    onMemory = { go(Route.Memory) },
                    onMessaging = { go(Route.Messaging) },
                )
            }
            entry<Route.ModelSetup> {
                ModelSetupScreen(
                    app,
                    onDone = {
                        back()
                        go(Route.Chat(null))
                    },
                    onBack = ::back,
                    onTerminal = { go(Route.Terminal) },
                    onCustomize = {
                        back()
                        go(Route.FullSetup)
                    },
                )
            }
            entry<Route.PhoneTools> { PhoneToolsScreen(app, onBack = ::back) }
            entry<Route.Manage> { ManageScreen(app, onBack = ::back) }
            entry<Route.Memory> { MemoryScreen(app, onBack = ::back) }
            entry<Route.Usage> { io.github.mithun50.hermes.ui.usage.UsageScreen(app, onBack = ::back) }
            entry<Route.Messaging> { io.github.mithun50.hermes.ui.messaging.MessagingScreen(app, onBack = ::back) }
            entry<Route.Servers> { io.github.mithun50.hermes.servers.ServersScreen(app, onBack = ::back) }
            entry<Route.FullSetup> {
                WizardScreen(app, "Set up Hermes", SetupSteps.full, onDone = ::back, onBack = ::back)
            }
            entry<Route.Sessions> {
                SessionsScreen(app, onOpen = { go(Route.Chat(it)) }, onNew = { go(Route.Chat(null)) }, onBack = ::back)
            }
            entry<Route.Chat> { r -> ChatScreen(app, r.sessionId, onBack = ::back, onModelSetup = { go(Route.ModelSetup) }, prefill = r.prefill) }
            entry<Route.Terminal> { TerminalScreen(app, onBack = ::back) }
            entry<Route.Logs> { LogsScreen(app, onBack = ::back) }
            entry<Route.Settings> {
                SettingsScreen(app, onBack = ::back, onModelSetup = { go(Route.ModelSetup) }, onFullSetup = { go(Route.FullSetup) }, onPhoneTools = { go(Route.PhoneTools) }, onServers = { go(Route.Servers) }, onUsage = { go(Route.Usage) }, onReinstall = {
                    backStack.clear()
                    backStack.add(Route.Setup)
                })
            }
        },
    )
}
