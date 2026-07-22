#!/bin/bash
run_ms() { local start=$(date +%s%N); "$@" > /tmp/bench_out.txt 2>&1; local end=$(date +%s%N); echo $(( (end - start) / 1000000 )); }
for name in startup b1_while_arith b2_for_range b3_nested b4_bigint b5_list_build b6_str_ops; do
  python3 $name.py > /tmp/py_out.txt
  boa $name.boa > /tmp/boa_out.txt
  if ! diff -q /tmp/py_out.txt /tmp/boa_out.txt > /dev/null; then echo "$name OUTPUT MISMATCH"; continue; fi
  pybest=999999; boabest=999999
  for r in 1 2 3; do
    t=$(run_ms python3 $name.py); [ $t -lt $pybest ] && pybest=$t
    t=$(run_ms boa $name.boa); [ $t -lt $boabest ] && boabest=$t
  done
  echo "$name python=${pybest}ms boa=${boabest}ms"
done
