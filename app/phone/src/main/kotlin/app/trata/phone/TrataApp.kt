package app.trata.phone

import android.app.Application

class TrataApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
    }
}

val android.content.Context.graph: Graph get() = (applicationContext as TrataApp).graph
