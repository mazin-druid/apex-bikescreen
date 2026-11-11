package dev.bikescreen

/** The main phone's apps as the bike phone knows them, plus what goes in the dock. Pure Kotlin. */
class AppCatalog(private val maxRecents: Int = 2) {
    data class App(val pkg: String, val label: String)

    var apps: Map<String, App> = emptyMap()
        private set
    val pins = LinkedHashSet<String>()
    val recents = ArrayDeque<String>()

    private val staging = LinkedHashMap<String, App>()
    private var stagingTotal = -1

    /** Feed one list entry. Returns true when a complete new list has replaced the old one. */
    fun receive(e: AppMessages.Entry): Boolean {
        if (e.total <= 0) return false
        if (e.index == 0 || e.total != stagingTotal) {
            staging.clear()
            stagingTotal = e.total
        }
        staging[e.pkg] = App(e.pkg, e.label)
        if (staging.size < e.total) return false
        apps = LinkedHashMap(staging)
        staging.clear()
        stagingTotal = -1
        pins.retainAll(apps.keys)
        recents.retainAll { it in apps }
        return true
    }

    /** Restore a cached list. */
    fun load(list: List<App>) {
        apps = list.associateBy { it.pkg }
    }

    /** Returns true if the app is now pinned. */
    fun togglePin(pkg: String): Boolean {
        if (pins.remove(pkg)) return false
        pins.add(pkg)
        return true
    }

    fun opened(pkg: String) {
        recents.remove(pkg)
        recents.addFirst(pkg)
        while (recents.size > 10) recents.removeLast()
    }

    /** Pinned apps first, then the most recent unpinned ones. */
    fun dock(): List<App> =
        pins.mapNotNull { apps[it] } + recents.filter { it !in pins }.mapNotNull { apps[it] }.take(maxRecents)

    fun sorted(): List<App> = apps.values.sortedBy { it.label.lowercase() }
}
