int pointer_store(int input) {
    int value = input;
    int *pointer = &value;
    int *alias = pointer;
    *alias = value + 1;
    int observed = *pointer;
    return observed;
}

int pointer_unknown(int *external) {
    int observed = *external;
    return observed;
}

int direct_local_write_alias(int input) {
    int value = input;
    int *pointer = &value;
    value = input + 2;
    return *pointer;
}
