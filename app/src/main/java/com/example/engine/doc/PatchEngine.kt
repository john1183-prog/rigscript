package com.example.engine.doc

import java.util.IdentityHashMap

/** Decides, before an operation runs, whether it is allowed at all (the script adapter, the document's sections). A sentence, or null. */
fun interface PathPolicy {
    fun check(op: Op): String?
}

/**
 * How a change is applied.
 * [strict] RFC 6902 to the letter. Without it two leniencies stay: `replace` of a member that is not there sets it (an author that
 * reads the lean text cannot see the fields left out at their default), and `add` into a parent that is null creates the list or
 * object.
 * [history] the change is an undo or a redo: removing what is already gone is not an error.
 * [startChars] the compact size of the document before (see [DocJson.chars]); it enables the document size cap.
 * [merge] the operations came from a merge object (only changes the wording of messages).
 */
data class ApplyOptions(
    val policy: PathPolicy? = null,
    val strict: Boolean = false,
    val history: Boolean = false,
    val caps: PatchCaps = PatchCaps.DEFAULT,
    val startChars: Long? = null,
    val merge: Boolean = false
)

/**
 * What a successful change did. [forward] is what really happened as plain `add`, `remove` and `replace` operations with numeric
 * indexes (a `move` or a merge shows up as its parts), and [inverse] undoes it: applying [inverse] to [root] gives the original tree.
 * [charsDelta] is the change in compact size, exact. [changed] is false when the result equals the original.
 */
class Applied(val root: J, val forward: List<Op>, val inverse: List<Op>, val charsDelta: Long, val changed: Boolean)

sealed class PatchResult {
    class Ok(val applied: Applied) : PatchResult()
    class Refused(val errors: List<String>) : PatchResult()
}

/**
 * Applies operations to an immutable [J] tree (V3, L1.2). Atomic: the original is never touched, and a failing operation discards the
 * whole attempt. Cheap: containers along a changed path are copied once and then changed in place for the rest of the patch, every
 * other subtree is shared with the original, so the cost follows the changed paths, not the size of the document.
 */
object PatchEngine {

    fun apply(root: J, change: Change, options: ApplyOptions = ApplyOptions()): PatchResult = when (change) {
        is Change.Ops -> apply(root, change.ops, options)
        is Change.Merge -> apply(root, MergePatch.ops(root, change.patch), options.copy(merge = true))
    }

    fun apply(root: J, ops: List<Op>, options: ApplyOptions = ApplyOptions()): PatchResult {
        if (root !is J.Obj && root !is J.Arr) return PatchResult.Refused(listOf("the document is not an object or a list"))
        if (ops.size > options.caps.maxOps) {
            return PatchResult.Refused(listOf("the change has ${ops.size} ops, at most ${options.caps.maxOps} are accepted (the limit MAX_OPS)"))
        }
        val txn = Txn(root, options)
        ops.forEachIndexed { n, op ->
            val err = txn.run(op)
            if (err != null) {
                val where = if (options.merge) "merge patch (${op.kind.wire} ${op.pathText})" else "op ${n + 1} (${op.kind.wire} ${op.pathText})"
                return PatchResult.Refused(listOf("$where: $err"))
            }
        }
        val start = options.startChars
        if (start != null && start + txn.delta > options.caps.maxDocChars) {
            return PatchResult.Refused(listOf(
                "the document would be ${start + txn.delta} characters, over the limit of ${options.caps.maxDocChars} (the limit MAX_DOC_CHARS)"
            ))
        }
        val result = txn.root
        return PatchResult.Ok(Applied(result, txn.forward, txn.inverse.asReversed().toList(), txn.delta, !DocJson.equal(root, result)))
    }

    // ---------------------------------------------------------------------------------------------------------- one attempt

    private class Txn(original: J, private val o: ApplyOptions) {
        /** The containers this attempt created; only these are ever changed in place. */
        private val owned = IdentityHashMap<J, Boolean>()
        var root: J = own(original)
        val forward = ArrayList<Op>()
        val inverse = ArrayList<Op>()
        var delta = 0L

        private fun own(n: J): J = when (n) {
            is J.Obj -> J.Obj(LinkedHashMap(n.members)).also { owned[it] = true }
            is J.Arr -> J.Arr(ArrayList(n.items)).also { owned[it] = true }
            else -> n
        }

        private fun isOwned(n: J) = owned.containsKey(n)

