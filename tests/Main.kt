fun main() {
    ringTests(); fiveMinuteTest(); fpsTests(); logicTests()
    println("\nRESULTADO: ${T.passes} superadas, ${T.fails} fallidas")
    System.exit(if (T.fails == 0) 0 else 1)
}
