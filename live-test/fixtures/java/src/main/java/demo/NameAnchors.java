// Hosts classes whose members share one name, for the name anchors of the
// symbol parameter: a field next to a method, a field next to two overloads,
// and a record whose accessor has no declaration of its own.
package demo;

// A field and a method with one name. A name with a parameter list means the method.
class Verifier {
    String key;

    Verifier key(String next) {
        this.key = next;
        return this;
    }

    String readKey() {
        key("a");
        return key;
    }
}

// A field and two overloads with one name.
class Lookup {
    int key;

    int key(String text) {
        return text.length() + key;
    }

    int key(int offset) {
        return offset + key;
    }

    int both() {
        return key("a") + key(1);
    }
}

// A record component: its accessor comes from the component.
record Token(String text) {
    int size() {
        return text().length();
    }
}
