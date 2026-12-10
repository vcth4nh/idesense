// Recursive functions for the call hierarchy: one function that calls itself,
// and two functions that call each other. Each has one caller from outside,
// a test function of this integration test crate.

// Self-recursion: count_down calls itself, and launch_count_down calls it.
fn count_down(n: u32) {
    if n > 0 {
        count_down(n - 1);
    }
}

#[test]
fn launch_count_down() {
    count_down(3);
}

// Mutual recursion: tick and tock call each other, and run_clock calls tick.
fn tick(n: u32) {
    if n > 0 {
        tock(n - 1);
    }
}

fn tock(n: u32) {
    if n > 0 {
        tick(n - 1);
    }
}

#[test]
fn run_clock() {
    tick(4);
}
