package com.abhinavxt.newsforge.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.abhinavxt.newsforge.NewsForgeApp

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
    modifier: Modifier = Modifier,
) {
    val app = (LocalContext.current.applicationContext as NewsForgeApp).container
    val factory = remember(app) { HomeViewModel.factory(app.homeRepository, app.homePreferences, app.namedLists.lists) }
    val model: HomeViewModel = viewModel(factory = factory)
    HomeScreen(
        model,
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
            signIn = onSignIn,
        ),
        modifier,
    )
}
