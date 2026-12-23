package app.kinostash.desktop

import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.COMUtils
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.WTypes
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/** What Windows knows about the cost of the connection: "metered" in its network settings, as a phone's hotspot often is by itself. */
internal object NetworkCost {
    private val LIST_MANAGER = Guid.CLSID("{DCB00C01-570F-4A9B-8D69-199FDBA5723B}")
    private val COST_MANAGER = Guid.IID("{DCB00008-570F-4A9B-8D69-199FDBA5723B}")
    /** Its answers that mean every gigabyte counts: a fixed plan, by the byte, over the limit, abroad. */
    private const val COUNTS = 0x2 or 0x4 or 0x10000 or 0x40000

    /** Asks Windows (not on the screen's thread); null when it doesn't say. */
    fun ask(): Int? {
        val ole = Ole32.INSTANCE
        val here = ole.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED)
        try {
            val ref = PointerByReference()
            if (COMUtils.FAILED(ole.CoCreateInstance(LIST_MANAGER, null, WTypes.CLSCTX_ALL, COST_MANAGER, ref))) return null
            val it = ref.value
            fun call(index: Int, vararg with: Any?) = Function.getFunction(it.getPointer(0).getPointer(index * Native.POINTER_SIZE.toLong())).invokeInt(arrayOf(it, *with))
            val cost = IntByReference()
            try { return if (call(3, cost, Pointer.NULL) == 0) cost.value else null } finally { call(2) } // GetCost, Release
        } finally { if (COMUtils.SUCCEEDED(here)) ole.CoUninitialize() }
    }

    fun counts(cost: Int?): Boolean = cost != null && cost and COUNTS != 0
}
