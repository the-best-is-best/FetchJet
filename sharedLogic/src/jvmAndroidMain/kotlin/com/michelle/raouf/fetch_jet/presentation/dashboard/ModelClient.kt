package com.michelle.raouf.fetch_jet.presentation.dashboard

import io.ktor.client.HttpClient

internal actual fun modelClient(): HttpClient = HttpClient(io.ktor.client.engine.okhttp.OkHttp) {
    anonymousModelDefaults()
}
