package app.kinostash.android.data

import app.kinostash.android.Core

/** What happens after signing in or creating a Stremio account. */
object AccountSync {
    data class Result(val addonsAddedToAccount: Int, val addonsImported: Int, val libraryImported: Int, val libraryPushed: Int, val watchedSynced: Int = 0)

    suspend fun afterSignIn(): Result {
        val app = Core
        val account = app.account
        // 1. Make sure the account has the essentials (Cinemeta, Torrentio, OpenSubtitles) and the
        //    addons already installed here, so Stremio on other devices has them too.
        val defaults = AddonRepository.DEFAULT_ADDONS.mapNotNull { url ->
            runCatching { url to AddonClient.getJson(url) }.getOrNull()
        }
        val local = app.addons.rawEntries()
        val toAccount = (defaults + local).distinctBy { it.first }
        val added = runCatching { account.addToAccount(toAccount) }.getOrDefault(0)
        // 2. Use the account's addons here.
        val accountAddons = account.addons()
        // Addons belong to the device: with several people on it, one person's account adds its
        // addons rather than replacing everyone's.
        if (app.profiles.several) {
            val have = app.addons.rawEntries().map { it.first }.toSet()
            app.addons.replaceAll(app.addons.rawEntries() + accountAddons.filter { it.first !in have })
        } else app.addons.replaceAll(accountAddons)
        // A debrid service set up here stays set up (the account's Torrentio is the plain one).
        runCatching { Debrid.reapply() }
        // 3. Library both ways: import the account's titles, then push titles only saved here.
        val (remote, removed) = account.librarySnapshot()
        val imported = app.library.applyRemote(remote, removed)
        val remoteIds = remote.map { it.id }.toSet() + removed
        var pushed = 0
        for (item in app.library.items.value.filter { it.id !in remoteIds && !OwnLinks.isOwn(it.id) }) {
            if (runCatching { account.pushLibrary(item, removed = false) }.isSuccess) pushed++
        }
        // 4. Watched episodes and resume points, both ways.
        val watched = runCatching { app.watchSync.pull() }.getOrDefault(0)
        return Result(added, accountAddons.size, imported, pushed, watched)
    }
}
