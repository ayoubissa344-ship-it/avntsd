// avntSD v0.1 demo source. Line numbers are referenced by ../demo.avir.json.
#include <cstdlib>

int abs_valid(int x) {
  int r;
  if (x < 0) r = -x; else r = x;
  return r;
}

int buggy_abs(int x) {
  int r;
  if (x < -5) r = -x; else r = x;   // BUG: x in [-5,-1] is returned unchanged
  return r;
}

int branchy(int x) {
  int r;
  if (x >= 0) r = x + 1; else r = x - 1;
  return r;
}

struct Node { int cached; int current; };
int node_update(int v) {
  Node node;
  node.cached = v;
  node.current = v + 1;   // BUG: representation drifts from cached
  return 0;
}

int grade(int x) {
  int r;
  if (x < 0) r = 0;
  else if (x <= 100) r = x;
  else r = 100;
  return r;
}

extern int read_sensor();
int sensor_double() {
  int v = read_sensor();
  return v * 2;
}

int square(int x) {
  int r = x * x;
  return r;
}

int count_up(int n) {
  int i = 0;
  while (i < n) { i = i + 1; }
  return i;
}
