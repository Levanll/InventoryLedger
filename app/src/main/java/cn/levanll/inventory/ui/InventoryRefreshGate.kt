package cn.levanll.inventory.ui

/** Main-dispatcher confined: snapshot inputs and publish only the most recent request. */
internal class InventoryRefreshGate {
    class Request(val keyword: String, val categoryId: Long?)

    private var latest: Request? = null

    fun begin(keyword: String, categoryId: Long?): Request =
        Request(keyword, categoryId).also { latest = it }

    fun publishIfCurrent(request: Request, publish: () -> Unit) {
        if (latest === request) publish()
    }
}
