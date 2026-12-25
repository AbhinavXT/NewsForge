package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.di.AppContainer

class StockCommands(private val app: AppContainer) {
    val handlers: Map<DeskCommand, DeskHandler> = emptyMap()
}
