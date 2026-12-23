int cast_roundtrip(unsigned char input) {
    int widened = input;
    return static_cast<unsigned char>(widened);
}

struct Record {
    int length;
};

int leaf_write(Record* record) {
    record->length = 5;
    return 0;
}

int middle(Record* value) {
    int status = leaf_write(value);
    return status;
}

int root(Record* argument) {
    int status = middle(argument);
    return status;
}

int c_style_roundtrip(int input) {
    return (unsigned char)input;
}

int functional_roundtrip(int input) {
    return int(input);
}

int bool_roundtrip(int input) {
    bool flag = input;
    return flag;
}
