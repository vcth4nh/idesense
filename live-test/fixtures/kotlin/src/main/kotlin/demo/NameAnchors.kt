// Hosts classes whose members share one name, for the name anchors of the
// symbol parameter: a property next to a function, and a property next to two overloads.
package demo

// A property and a function with one name.
class KVerifier {
    var key: String = ""

    fun key(next: String): KVerifier {
        key = next
        return this
    }

    fun readKey(): String {
        key("a")
        return key
    }
}

// A property and two overloads with one name.
class KLookup {
    var key: Int = 0

    fun key(text: String): Int = text.length + key

    fun key(offset: Int): Int = offset + key

    fun both(): Int = key("a") + key(1)
}
