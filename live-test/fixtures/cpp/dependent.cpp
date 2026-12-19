// A member call on a value of a template parameter type. The called name has no single
// declaration, so Go to Declaration offers each member of that name.

struct Dial {
    int reading() const { return 1; }
};

struct Gauge {
    int reading() const { return 2; }
};

struct Meter {
    int reading;
};

template <typename Instrument>
int sample(const Instrument &instrument) {
    return instrument.reading();
}
