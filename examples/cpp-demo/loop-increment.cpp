// v1.1.0-SNAPSHOT frontend regression: simple while-loop lowering.
int increment_to_limit(int limit) {
    int i = 0;
    while (i < limit) {
        i = i + 1;
    }
    return i;
}
