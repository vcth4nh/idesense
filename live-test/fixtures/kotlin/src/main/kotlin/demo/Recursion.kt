// Recursive functions for the call hierarchy: one function that calls itself,
// and two functions that call each other. Each has one caller from outside.
package demo

// Self-recursion: countDown calls itself, and launchCountDown calls it.
fun countDown(n: Int) {
    if (n > 0) countDown(n - 1)
}

fun launchCountDown() {
    countDown(3)
}

// Mutual recursion: tick and tock call each other, and runClock calls tick.
fun tick(n: Int) {
    if (n > 0) tock(n - 1)
}

fun tock(n: Int) {
    if (n > 0) tick(n - 1)
}

fun runClock() {
    tick(4)
}
