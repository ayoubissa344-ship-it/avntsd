# Real C++ frontend demonstration

This fixture intentionally contains no `.avir.json` file. From the repository root:

```sh
scripts/build.sh
bin/avntsd analyze examples/cpp-demo --format text
```

Expected core findings: `abs_valid` VERIFIED; `buggy_abs` VIOLATION with input `x=-1`; `branchy` VERIFIED with its precondition and VIOLATION without it; `grade` VERIFIED; `sensor_double` INCONCLUSIVE; `square` POTENTIAL. `node_update` and `count_up` are excluded with C010 warnings because v0.2 does not lower member writes or loops.
