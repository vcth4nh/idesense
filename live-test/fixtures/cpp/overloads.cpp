// The two overloads have distinct navigation targets.
#include "overloads.hpp"

int scale_value(int value) {
    return value * 2;
}

long scale_value(long value) {
    return value * 3;
}
