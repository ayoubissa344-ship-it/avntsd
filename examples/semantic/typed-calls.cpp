int affine_helper(int value) {
    int shifted = value + 2;
    return shifted;
}

int affine_caller(int input) {
    return affine_helper(input);
}

int branching_helper(int value) {
    if (value < 0) {
        return -value;
    }
    return value;
}

int branching_caller(int input) {
    return branching_helper(input);
}
