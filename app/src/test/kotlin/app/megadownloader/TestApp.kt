package app.megadownloader

import app.megadownloader.testing.FakeMega

/** 진짜 MEGA 대신 테스트가 띄운 가짜 서버에 접속하는 앱. */
class TestApp : App() {
    override fun createContainer() = Container(this, endpoint = mega.endpoint)

    companion object {
        /** 앱의 컨테이너가 만들어지기 전에 정해야 한다. */
        lateinit var mega: FakeMega
    }
}
