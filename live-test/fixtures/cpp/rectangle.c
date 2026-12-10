// A C structure passed to a function by value.
struct Rectangle {
    int width;
    int height;
};

int rectangle_area(struct Rectangle rectangle) {
    return rectangle.width * rectangle.height;
}
