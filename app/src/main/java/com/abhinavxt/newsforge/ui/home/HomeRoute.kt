package com.abhinavxt.newsforge.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.ui.nav.Detail
import com.abhinavxt.newsforge.ui.nav.Tab

/** The first tab. */
@Composable
fun HomeRoute(
    onOpenSettings: () -> Unit,
    onOpenStock: (String) -> Unit,
    onOpenHoldings: () -> Unit,
    onOpenZerodha: () -> Unit,
    onOpenPaper: () -> Unit,
    onOpenIpo: (Int, String) -> Unit,
    onOpenIpos: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenScans: () -> Unit,
    onOpenChart: (String) -> Unit,
    onSignIn: () -> Unit,
    onOpenPin: (Detail) -> Unit,
    onOpenTab: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val app = (LocalContext.current.applicationContext as NewsForgeApp).container
    val factory = remember(app) { HomeViewModel.factory(app.homeRepository, app.homePreferences, app.namedLists.lists) }
    val model: HomeViewModel = viewModel(factory = factory)
    // Read from the stores themselves, so that a pinned list or scan is never briefly taken for deleted.
    val scans by app.scanPreferences.settings.collectAsStateWithLifecycle()
    val lists by app.namedLists.lists.collectAsStateWithLifecycle()
    HomeScreen(
        model,
        PinNames(scans, lists),
        HomeActions(
            openSettings = onOpenSettings,
            openStock = onOpenStock,
            openHoldings = onOpenHoldings,
            openZerodha = onOpenZerodha,
            openPaper = onOpenPaper,
            openIpo = onOpenIpo,
            openIpos = onOpenIpos,
            openCalendar = onOpenCalendar,
            openScans = onOpenScans,
            openChart = onOpenChart,
            openPin = onOpenPin,
            openTab = onOpenTab,
            signIn = onSignIn,
        ),
        modifier,
    )
}
