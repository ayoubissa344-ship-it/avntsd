int clamp_nonnegative(int x) {
    if (x < 0) return 0;
    return x;
}

int broken_decrement(int x) {
    return x - 1;
}

int guarded_decrement(int x) {
    return x - 1;
}
