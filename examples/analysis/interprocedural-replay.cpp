// Demonstrates same-translation-unit scalar summary expansion and native replay.
int decrement_once(int value) {
    return value - 1;
}

int public_entry(int value) {
    return decrement_once(value);
}

int main() {
    return public_entry(4) == 3 ? 0 : 1;
}
