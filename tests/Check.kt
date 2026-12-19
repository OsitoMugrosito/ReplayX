object T {
    var fails = 0; var passes = 0
    fun check(name: String, ok: Boolean, extra: String = "") {
        println((if (ok) "PASS " else "FAIL ") + name + (if (extra.isNotEmpty()) "   [$extra]" else ""))
        if (ok) passes++ else fails++
    }
}
