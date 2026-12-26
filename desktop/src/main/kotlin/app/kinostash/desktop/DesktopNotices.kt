package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.Notice
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.desktop.ui.DesktopShortcuts
import app.kinostash.desktop.ui.Page
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.Window
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.imageio.ImageIO
import javax.swing.SwingUtilities

/**
 * Windows' own notifications, for when Kinostash is behind other windows or minimised. They come from an icon
 * next to the clock, which stays until you've come back to Kinostash; a click on either leads to what it's about.
 */
object DesktopNotices {
    /** Shows one and says when it's clicked; stands in for the taskbar in tests. */
    internal interface Taskbar { fun show(n: Notice, onClick: () -> Unit); fun clear() }

    internal var taskbar: Taskbar = object : Taskbar {
        private var icon: TrayIcon? = null
        private var click: () -> Unit = {}
        override fun show(n: Notice, onClick: () -> Unit) {
            if (!SystemTray.isSupported()) return
            click = onClick
            val i = icon ?: TrayIcon(DesktopNotices::class.java.classLoader.getResourceAsStream("icon.png").use(ImageIO::read), "Kinostash").apply {
                isImageAutoSize = true
                addActionListener { click() } // the notification itself, or a double click
                addMouseListener(object : MouseAdapter() { override fun mouseClicked(e: MouseEvent) { if (e.button == MouseEvent.BUTTON1) click() } })
                SystemTray.getSystemTray().add(this); icon = this
            }
            i.toolTip = "${n.title}\n${n.text}".take(120)
            i.displayMessage(n.title, n.text, TrayIcon.MessageType.NONE)
        }
        override fun clear() { icon?.let { SystemTray.getSystemTray().remove(it) }; icon = null }
    }
    /** One of Kinostash's windows is the one in use. */
    internal var looking: () -> Boolean = { Window.getWindows().any { it.isActive } }
    /** What's finished since you last looked, by show: told about together. */
    private val unseen = LinkedHashMap<String, List<DownloadItem>>()

    fun downloaded(item: DownloadItem) = onScreen {
        if (looking()) return@onScreen Core.platform.toast("Downloaded: ${item.title}")
        val all = (unseen[item.groupKey].orEmpty().filter { it.id != item.id } + item).also { unseen[item.groupKey] = it }
        show(Notice.downloaded(all))
    }

    /** (When you're looking, the new episodes are marked in the sidebar, and what you've been waiting for is said right there.) */
    fun tell(n: Notice) = onScreen { if (!looking()) show(n) else if (n.kind == Notice.Kind.AVAILABLE) app.kinostash.android.ui.TellMe.here(n) }

    private fun show(n: Notice) {
        runCatching {
            taskbar.show(n) {
                Opening.comeForward()
                val id = n.metaId
                if (n.kind == Notice.Kind.DOWNLOADED || n.kind == Notice.Kind.CHECKED || id == null) DesktopShortcuts.nav?.go(Page.Kind.DOWNLOADS) else DesktopShortcuts.nav?.openTitle(n.metaType ?: "series", id)
                seen()
            }
        }
    }

    /** You're back. */
    fun seen() = onScreen { unseen.clear(); runCatching { taskbar.clear() } }

    private fun onScreen(block: () -> Unit) { if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block) }
}
