package com.efira.app.modem.sec

/**
 * Packages known to keep the Shannon modem's AT channel to themselves while they run: a failed NV write says so when one
 * of them is running ([ShannonNv.interceptorRunning]).
 */
internal val atChannelSharers: List<String> = emptyList()
