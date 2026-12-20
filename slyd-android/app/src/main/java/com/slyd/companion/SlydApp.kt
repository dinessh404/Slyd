package com.slyd.companion

import android.app.Application

class SlydApp : Application() {
    lateinit var pairingStore: PairingStore
        private set
    lateinit var transport: SlydTransport
        private set

    @Volatile
    var isForegroundUiVisible: Boolean = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        pairingStore = PairingStore(applicationContext)
        transport = SlydTransport(applicationContext, pairingStore)
    }

    companion object {
        lateinit var instance: SlydApp
            private set
    }
}
