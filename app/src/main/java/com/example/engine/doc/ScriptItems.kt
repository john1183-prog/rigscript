package com.example.engine.doc

import com.example.engine.MarkerPrePass
import com.example.engine.ScriptMarkers

/**
 * Reading a script one item at a time (V3, C2, L2.0). A field change inside one event or one overlay layer needs only that item
 * read again, not the whole script: the typed lists keep every other item as the very same object, so a script of 10,000 layers
 * changes in about a millisecond instead of reading all 10,000 again.
 *
 * The one thing that ties an item to the rest of the script is the marker pre-pass (WP3.3): a text in a time field is a reference
 * to a named beat of the script's `markers`, resolved (or the item dropped, with a warning) before decoding. So an item whose time
 * field is text is never read alone, and neither is a script whose marker table the pre-pass would clean: the caller then reads the
 * whole section, which runs the pre-pass and gives every error message.
 *
 * Shared by the app's codec and the local harness's twin, so both answer the same way.
 */
object ScriptItems {

    /** The lists of the script section that are read item by item, with the time fields of their items (the pre-pass's own lists). */
    val LISTS: Map<String, List<String>> = mapOf(
        "events" to MarkerPrePass.EVENT_FIELDS,
        "overlayLayers" to MarkerPrePass.LAYER_FIELDS
    )

    /** True when [tree] (one item of [list]) can be read without the rest of the script: an object whose time fields are not text. */
    fun readableAlone(list: String, tree: J): Boolean {
        val fields = LISTS[list] ?: return false
        val o = tree as? J.Obj ?: return false
        for (f in fields) if (o.members[f] is J.Str) return false
        return true
    }

    /** True when the pre-pass would leave this marker table as it is (a usable name, a finite number, not before the start). */
    fun markersClean(markers: Map<String, Float>): Boolean =
        markers.all { (name, seconds) -> ScriptMarkers.isValidName(name) && seconds.isFinite() && seconds >= 0f }

    /** [items] with the entries of [replace] (index to item) swapped in: a new list, every other item the very same object. */
    fun <T> swap(items: List<T>, replace: Map<Int, T>): List<T> {
        val out = ArrayList<T>(items)
        for ((i, v) in replace) out[i] = v
        return out
    }
}
