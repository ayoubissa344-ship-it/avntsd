#!/usr/bin/env python3
"""Validate targeted security mission definitions and executable evidence links."""
import json
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
data=json.loads((ROOT/'contracts/security-task-registry.json').read_text(encoding='utf-8'))
errors=[]
if data.get('schema')!='avntsd-security-task-registry/1': errors.append('unsupported registry schema')
statuses=set(data.get('task_statuses',[])); ids=set()
for task in data.get('tasks',[]):
    ident=task.get('id','')
    if not ident or ident in ids: errors.append(f'missing/duplicate task id: {ident!r}')
    ids.add(ident)
    if task.get('status') not in statuses: errors.append(f'{ident}: status is not registered')
    if not task.get('acceptance',{}).get('success'): errors.append(f'{ident}: success condition is required')
    if not task.get('limitations'): errors.append(f'{ident}: limitations must be explicit')
    for test in task.get('tests',[]):
        if not (ROOT/test).is_file(): errors.append(f'{ident}: test does not exist: {test}')
for key in ('one_shared_analysis_core','no_finding_without_evidence','verified_is_property_scoped','unknown_calls_are_not_assumed_pure','unsupported_language_features_must_be_inconclusive_or_gated'):
    if data.get('policy',{}).get(key) is not True: errors.append(f'policy invariant missing: {key}')
if len(ids)<8: errors.append(f'expected at least 8 targeted tasks, found {len(ids)}')
if errors:
    print(f'SECURITY TASK REGISTRY FAIL: {len(errors)} issue(s)')
    for e in errors: print(' - '+e)
    raise SystemExit(1)
print(f'SECURITY TASK REGISTRY PASS: {len(ids)} targeted tasks; all evidence links and fail-closed boundaries present')
