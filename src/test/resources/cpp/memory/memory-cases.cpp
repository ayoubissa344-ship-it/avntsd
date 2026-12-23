struct Record { int value; int cells[4]; };
struct Inner { int value; };
struct Outer { Inner inner; };
int nested_member_round_trip(int input) { Outer item; item.inner.value = input; return item.inner.value; }
int array_of_records_round_trip(int input) { Record items[3]; items[1].value = input; return items[1].value; }
int field_round_trip(int input) { Record item; item.value = input; return item.value; }
int array_round_trip(int input) { int values[4]; values[2] = input; return values[2]; }
int allocation_round_trip(int input) { Record* item = new Record; item->value = input; return item->value; }
int use_after_free(int input) { int* item = new int; *item = input; delete item; return *item; }
int alias_use_after_free(int input) { int* item = new int; *item = input; int* alias = item; delete item; return *alias; }
int double_free(int input) { int* item = new int; *item = input; delete item; delete item; return input; }
int wildcard_index(int index, int input) { int values[4]; values[index] = input; return values[0]; }
union Number { int integer; unsigned int bits; };
int union_member(int input) { Number value; value.integer = input; return value.bits; }
int array_new_unsupported() { int* values = new int[4]; delete[] values; return 0; }
struct NonTrivial { NonTrivial() {} ~NonTrivial() {} int value; };
int nontrivial_lifetime_unsupported() { NonTrivial* value = new NonTrivial; return value->value; }
int pointer_arithmetic_unsupported(int* values) { return *(values + 1); }
int reference_parameter_unsupported(int& value) { return value; }
int exception_flow_unsupported(int value) { try { return value; } catch (...) { return 0; } }
int array_new_only_unsupported() { int* values = new int[4]; return 0; }
int constant_out_of_bounds_unsupported(int input) { int values[4]; values[4] = input; return input; }
int pointer_index_without_extent(int* values) { return values[0]; }
int delete_stack_pointer_unsupported(int input) { int value = input; int* pointer = &value; delete pointer; return input; }
struct FinalRecord final { int value; };
int final_record_delete_round_trip(int input) { FinalRecord* item = new FinalRecord; item->value = input; int out = item->value; delete item; return out; }
struct NonFinalRecord { int value; };
int nonfinal_record_delete_unsupported(int input) { NonFinalRecord* item = new NonFinalRecord; item->value = input; delete item; return input; }
int nontrivial_local_lifetime_unsupported() { NonTrivial value; return value.value; }
