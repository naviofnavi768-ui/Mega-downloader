package app.megadownloader

import android.app.Application
import android.content.Context
import app.megadownloader.service.Notifications

open class App : Application() {
    /** 알림 하나를 처리하려고 깨어났을 때까지 저장된 목록을 읽지는 않도록 처음 쓸 때 만든다. */
    val container: Container by lazy(::createContainer)

    protected open fun createContainer() = Container(this)

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}

val Context.container: Container get() = (applicationContext as App).container
