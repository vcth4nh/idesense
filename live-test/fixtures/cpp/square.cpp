// A class with an inline member and a call site outside the class.
class Square {
public:
    explicit Square(int side) : side_(side) {}

    int area() const {
        return side_ * side_;
    }

private:
    int side_;
};

int square_area(int side) {
    return Square(side).area();
}
