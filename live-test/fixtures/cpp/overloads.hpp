// A reference in a header selects one of two definitions in the source file.
#pragma once

int scale_value(int value);
long scale_value(long value);

inline long scaled_long() {
    return scale_value(2L);
}

namespace imported_overloads {
using ::scale_value;

inline int scaled_int() {
    return scale_value(1);
}
}
