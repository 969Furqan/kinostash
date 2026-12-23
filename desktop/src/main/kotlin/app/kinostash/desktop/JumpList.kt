package app.kinostash.desktop

import app.kinostash.android.data.GoOn
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A right click on Kinostash in Windows' taskbar (or on its tile in the Start menu): what you could go on watching.
 * Windows keeps the list, also while Kinostash is closed; choosing something starts it with [Opening.GO_ON].
 */
object JumpList {
    /** One line of it: what it says, and what Kinostash.exe is started with. */
    data class Line(val title: String, val argument: String)

    fun lines(list: List<GoOn>): List<Line> = list.map { g ->
        // A film's file or address you opened is opened by that again.
        val own = listOf("file:", "url:").firstOrNull { g.metaId.startsWith(it) }
        Line(listOfNotNull(g.name, g.number).joinToString(" · "), if (own != null) g.metaId.removePrefix(own) else Opening.GO_ON + g.link)
    }

    private var shown: List<Line>? = null
    // (Windows' objects belong to the thread that made them.)
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "jump-list").apply { isDaemon = true } }

    /** Shows [lines] for [exe], the program they start. False if Windows won't have them. [whose]: the list's own name, if it isn't this program's (tests). */
    @Synchronized
    fun show(lines: List<Line>, exe: String, whose: String? = null): Boolean {
        if (lines == shown) return true
        val ok = runCatching { thread.submit<Boolean> { write(lines, exe, whose) }.get(10, TimeUnit.SECONDS) }
        ok.exceptionOrNull()?.let { app.kinostash.android.data.ProblemLog.record("Taskbar", "The list on the taskbar couldn't be written", it) }
        if (ok.getOrDefault(false)) shown = lines
        return ok.getOrDefault(false)
    }

    private fun write(lines: List<Line>, exe: String, whose: String?): Boolean {
        Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED)
        val list = make(DESTINATION_LIST, I_DESTINATION_LIST)
        try {
            if (whose != null) list.does(3, WString(whose)) // SetAppID
            if (lines.isEmpty()) { list.call(10, whose?.let(::WString)); return true } // DeleteList
            val removed = list.gives { out -> list.does(4, IntByReference(), Guid.REFIID(I_ARRAY), out) } // BeginList
            // What you took off it by hand isn't put back (Windows would refuse the whole list), until there's something else to go on with in it.
            val off = removed.let { r -> try { arguments(r) } finally { r.free() } }
            val wanted = lines.filter { quoted(it.argument) !in off }
            val all = make(COLLECTION, I_COLLECTION)
            try {
                wanted.forEach { l -> link(l, exe).let { o -> try { all.does(5, o.at) } finally { o.free() } } } // AddObject
                if (wanted.isNotEmpty()) all.asks(I_ARRAY).let { a -> try { list.does(5, WString("Continue watching"), a.at) } finally { a.free() } } // AppendCategory
            } finally { all.free() }
            list.does(8) // CommitList
            return true
        } catch (e: Throwable) {
            list.call(11) // AbortList
            // (In Windows' settings, "Show recently opened items in Jump Lists" is off: that goes for this one, too.)
            if ((e as? Refused)?.code == ACCESS_DENIED) return true
            throw e
        } finally { list.free(); Ole32.INSTANCE.CoUninitialize() }
    }

    private fun quoted(s: String) = "\"${s.replace("\"", "")}\""

    /** A shortcut to [exe] that starts with [l]. */
    private fun link(l: Line, exe: String): Com {
        val link = make(SHELL_LINK, I_SHELL_LINK)
        link.does(20, WString(exe)) // SetPath
        link.does(11, WString(quoted(l.argument))) // SetArguments
        link.does(17, WString(exe), 0) // SetIconLocation
        link.does(7, WString(l.title)) // SetDescription: shown when the mouse rests on it
        val store = link.asks(I_PROPERTY_STORE)
        try {
            val text = Memory((l.title.length + 1) * 2L).apply { setWideString(0, l.title) }
            val value = Memory(24).apply { clear(); setShort(0, 31); setPointer(8, text) } // a PROPVARIANT with a text in it (VT_LPWSTR)
            val key = Memory(20).apply { write(0, Guid.GUID("{F29F85E0-4FF9-1068-AB91-08002B27B3D9}").apply { write() }.pointer.getByteArray(0, 16), 0, 16); setInt(16, 2) } // PKEY_Title
            store.does(6, key, value); store.does(7) // SetValue, Commit
        } finally { store.free() }
        return link
    }

    /** What the shortcuts in an array of them start their program with. */
    private fun arguments(array: Com): Set<String> {
        val n = IntByReference(); array.does(3, n) // GetCount
        return (0 until n.value).mapNotNull { i ->
            runCatching {
                val o = array.gives { out -> array.does(4, i, Guid.REFIID(I_SHELL_LINK), out) } // GetAt
                try { Memory(2 * 1024L).also { it.clear(); o.does(10, it, 1024) }.getWideString(0) } finally { o.free() } // GetArguments
            }.getOrNull()
        }.toSet()
    }

    // --- Windows' objects ----------------------------------------------------------------------------

    private class Refused(val code: Int, what: Int) : Exception("Windows said 0x%08X to %d".format(code, what))
    private const val ACCESS_DENIED = 0x80070005.toInt()

    /** One of Windows' objects: its functions are called by their place in its table. */
    private class Com(val at: Pointer) {
        fun call(place: Int, vararg args: Any?): Int =
            Function.getFunction(at.getPointer(0).getPointer(place.toLong() * Native.POINTER_SIZE), Function.ALT_CONVENTION).invokeInt(arrayOf(at, *args))
        fun does(place: Int, vararg args: Any?) { val r = call(place, *args); if (COMUtils.FAILED(r)) throw Refused(r, place) }
        fun gives(get: (PointerByReference) -> Unit): Com = PointerByReference().also(get).let { Com(it.value) }
        fun asks(id: Guid.IID): Com = gives { does(0, Guid.REFIID(id), it) } // QueryInterface
        fun free() { call(2) } // Release
    }

    private fun make(what: Guid.CLSID, id: Guid.IID): Com {
        val out = PointerByReference()
        val r = Ole32.INSTANCE.CoCreateInstance(what, null, WTypes.CLSCTX_INPROC_SERVER, id, out).toInt()
        if (COMUtils.FAILED(r)) throw Refused(r, -1)
        return Com(out.value)
    }

    private val DESTINATION_LIST = Guid.CLSID("{77F10CF0-3DB5-4966-B520-B7C54FD35ED6}")
    private val I_DESTINATION_LIST = Guid.IID("{6332DEBF-87B5-4670-90C0-5E57B408A49E}")
    private val COLLECTION = Guid.CLSID("{2D3468C1-36A7-43B6-AC24-D3F02FD9607A}")
    private val I_COLLECTION = Guid.IID("{5632B1A4-E38A-400A-928A-D4CD63230295}")
    private val I_ARRAY = Guid.IID("{92CA9DCD-5622-4BBA-A805-5E9F541BD8C9}")
    private val SHELL_LINK = Guid.CLSID("{00021401-0000-0000-C000-000000000046}")
    private val I_SHELL_LINK = Guid.IID("{000214F9-0000-0000-C000-000000000046}")
    private val I_PROPERTY_STORE = Guid.IID("{886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99}")
}
