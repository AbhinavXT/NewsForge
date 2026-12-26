package com.abhinavxt.newsforge.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Whether the phone has no network at all. */
fun offline(context: Context): Flow<Boolean> = callbackFlow {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    trySend(manager.activeNetwork == null)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { trySend(false) }
        override fun onLost(network: Network) { trySend(true) }
    }
    manager.registerDefaultNetworkCallback(callback)
    awaitClose { manager.unregisterNetworkCallback(callback) }
}.distinctUntilChanged()

/** Whether the network in use is not paid for by the byte. */
fun unmetered(context: Context): Boolean = context.getSystemService(ConnectivityManager::class.java).let { it.activeNetwork != null && !it.isActiveNetworkMetered }
