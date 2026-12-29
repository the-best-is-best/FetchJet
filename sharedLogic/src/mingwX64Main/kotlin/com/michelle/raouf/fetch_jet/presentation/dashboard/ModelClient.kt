package com.michelle.raouf.fetch_jet.presentation.dashboard

import io.ktor.client.HttpClient

internal actual fun modelClient(): HttpClient = HttpClient(com.michelle.raouf.fetch_jet.platform.desktop.DesktopOs.httpEngine) {
    anonymousModelDefaults()
}
