// Virtual calls through a base reference and an overriding class.
struct Base {
    virtual int value() const { return 1; }
};
struct Child : Base {
    int value() const override { return 2; }
};
int via_base(const Base &b) { return b.value(); }
int via_child(const Child &c) { return c.value(); }