        /**
         * A value read from the working tree to be written somewhere else (move, copy) must not stay changeable in place: it would
         * then be one object in two places (or inside itself). Owned containers form the top of the tree, so the walk stops at the
         * first shared one.
         */
        private fun release(n: J) {
            when (n) {
                is J.Obj -> if (owned.remove(n) != null) for (v in n.members.values) release(v)
                is J.Arr -> if (owned.remove(n) != null) for (v in n.items) release(v)
                else -> {}
            }
        }

        @Suppress("UNCHECKED_CAST")
        private fun members(c: J.Obj) = c.members as LinkedHashMap<String, J>

        @Suppress("UNCHECKED_CAST")
        private fun items(c: J.Arr) = c.items as ArrayList<J>

        private fun join(what: String, seg: String) = if (what.isEmpty()) seg else "$what/$seg"
        private fun show(what: String) = if (what.isEmpty()) "the document" else what

        private fun index(seg: String, size: Int, allowEnd: Boolean, what: String): Pair<Int?, String?> {
            if (seg.isEmpty() || !seg.all { it.isDigit() }) return null to "\"$seg\" is not an index into ${show(what)}"
            val n = seg.toIntOrNull() ?: return null to "index $seg is out of range (${show(what)} has $size items)"
            val max = if (allowEnd) size else size - 1
            return if (n in 0..max) n to null else null to "index $n is out of range (${show(what)} has $size item${if (size == 1) "" else "s"})"
        }

        private fun child(c: J, seg: String, what: String): Pair<J?, String?> {
            when (c) {
                is J.Obj -> {
                    val v = c.members[seg] ?: return Pair(null, "there is nothing at ${join(what, seg)}")
                    return Pair(v, null)
                }
                is J.Arr -> {
                    val (n, e) = index(seg, c.items.size, false, what)
                    return if (e != null) Pair(null, e) else Pair(c.items[n!!], null)
                }
                else -> return Pair(null, "${show(what)} is not an object or a list")
            }
        }

        /** The node at [segs] in the working tree, without copying anything. */
        private fun lookup(segs: List<String>): Pair<J?, String?> {
            var cur: J = root
            var what = ""
            for (s in segs) {
                val (next, err) = child(cur, s, what)
                if (err != null) return null to err
                cur = next!!
                what = join(what, s)
            }
            return cur to null
        }

        /** The node at [segs] as a container this attempt owns: every container on the way is copied first if it is shared. */
        private fun ownedAt(segs: List<String>): Pair<J?, String?> {
            var cur: J = root
            var what = ""
            for (s in segs) {
                val (found, err) = child(cur, s, what)
                if (err != null) return null to err
                var next = found!!
                if ((next is J.Obj || next is J.Arr) && !isOwned(next)) {
                    val copy = own(next)
                    when (cur) {
                        is J.Obj -> members(cur)[s] = copy
                        is J.Arr -> items(cur)[s.toInt()] = copy
                        else -> {}
                    }
                    next = copy
                }
                cur = next
                what = join(what, s)
            }
            return cur to null
        }

        private fun whatOf(segs: List<String>) = segs.joinToString("/")

        // ------------------------------------------------------------------------------------------------ the primitives

        /** Sets [key] of an owned object: an `add` when the member is new, a `replace` when it is there. */
        private fun setMember(containerPath: List<String>, c: J.Obj, key: String, value: J, recordAs: J = value) {
            val m = members(c)
            val old = m[key]
            val path = containerPath + key
            if (old == null) {
                delta += (if (m.isNotEmpty()) 1 else 0) + DocJson.quotedLength(key) + 1 + DocJson.chars(value)
                m[key] = value
                forward += Op.add(path, recordAs)
                inverse += Op.remove(path)
            } else {
                delta += DocJson.chars(value) - DocJson.chars(old)
                m[key] = value
                forward += Op.replace(path, recordAs)
                inverse += Op.replace(path, old)
            }
        }

        private fun removeMember(containerPath: List<String>, c: J.Obj, key: String, old: J) {
            val m = members(c)
            delta -= DocJson.quotedLength(key) + 1 + DocJson.chars(old) + (if (m.size > 1) 1 else 0)
            m.remove(key)
            val path = containerPath + key
            forward += Op.remove(path)
            inverse += Op.add(path, old)
        }

        private fun insertAt(containerPath: List<String>, c: J.Arr, idx: Int, value: J) {
            val l = items(c)
            delta += DocJson.chars(value) + (if (l.isNotEmpty()) 1 else 0)
            l.add(idx, value)
            val path = containerPath + idx.toString()
            forward += Op.add(path, value)
            inverse += Op.remove(path)
        }

