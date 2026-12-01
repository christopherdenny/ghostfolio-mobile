package org.applebush.portfolio

import android.app.Application
import org.applebush.portfolio.data.Store
import org.applebush.portfolio.work.RefreshWorker

class PortfolioApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (Store(this).config() != null) RefreshWorker.schedule(this)
    }
}