        private fun removeAt(containerPath: List<String>, c: J.Arr, idx: Int) {
            val l = items(c)
            val old = l[idx]
            delta -= DocJson.chars(old) + (if (l.size > 1) 1 else 0)
            l.removeAt(idx)
            val path = containerPath + idx.toString()
            forward += Op.remove(path)
            inverse += Op.add(path, old)
        }

        private fun replaceAt(containerPath: List<String>, c: J.Arr, idx: Int, value: J) {
            val l = items(c)
            val old = l[idx]
            delta += DocJson.chars(value) - DocJson.chars(old)
            l[idx] = value
            val path = containerPath + idx.toString()
            forward += Op.replace(path, value)
            inverse += Op.replace(path, old)
        }

        // ------------------------------------------------------------------------------------------------ the operations

        fun run(op: Op): String? {
            o.policy?.check(op)?.let { return it }
            return when (op.kind) {
                OpKind.ADD -> add(op.path, op.value!!)
                OpKind.REMOVE -> remove(op.path)
                OpKind.REPLACE -> replace(op.path, op.value!!)
                OpKind.MOVE -> move(op.from!!, op.path)
                OpKind.COPY -> copy(op.from!!, op.path)
                OpKind.TEST -> test(op.path, op.value!!)
            }
        }

        private fun add(path: List<String>, value: J): String? {
            if (path.isEmpty()) return "the whole document cannot be replaced: address a section or a field"
            val parentPath = path.dropLast(1)
            val last = path.last()
            var (parent, err) = ownedAt(parentPath)
            if (err != null) return err
            if (parent === J.Null && !o.strict && parentPath.isNotEmpty()) {
                // a null list or object (a field that is off by default) is created on the first add into it
                val fresh: J = if (last == "-" || (last.isNotEmpty() && last.all { it.isDigit() })) J.Arr(ArrayList()) else J.Obj(LinkedHashMap())
                owned[fresh] = true
                val (grand, gErr) = ownedAt(parentPath.dropLast(1))
                if (gErr != null) return gErr
                if (grand !is J.Obj) return "${show(whatOf(parentPath.dropLast(1)))} is not an object"
                setMember(parentPath.dropLast(1), grand, parentPath.last(), fresh, recordAs = if (fresh is J.Arr) J.EMPTY_ARR else J.EMPTY_OBJ)
                parent = fresh
            }
            val what = whatOf(parentPath)
            return when (parent) {
                is J.Arr -> {
                    val idx = if (last == "-") parent.items.size else {
                        val (n, e) = index(last, parent.items.size, true, what)
                        if (e != null) return e
                        n!!
                    }
                    insertAt(parentPath, parent, idx, value)
                    null
                }
                is J.Obj -> { setMember(parentPath, parent, last, value); null }
                else -> "${show(what)} is not an object or a list"
            }
        }

        private fun remove(path: List<String>): String? {
            if (path.isEmpty()) return "the whole document cannot be removed"
            val parentPath = path.dropLast(1)
            val last = path.last()
            val (parent, err) = ownedAt(parentPath)
            if (err != null) return if (o.history) null else err
            val what = whatOf(parentPath)
            return when (parent) {
                is J.Obj -> {
                    val old = parent.members[last]
                    when {
                        old != null -> { removeMember(parentPath, parent, last, old); null }
                        o.history -> null
                        else -> "there is nothing to remove at ${join(what, last)}"
                    }
                }
                is J.Arr -> {
                    val (n, e) = index(last, parent.items.size, false, what)
                    if (e != null) return if (o.history) null else e
                    removeAt(parentPath, parent, n!!)
                    null
                }
                else -> if (o.history) null else "${show(what)} is not an object or a list"
            }
        }

        private fun replace(path: List<String>, value: J): String? {
            if (path.isEmpty()) return "the whole document cannot be replaced: address a section or a field"
            val parentPath = path.dropLast(1)
            val last = path.last()
            val (parent, err) = ownedAt(parentPath)
            if (err != null) return err
            val what = whatOf(parentPath)
            return when (parent) {
                is J.Obj -> {
                    if (o.strict && !parent.members.containsKey(last)) return "there is nothing to replace at ${join(what, last)}"
                    setMember(parentPath, parent, last, value)
                    null
                }
                is J.Arr -> {
                    val (n, e) = index(last, parent.items.size, false, what)
                    if (e != null) return e
                    replaceAt(parentPath, parent, n!!, value)
                    null
                }
                else -> "${show(what)} is not an object or a list"
            }
        }

        private fun move(from: List<String>, path: List<String>): String? {
            val (value, err) = lookup(from)
            if (err != null) return err
            if (from == path) return null
            if (path.size > from.size && path.subList(0, from.size) == from) return "a value cannot be moved into itself"
            release(value!!)
            remove(from)?.let { return it }
            return add(path, value)
        }

        private fun copy(from: List<String>, path: List<String>): String? {
            val (value, err) = lookup(from)
            if (err != null) return err
            release(value!!)
            return add(path, value)
        }

        private fun test(path: List<String>, value: J): String? {
            val (found, err) = lookup(path)
            if (err != null) return "test failed: $err"
            if (!DocJson.equal(found, value)) {
                return "test failed at ${show(whatOf(path))}: expected ${DocJson.preview(value, 60)}, found ${DocJson.preview(found!!, 60)}"
            }
            return null
        }
    }
}

/** RFC 7386 as operations: the merge object, read against the tree it will be applied to. */
object MergePatch {
    /**
     * The operations that merge [patch] into [target]: a member with a value is set (merged in when both sides are objects), a null
     * removes the member (nothing happens when it is not there), an array or scalar replaces. An object set where the target has none
     * is written without its null members, as RFC 7386 says.
     */
    fun ops(target: J, patch: J.Obj): List<Op> {
        val out = ArrayList<Op>()
        merge(target, patch, emptyList(), out)
        return out
    }

    private fun merge(target: J?, patch: J, path: List<String>, out: MutableList<Op>) {
        if (patch is J.Obj && target is J.Obj) {
            for ((k, v) in patch.members) {
                if (v === J.Null) {
                    if (target.members.containsKey(k)) out += Op.remove(path + k)
                } else {
                    merge(target.members[k], v, path + k, out)
                }
            }
            return
        }
        val value = if (patch is J.Obj) strip(patch) else patch
        out += if (target == null) Op.add(path, value) else Op.replace(path, value)
    }

    private fun strip(o: J.Obj): J.Obj {
        val m = LinkedHashMap<String, J>()
        for ((k, v) in o.members) if (v !== J.Null) m[k] = if (v is J.Obj) strip(v) else v
        return J.Obj(m)
    }
}

/**
 * The operations that turn one tree into another (V3, L1.2): what the JSON editor sends when a valid edit arrives. A list is compared
 * from both ends first, so inserting or deleting one item in the middle is one operation, not a shift of everything after it.
 */
object DocDiff {
    fun diff(from: J, to: J): List<Op> = ArrayList<Op>().also { diffInto(from, to, emptyList(), it) }

    private fun diffInto(a: J, b: J, path: List<String>, out: MutableList<Op>) {
        if (a === b) return
        if (a is J.Obj && b is J.Obj) {
            var differing = 0
            for ((k, av) in a.members) { val bv = b.members[k]; if (bv == null || !DocJson.equal(av, bv)) differing++ }
            for (k in b.members.keys) if (!a.members.containsKey(k)) differing++
            // an item that is mostly different (a list item that moved, say) is one replace, not one operation per field
            if (path.isNotEmpty() && differing >= 2 && differing * 2 >= maxOf(a.members.size, b.members.size)) {
                out += Op.replace(path, b)
                return
            }
            for (k in a.members.keys) if (!b.members.containsKey(k)) out += Op.remove(path + k)
            for ((k, bv) in b.members) {
                val av = a.members[k]
                if (av == null) out += Op.add(path + k, bv) else diffInto(av, bv, path + k, out)
            }
            return
        }
        if (a is J.Arr && b is J.Arr) {
            diffLists(a.items, b.items, path, out)
            return
        }
        if (!DocJson.equal(a, b)) out += Op.replace(path, b)
    }

    private fun diffLists(x: List<J>, y: List<J>, path: List<String>, out: MutableList<Op>) {
        val limit = minOf(x.size, y.size)
        var head = 0
        while (head < limit && DocJson.equal(x[head], y[head])) head++
        var tail = 0
        while (tail < limit - head && DocJson.equal(x[x.size - 1 - tail], y[y.size - 1 - tail])) tail++
        val xMid = x.size - head - tail
        val yMid = y.size - head - tail
        val common = minOf(xMid, yMid)
        for (i in 0 until common) diffInto(x[head + i], y[head + i], path + (head + i).toString(), out)
        if (yMid > xMid) {
            for (j in 0 until yMid - xMid) out += Op.add(path + (head + common + j).toString(), y[head + common + j])
        } else {
            repeat(xMid - yMid) { out += Op.remove(path + (head + common).toString()) }
        }
    }
}
